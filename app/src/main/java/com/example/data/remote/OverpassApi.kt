package com.example.data.remote

import com.example.BuildConfig
import com.squareup.moshi.Moshi
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.POST
import retrofit2.http.Url
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

interface OverpassService {
    @FormUrlEncoded
    @POST
    suspend fun query(
        @Url url: String,
        @Field("data") query: String
    ): OverpassResponse
}

/**
 * Tracks live latency and failure cooldowns across Overpass mirrors so slow,
 * overloaded, or rate-limiting endpoints are skipped automatically across phone and Car UI.
 */
class OverpassMirrorTracker(
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private data class MirrorHealth(
        val emaLatencyMs: Double? = null,
        val cooldownUntilMs: Long = 0L,
        val consecutiveFailures: Int = 0
    )

    private val stats = ConcurrentHashMap<String, MirrorHealth>()

    fun orderEndpoints(baseEndpoints: List<String>): List<String> {
        val now = nowProvider()
        return baseEndpoints.withIndex().sortedWith(
            compareBy<IndexedValue<String>> {
                val health = stats[it.value]
                health != null && health.cooldownUntilMs > now
            }.thenBy {
                val health = stats[it.value]
                health?.emaLatencyMs ?: Double.MAX_VALUE
            }.thenBy {
                it.index
            }
        ).map { it.value }
    }

    fun recordSuccess(endpoint: String, latencyMs: Long) {
        val clamped = latencyMs.coerceAtLeast(1L).toDouble()
        stats.compute(endpoint) { _, prev ->
            val nextEma = if (prev?.emaLatencyMs != null) {
                prev.emaLatencyMs * 0.6 + clamped * 0.4
            } else {
                clamped
            }
            MirrorHealth(
                emaLatencyMs = nextEma,
                cooldownUntilMs = 0L,
                consecutiveFailures = 0
            )
        }
    }

    fun recordFailure(endpoint: String, error: Throwable) {
        val now = nowProvider()
        val isRateLimitOrTimeout = isRateLimitOrServerOverload(error)
        stats.compute(endpoint) { _, prev ->
            val failures = (prev?.consecutiveFailures ?: 0) + 1
            val baseCooldown = if (isRateLimitOrTimeout) RATE_LIMIT_COOLDOWN_MS else TRANSIENT_COOLDOWN_MS
            val multiplier = 1 shl (failures - 1).coerceAtMost(2)
            val cooldown = (baseCooldown * multiplier).coerceAtMost(MAX_COOLDOWN_MS)
            MirrorHealth(
                emaLatencyMs = prev?.emaLatencyMs,
                cooldownUntilMs = now + cooldown,
                consecutiveFailures = failures
            )
        }
    }

    fun isInCooldown(endpoint: String): Boolean {
        val health = stats[endpoint] ?: return false
        return health.cooldownUntilMs > nowProvider()
    }

    fun clear() {
        stats.clear()
    }

    companion object {
        private const val TRANSIENT_COOLDOWN_MS = 45_000L
        private const val RATE_LIMIT_COOLDOWN_MS = 90_000L
        private const val MAX_COOLDOWN_MS = 300_000L

        internal fun isRateLimitOrServerOverload(error: Throwable): Boolean {
            if (error is HttpException && error.code() in setOf(429, 502, 503, 504)) return true
            if (error is SocketTimeoutException || error is InterruptedIOException) return true
            val msg = error.message?.lowercase().orEmpty()
            return msg.contains("429") ||
                msg.contains("504") ||
                msg.contains("rate") ||
                msg.contains("too many") ||
                msg.contains("load") ||
                msg.contains("timeout") ||
                msg.contains("timed out")
        }
    }
}

object OverpassClient {
    val ENDPOINTS = listOf(
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass-api.de/api/interpreter",
        "https://overpass.nchc.org.tw/api/interpreter"
    )

    private const val DRESEL_NA_ENDPOINT = "https://ovp.dresel.systems/api-na/interpreter"
    private const val DRESEL_EU_ENDPOINT = "https://ovp.dresel.systems/api/interpreter"

    val mirrorTracker = OverpassMirrorTracker()

    fun endpointsForLocation(lat: Double, lon: Double): List<String> = when {
        lat in 15.0..70.0 && lon in -165.0..-55.0 -> listOf(
            ENDPOINTS[0],
            DRESEL_NA_ENDPOINT,
            ENDPOINTS[1],
            ENDPOINTS[2]
        )
        lat in 35.0..70.0 && lon in -11.0..40.0 -> listOf(
            ENDPOINTS[0],
            DRESEL_EU_ENDPOINT,
            ENDPOINTS[1],
            ENDPOINTS[2]
        )
        else -> ENDPOINTS
    }

    private val moshi: Moshi by lazy {
        Moshi.Builder().build()
    }

    internal val moshiConverterFactory: MoshiConverterFactory by lazy {
        MoshiConverterFactory.create(moshi)
    }

    val okHttpClient: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 24
            maxRequestsPerHost = 6
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(6, 2, TimeUnit.MINUTES))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("User-Agent", "SingletrackMTB/${BuildConfig.VERSION_NAME}")
                    .build()
                chain.proceed(request)
            }
            .apply {
                if (BuildConfig.DEBUG) {
                    val logging = HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.BASIC
                    }
                    addInterceptor(logging)
                }
            }
            .build()
    }

    val service: OverpassService by lazy {
        Retrofit.Builder()
            .baseUrl("https://overpass-api.de/")
            .client(okHttpClient)
            .addConverterFactory(moshiConverterFactory)
            .build()
            .create(OverpassService::class.java)
    }
}
