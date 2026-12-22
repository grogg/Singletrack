package com.example.car

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Shared surface-callback lifecycle, trail selection, and outline-hydration helper
 * for Android Auto map screens ([CarNearbyTrailsScreen] and [CarOfflineRegionTrailsScreen]).
 */
internal class CarTrailMapSurfaceHost(
    private val carContext: CarContext,
    private val dataSource: CarTrailDataSource,
    private val screenScope: CoroutineScope,
    private val injectedRenderer: CarTrailMapSurfaceRenderer?,
    private val onTrailTapped: (Trail) -> Unit,
    private val onGeometryHydrated: () -> Unit
) {
    private var ownedRenderer: CarTrailMapSurfaceRenderer? = null
    private var geometryJob: Job? = null
    private val hydratedTrails = LinkedHashMap<String, Trail>()
    private val geometryAttemptedKeys = HashSet<String>()

    fun supportsMapWithContent(): Boolean {
        return runCatching { carContext.carAppApiLevel >= 7 }.getOrDefault(false)
    }

    fun resolveRenderer(): CarTrailMapSurfaceRenderer? {
        if (!supportsMapWithContent()) return null
        injectedRenderer?.let { return it }
        ownedRenderer?.let {
            attachIfNeeded(it)
            return it
        }

        val created = CarTrailMapSurfaceRenderer(
            context = carContext,
            isDarkMode = carContext.isDarkMode,
            onTrailTapped = onTrailTapped
        )
        ownedRenderer = created
        attachIfNeeded(created)
        return created
    }

    fun reattachSurfaceIfCreated() {
        if (!supportsMapWithContent()) return
        val existing = injectedRenderer ?: ownedRenderer ?: return
        existing.updateDarkMode(carContext.isDarkMode)
        if (injectedRenderer == null) {
            attachIfNeeded(existing)
        }
    }

    fun updateDarkMode(isDarkMode: Boolean) {
        (injectedRenderer ?: ownedRenderer)?.updateDarkMode(isDarkMode)
    }

    fun clearGeometryAttempts() {
        geometryJob?.cancel()
        geometryAttemptedKeys.clear()
    }

    fun release() {
        geometryJob?.cancel()
        ownedRenderer?.let { renderer ->
            detachIfActive(carContext, renderer)
            renderer.release()
        }
        ownedRenderer = null
    }

    fun filteredTrailsFor(
        loaded: CarTrailFeed.Loaded,
        selectedDifficulty: TrailDifficulty?
    ): List<Trail> {
        val hydrated = loaded.trails.map { hydratedTrails[it.osmKey] ?: it }
        val activeDifficulty = selectedDifficulty ?: return hydrated
        return hydrated.filter { it.difficulty == activeDifficulty }
    }

    fun resolveSelectedTrailKey(filtered: List<Trail>, currentKey: String?): String? {
        val validCurrent = currentKey?.takeIf { key -> filtered.any { it.osmKey == key } }
        return validCurrent ?: filtered.firstOrNull()?.osmKey
    }

    fun pushState(
        loaded: CarTrailFeed.Loaded,
        filtered: List<Trail>,
        selectedKey: String?,
        hasLiveLocation: Boolean,
        recenterCamera: Boolean
    ) {
        val renderer = resolveRenderer() ?: return
        renderer.updateMapState(
            trails = filtered,
            selectedTrailKey = selectedKey,
            originLat = loaded.originLat,
            originLon = loaded.originLon,
            hasLiveLocation = hasLiveLocation,
            recenterCamera = recenterCamera
        )
    }

    fun ensureTrailOutlineLoaded(trail: Trail) {
        if (trail.routeSegments.any { it.size >= 2 } || trail.geometry.size >= 2) return
        if (!geometryAttemptedKeys.add(trail.osmKey)) return

        geometryJob?.cancel()
        geometryJob = screenScope.launch {
            val points = try {
                dataSource.loadTrailGeometry(trail)
            } catch (ce: CancellationException) {
                geometryAttemptedKeys.remove(trail.osmKey)
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            if (points.size >= 2) {
                hydratedTrails[trail.osmKey] = trail.copy(
                    geometry = points,
                    routeSegments = listOf(points)
                )
                onGeometryHydrated()
            }
        }
    }

    private fun attachIfNeeded(renderer: CarTrailMapSurfaceRenderer) {
        if (activeSurfaceCallback === renderer) return
        activeSurfaceCallback = renderer
        runCatching {
            carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
        }
    }

    companion object {
        @Volatile
        private var activeSurfaceCallback: CarTrailMapSurfaceRenderer? = null

        private fun detachIfActive(carContext: CarContext, renderer: CarTrailMapSurfaceRenderer) {
            if (activeSurfaceCallback !== renderer) return
            activeSurfaceCallback = null
            runCatching {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
            }
        }

        fun updateActiveDarkMode(isDarkMode: Boolean) {
            activeSurfaceCallback?.updateDarkMode(isDarkMode)
        }
    }
}
