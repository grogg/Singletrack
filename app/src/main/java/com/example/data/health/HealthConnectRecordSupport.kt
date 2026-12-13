package com.example.data.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

internal class HealthConnectRecordSupport(private val context: Context) {

    private val appLabelCache = ConcurrentHashMap<String, String>()

    suspend fun safeAggregate(
        client: HealthConnectClient,
        request: AggregateRequest
    ): AggregationResult? {
        return try {
            client.aggregate(request)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    fun extractExternalOrigins(result: AggregationResult?): Set<String> {
        if (result == null) return emptySet()
        val origins = result.dataOrigins
        if (origins.isEmpty()) return emptySet()
        val labels = linkedSetOf<String>()
        for (origin in origins) {
            if (origin.packageName != context.packageName) {
                labels.add(resolvePackageAppName(origin.packageName) ?: origin.packageName)
            }
        }
        return labels
    }

    suspend fun <T : Record> readExternalRecords(
        client: HealthConnectClient,
        recordType: KClass<T>,
        filter: TimeRangeFilter,
        ascendingOrder: Boolean = true,
        maxRecords: Int = Int.MAX_VALUE
    ): List<T> {
        val out = mutableListOf<T>()
        var pageToken: String? = null
        do {
            val response = try {
                client.readRecords(
                    ReadRecordsRequest(
                        recordType = recordType,
                        timeRangeFilter = filter,
                        ascendingOrder = ascendingOrder,
                        pageToken = pageToken
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                break
            }
            for (record in response.records) {
                if (record.metadata.dataOrigin.packageName != context.packageName) {
                    out.add(record)
                    if (out.size >= maxRecords) return out
                }
            }
            pageToken = response.pageToken
        } while (!pageToken.isNullOrEmpty())
        return out
    }

    fun resolveSourceLabel(metadata: Metadata): String {
        val appName = resolvePackageAppName(metadata.dataOrigin.packageName)
        val device = metadata.device
        return HealthRideMerger.formatSourceAttribution(
            appName = appName,
            manufacturer = device?.manufacturer,
            model = device?.model
        )
    }

    private fun resolvePackageAppName(pkg: String): String? {
        KNOWN_SOURCE_PACKAGES[pkg]?.let { return it }
        appLabelCache[pkg]?.let { return it }
        val resolved = try {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            null
        }
        if (!resolved.isNullOrBlank()) {
            appLabelCache[pkg] = resolved
        }
        return resolved
    }

    private companion object {
        val KNOWN_SOURCE_PACKAGES = mapOf(
            "com.fitbit.FitbitMobile" to "Fitbit",
            "com.google.android.apps.fitness" to "Google Fit",
            "com.google.android.wearable.app" to "Pixel Watch / Wear OS",
            "com.sec.android.app.shealth" to "Samsung Health",
            "com.garmin.android.apps.connectmobile" to "Garmin Connect"
        )
    }
}
