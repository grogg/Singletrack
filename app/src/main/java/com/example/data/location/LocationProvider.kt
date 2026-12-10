package com.example.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.util.Consumer
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

sealed class DeviceLocationResult {
    data class Success(val lat: Double, val lon: Double, val label: String) : DeviceLocationResult()
    data object PermissionMissing : DeviceLocationResult()
    data object Unavailable : DeviceLocationResult()
}

class LocationProvider(private val context: Context) {
    private val fusedClient: FusedLocationProviderClient by lazy {
        LocationServices.getFusedLocationProviderClient(context)
    }

    private val locationManager: LocationManager? by lazy {
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasFineLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    suspend fun getBestLastKnownLocation(
        resolveLabel: Boolean = false,
        fusedTimeoutMs: Long = 350L
    ): DeviceLocationResult {
        if (!hasLocationPermission()) {
            return DeviceLocationResult.PermissionMissing
        }
        val best = withContext(Dispatchers.IO) {
            val platformLastKnown = getPlatformLastKnownLocation()
            val fusedLastKnown = withTimeoutOrNull(fusedTimeoutMs) {
                fetchLastKnownLocation()
            }?.takeIf(::isValidLocation)
            pickBetterLocation(fusedLastKnown, platformLastKnown)
        } ?: return DeviceLocationResult.Unavailable

        val label = if (resolveLabel) {
            reverseGeocodeLabel(best.latitude, best.longitude)
        } else {
            formatCoordinates(best.latitude, best.longitude)
        }
        return DeviceLocationResult.Success(
            lat = best.latitude,
            lon = best.longitude,
            label = label
        )
    }

    @SuppressLint("MissingPermission")
    suspend fun getCurrentLocation(
        resolveLabel: Boolean = true,
        forceFreshFix: Boolean = false
    ): DeviceLocationResult {
        if (!hasLocationPermission()) {
            return DeviceLocationResult.PermissionMissing
        }

        val current = withContext(Dispatchers.IO) {
            withTimeoutOrNull(MAX_LOCATION_QUERY_MS) {
                val platformLastKnown = getPlatformLastKnownLocation()
                val fusedLastKnown = withTimeoutOrNull(LAST_KNOWN_TIMEOUT_MS) {
                    fetchLastKnownLocation()
                }?.takeIf(::isValidLocation)
                val lastKnown = pickBetterLocation(fusedLastKnown, platformLastKnown)

                val isRecentAccurateLastKnown = !forceFreshFix &&
                    lastKnown != null &&
                    (System.currentTimeMillis() - lastKnown.time) in 0L..MAX_CACHED_FIX_AGE_MS &&
                    (!lastKnown.hasAccuracy() || lastKnown.accuracy <= 150f)

                if (isRecentAccurateLastKnown) {
                    lastKnown
                } else {
                    val fixTimeout = if (lastKnown != null) {
                        LIVE_FIX_WITH_FALLBACK_TIMEOUT_MS
                    } else {
                        LIVE_FIX_COLD_TIMEOUT_MS
                    }
                    val liveFix = withTimeoutOrNull(fixTimeout) {
                        fetchCurrentFix()
                    }?.takeIf(::isValidLocation)
                    liveFix ?: pickBetterLocation(lastKnown, getPlatformLastKnownLocation())
                }
            } ?: getPlatformLastKnownLocation()
        }

        if (current == null || !isValidLocation(current)) {
            return DeviceLocationResult.Unavailable
        }

        val label = if (resolveLabel) {
            reverseGeocodeLabel(current.latitude, current.longitude)
        } else {
            formatCoordinates(current.latitude, current.longitude)
        }
        return DeviceLocationResult.Success(
            lat = current.latitude,
            lon = current.longitude,
            label = label
        )
    }

    @SuppressLint("MissingPermission")
    private fun getPlatformLastKnownLocation(): Location? {
        val manager = locationManager ?: return null
        val fineGranted = hasFineLocationPermission()
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            if (fineGranted) {
                add(LocationManager.GPS_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
            if (fineGranted) {
                add(LocationManager.PASSIVE_PROVIDER)
            }
        }
        var best: Location? = null
        for (provider in providers) {
            val candidate = runCatching { manager.getLastKnownLocation(provider) }
                .getOrNull()
                ?.takeIf(::isValidLocation)
                ?: continue
            best = pickBetterLocation(best, candidate)
        }
        return best
    }

    private fun pickBetterLocation(first: Location?, second: Location?): Location? {
        val validFirst = first?.takeIf(::isValidLocation)
        val validSecond = second?.takeIf(::isValidLocation)
        if (validFirst == null) return validSecond
        if (validSecond == null) return validFirst

        val timeDelta = validSecond.time - validFirst.time
        if (timeDelta > MAX_CACHED_FIX_AGE_MS) return validSecond
        if (timeDelta < -MAX_CACHED_FIX_AGE_MS) return validFirst

        val firstAcc = if (validFirst.hasAccuracy()) validFirst.accuracy else Float.MAX_VALUE
        val secondAcc = if (validSecond.hasAccuracy()) validSecond.accuracy else Float.MAX_VALUE
        return if (timeDelta >= 0 && secondAcc <= firstAcc + 50f) {
            validSecond
        } else if (secondAcc + 50f < firstAcc) {
            validSecond
        } else {
            validFirst
        }
    }

    private fun isValidLocation(location: Location): Boolean {
        val lat = location.latitude
        val lon = location.longitude
        return lat.isFinite() &&
            lon.isFinite() &&
            lat in -90.0..90.0 &&
            lon in -180.0..180.0 &&
            !(lat == 0.0 && lon == 0.0)
    }

    /**
     * Races Play Services FusedLocationProvider against platform LocationManager (after a short
     * head-start for Fused) so missing/stalled Play Services or indoor GPS cold starts cannot
     * block location acquisition indefinitely.
     */
    private suspend fun fetchCurrentFix(): Location? = coroutineScope {
        val results = Channel<Location?>(2)
        val fusedDone = CompletableDeferred<Unit>()

        launch {
            val loc = fetchFusedCurrentFix()?.takeIf(::isValidLocation)
            fusedDone.complete(Unit)
            results.trySend(loc)
        }

        launch {
            withTimeoutOrNull(PLATFORM_FALLBACK_HEDGE_MS) {
                fusedDone.await()
            }
            val loc = fetchPlatformCurrentFix()?.takeIf(::isValidLocation)
            results.trySend(loc)
        }

        var remaining = 2
        while (remaining > 0) {
            val candidate = results.receive()
            remaining--
            if (candidate != null) {
                coroutineContext.cancelChildren()
                return@coroutineScope candidate
            }
        }
        null
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchFusedCurrentFix(): Location? = suspendCancellableCoroutine { cont ->
        val cts = CancellationTokenSource()
        cont.invokeOnCancellation { runCatching { cts.cancel() } }

        val priority = if (hasFineLocationPermission()) {
            Priority.PRIORITY_HIGH_ACCURACY
        } else {
            Priority.PRIORITY_BALANCED_POWER_ACCURACY
        }

        try {
            fusedClient.getCurrentLocation(priority, cts.token)
                .addOnSuccessListener { location ->
                    if (cont.isActive) cont.resume(location)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }
                .addOnCanceledListener {
                    if (cont.isActive) cont.resume(null)
                }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(null)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchPlatformCurrentFix(): Location? {
        val manager = locationManager ?: return null
        val fineGranted = hasFineLocationPermission()
        val activeProviders = buildList {
            if (fineGranted) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { provider ->
            runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
        }
        if (activeProviders.isEmpty()) return null

        return coroutineScope {
            val channel = Channel<Location?>(activeProviders.size)
            for (provider in activeProviders) {
                launch {
                    val loc = requestSinglePlatformFix(manager, provider)?.takeIf(::isValidLocation)
                    channel.trySend(loc)
                }
            }
            var remaining = activeProviders.size
            while (remaining > 0) {
                val candidate = channel.receive()
                remaining--
                if (candidate != null) {
                    coroutineContext.cancelChildren()
                    return@coroutineScope candidate
                }
            }
            null
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSinglePlatformFix(
        manager: LocationManager,
        provider: String
    ): Location? = suspendCancellableCoroutine { cont ->
        val signal = CancellationSignal()
        cont.invokeOnCancellation { runCatching { signal.cancel() } }
        try {
            LocationManagerCompat.getCurrentLocation(
                manager,
                provider,
                signal,
                ContextCompat.getMainExecutor(context),
                Consumer { location ->
                    if (cont.isActive) cont.resume(location)
                }
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(null)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchLastKnownLocation(): Location? = suspendCancellableCoroutine { cont ->
        try {
            fusedClient.lastLocation
                .addOnSuccessListener { location ->
                    if (cont.isActive) cont.resume(location)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }
                .addOnCanceledListener {
                    if (cont.isActive) cont.resume(null)
                }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(null)
        }
    }

    suspend fun reverseGeocodeLabel(lat: Double, lon: Double): String = withContext(Dispatchers.IO) {
        try {
            if (Geocoder.isPresent()) {
                val geocoder = Geocoder(context, Locale.getDefault())
                val formatted = withTimeoutOrNull(REVERSE_GEOCODE_TIMEOUT_MS) {
                    val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        suspendCancellableCoroutine { cont ->
                            geocoder.getFromLocation(lat, lon, 1) { list ->
                                if (cont.isActive) cont.resume(list)
                            }
                        }
                    } else {
                        // Legacy getFromLocation is blocking IPC; run off the timeout caller so
                        // withTimeoutOrNull resumes promptly if the geocoder backend stalls.
                        val deferred = CompletableDeferred<List<android.location.Address>?>()
                        legacyGeocoderScope.launch {
                            @Suppress("DEPRECATION")
                            val list = runCatching { geocoder.getFromLocation(lat, lon, 1) }.getOrNull()
                            deferred.complete(list)
                        }
                        deferred.await()
                    }
                    val first = addresses?.firstOrNull()
                    if (first != null) {
                        val city = first.locality ?: first.subAdminArea ?: first.featureName
                        val state = first.adminArea
                        listOfNotNull(city, state).distinct().joinToString(", ")
                    } else {
                        null
                    }
                }
                if (!formatted.isNullOrBlank()) return@withContext formatted
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // Fall through to coordinate label
        }
        formatCoordinates(lat, lon)
    }

    private fun formatCoordinates(lat: Double, lon: Double): String {
        return String.format(Locale.US, "%.3f°, %.3f°", lat, lon)
    }

    private companion object {
        const val MAX_CACHED_FIX_AGE_MS = 60_000L
        const val LAST_KNOWN_TIMEOUT_MS = 450L
        const val PLATFORM_FALLBACK_HEDGE_MS = 250L
        const val LIVE_FIX_WITH_FALLBACK_TIMEOUT_MS = 2_400L
        const val LIVE_FIX_COLD_TIMEOUT_MS = 4_200L
        const val MAX_LOCATION_QUERY_MS = 5_200L
        const val REVERSE_GEOCODE_TIMEOUT_MS = 1_200L
        val legacyGeocoderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
