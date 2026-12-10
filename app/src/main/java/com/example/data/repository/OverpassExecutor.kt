package com.example.data.repository

import com.example.data.remote.OverpassClient
import com.example.data.remote.OverpassElement
import com.example.data.remote.OverpassMirrorTracker
import com.example.data.remote.OverpassResponse
import com.example.data.remote.OverpassService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

internal class OverpassExecutor(
    private val overpassService: OverpassService,
    private val mirrorTracker: OverpassMirrorTracker
) {
    /**
     * Adaptive 3-tier ladder bounded by [deadlineMillis]:
     * 1) Full way-geometry + relation-center query (fails fast if area is overloaded).
     * 2) Immediate downgrade to ultra-fast tags+center query across 20 miles (`out tags center qt;`),
     *    skipping redundant full-geometry retries that would stall again.
     * 3) Minimal core MTB tags+center fallback.
     */
    suspend fun fetchMtbElementsWithFallback(
        lat: Double,
        lon: Double,
        deadlineMillis: Long
    ): Pair<List<OverpassElement>, Boolean> {
        val endpoints = OverpassClient.endpointsForLocation(lat, lon)
        val totalRemaining = (deadlineMillis - System.currentTimeMillis()).coerceAtLeast(2_500L)
        val tier1Timeout = (totalRemaining * 0.52).toLong().coerceIn(3_000L, 7_500L)

        val attempts = listOf(
            Triple(OverpassQueryBuilder.buildPrimaryMtbQuery(lat, lon, includeGeometry = true), true, tier1Timeout),
            Triple(OverpassQueryBuilder.buildPrimaryMtbQuery(lat, lon, includeGeometry = false), false, Long.MAX_VALUE),
            Triple(OverpassQueryBuilder.buildCoreMtbQuery(lat, lon, includeGeometry = false), false, Long.MAX_VALUE)
        )

        var lastError: Exception? = null
        for ((index, spec) in attempts.withIndex()) {
            val (query, hasGeom, maxAttemptMs) = spec
            val remaining = deadlineMillis - System.currentTimeMillis()
            if (index > 0 && remaining <= 750L) break
            val budget = if (index == 0) {
                minOf(maxAttemptMs, remaining.coerceAtLeast(2_500L))
            } else {
                remaining.coerceAtLeast(1_500L)
            }
            try {
                val response = withTimeoutOrNull(budget) {
                    executeOverpassWithFallback(query, endpoints)
                }
                if (response != null) {
                    return response.elements to hasGeom
                }
                lastError = IOException("Overpass query timed out after ${budget}ms")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Overpass query failed")
    }

    suspend fun fetchSingletrackFallbackElements(
        lat: Double,
        lon: Double,
        preferGeometry: Boolean,
        remainingMs: Long
    ): List<OverpassElement> {
        val endpoints = OverpassClient.endpointsForLocation(lat, lon)
        val deadline = System.currentTimeMillis() + remainingMs.coerceAtLeast(1_800L)

        if (preferGeometry && remainingMs >= 5_500L) {
            val geomQuery = OverpassQueryBuilder.buildSingletrackFallbackQuery(
                lat = lat,
                lon = lon,
                radiusMiles = 14.0,
                includeGeometry = true
            )
            val geomBudget = minOf(4_000L, (remainingMs * 0.55).toLong())
            val geomResult = try {
                withTimeoutOrNull(geomBudget) {
                    executeOverpassWithFallback(geomQuery, endpoints).elements
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
            if (geomResult != null) {
                return geomResult
            }
        }

        val leftMs = (deadline - System.currentTimeMillis()).coerceAtLeast(1_500L)
        val centerQuery = OverpassQueryBuilder.buildSingletrackFallbackQuery(
            lat = lat,
            lon = lon,
            radiusMiles = 14.0,
            includeGeometry = false
        )
        return try {
            withTimeoutOrNull(leftMs.coerceAtMost(6_000L)) {
                executeOverpassWithFallback(centerQuery, endpoints).elements
            } ?: emptyList()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun executeOverpassWithFallback(
        query: String,
        baseEndpoints: List<String> = OverpassClient.ENDPOINTS
    ): OverpassResponse = coroutineScope {
        val endpoints = mirrorTracker.orderEndpoints(baseEndpoints).take(MAX_MIRRORS_PER_QUERY)
        val resultsChannel = Channel<Pair<String, Result<OverpassResponse>>>(endpoints.size)
        val wakeSignal = Channel<Unit>(endpoints.size)
        val completedOrFailed = AtomicInteger(0)

        endpoints.forEachIndexed { index, endpoint ->
            launch {
                if (index > 0) {
                    val delayMs = index * HEDGE_STAGGER_MS
                    val deadline = System.currentTimeMillis() + delayMs
                    while (completedOrFailed.get() < index) {
                        val remaining = deadline - System.currentTimeMillis()
                        if (remaining <= 0L) break
                        withTimeoutOrNull(remaining) {
                            wakeSignal.receive()
                        }
                    }
                }
                val startMs = System.currentTimeMillis()
                val attempt = try {
                    val response = overpassService.query(url = endpoint, query = query)
                    if (response.hasRuntimeError()) {
                        throw IOException("Overpass runtime error: ${response.remark}")
                    }
                    mirrorTracker.recordSuccess(endpoint, System.currentTimeMillis() - startMs)
                    if (response.elements.isEmpty()) {
                        completedOrFailed.incrementAndGet()
                        wakeSignal.trySend(Unit)
                    }
                    Result.success(response)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    mirrorTracker.recordFailure(endpoint, e)
                    completedOrFailed.incrementAndGet()
                    wakeSignal.trySend(Unit)
                    Result.failure(e)
                }
                resultsChannel.trySend(endpoint to attempt)
            }
        }

        var lastError: Throwable? = null
        var firstEmptyResponse: OverpassResponse? = null
        var remainingOutcomes = endpoints.size

        while (remainingOutcomes > 0) {
            val received = if (firstEmptyResponse == null) {
                resultsChannel.receive()
            } else {
                withTimeoutOrNull(EMPTY_VERIFY_WAIT_MS) { resultsChannel.receive() }
            }
            if (received == null) break
            remainingOutcomes--

            val (_, outcome) = received
            outcome.onSuccess { response ->
                if (response.elements.isNotEmpty()) {
                    coroutineContext.cancelChildren()
                    return@coroutineScope response
                } else if (firstEmptyResponse == null) {
                    firstEmptyResponse = response
                }
            }.onFailure { err ->
                lastError = err
            }
        }

        if (firstEmptyResponse != null) {
            coroutineContext.cancelChildren()
            return@coroutineScope firstEmptyResponse
        }
        throw (lastError as? Exception) ?: IllegalStateException("Overpass query failed")
    }

    companion object {
        private const val HEDGE_STAGGER_MS = 1_500L
        private const val EMPTY_VERIFY_WAIT_MS = 2_000L
        private const val MAX_MIRRORS_PER_QUERY = 3
    }
}
