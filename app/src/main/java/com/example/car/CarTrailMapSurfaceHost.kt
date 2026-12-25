package com.example.car

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.WeakHashMap

/**
 * Shares a single session-scoped [CarTrailMapSurfaceRenderer] across Android Auto map screens
 * ([CarNearbyTrailsScreen] and [CarOfflineRegionTrailsScreen]) so `AppManager.setSurfaceCallback`
 * is registered once per session and never drops `SurfaceContainer` or gesture callbacks on navigation.
 */
internal class CarTrailMapSurfaceHost(
    private val carContext: CarContext,
    private val dataSource: CarTrailDataSource,
    private val screenScope: CoroutineScope,
    private val injectedRenderer: CarTrailMapSurfaceRenderer?,
    private val onTrailTapped: (Trail) -> Unit,
    private val onGeometryHydrated: () -> Unit
) {
    private val ownerToken = Any()
    private var geometryJob: Job? = null
    private var locateJob: Job? = null
    private val hydratedTrails = LinkedHashMap<String, Trail>()
    private val geometryAttemptedKeys = HashSet<String>()

    fun supportsMapWithContent(): Boolean {
        return runCatching { carContext.carAppApiLevel >= 7 }.getOrDefault(false)
    }

    /**
     * Returns the active renderer for this session (or the test-injected renderer) and ensures
     * this screen receives map-tap events without replacing `AppManager`'s registered callback.
     */
    fun resolveRenderer(): CarTrailMapSurfaceRenderer? {
        if (!supportsMapWithContent()) return null
        val renderer = injectedRenderer ?: getOrCreateSessionRenderer(carContext)
        renderer.updateDarkMode(carContext.isDarkMode)
        if (activeOwnerFor(renderer) === ownerToken) {
            renderer.setOnTrailTappedListener(onTrailTapped)
        }
        return renderer
    }

    /**
     * Claims ownership of the session renderer for this screen. Returns `true` when ownership
     * transferred from another screen so callers know to push their trails and recenter.
     */
    fun claimSurface(): Boolean {
        if (!supportsMapWithContent()) return false
        val renderer = injectedRenderer ?: getOrCreateSessionRenderer(carContext)
        val transferred = setActiveOwner(renderer, ownerToken)
        renderer.updateDarkMode(carContext.isDarkMode)
        renderer.setOnTrailTappedListener(onTrailTapped)
        return transferred
    }

    fun updateDarkMode(isDarkMode: Boolean) {
        if (!supportsMapWithContent()) return
        val renderer = injectedRenderer ?: sessionRenderers[carContext]?.renderer ?: return
        renderer.updateDarkMode(isDarkMode)
    }

    fun clearGeometryAttempts() {
        geometryJob?.cancel()
        geometryAttemptedKeys.clear()
    }

    fun release() {
        geometryJob?.cancel()
        locateJob?.cancel()
        val renderer = injectedRenderer ?: sessionRenderers[carContext]?.renderer ?: return
        if (clearOwnerIfMatches(renderer, ownerToken)) {
            renderer.setOnTrailTappedListener {}
        }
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
        val transferred = claimSurface()
        val renderer = resolveRenderer() ?: return
        renderer.updateMapState(
            trails = filtered,
            selectedTrailKey = selectedKey,
            originLat = loaded.originLat,
            originLon = loaded.originLon,
            hasLiveLocation = hasLiveLocation,
            recenterCamera = recenterCamera || transferred,
            userLat = loaded.userLat,
            userLon = loaded.userLon
        )
    }

    fun centerOnUserLocation() {
        val renderer = resolveRenderer() ?: return
        renderer.recenterOnUserLocation()
        if (!renderer.hasExplicitUserLocation() && dataSource.hasLocationPermission()) {
            locateJob?.cancel()
            locateJob = screenScope.launch {
                val userPoint = try {
                    dataSource.getLastKnownUserLocation()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                } ?: return@launch
                if (activeOwnerFor(renderer) === ownerToken) {
                    renderer.updateUserLocation(userPoint.lat, userPoint.lon, recenter = true)
                }
            }
        }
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

    companion object {
        private class SessionSurfaceEntry(
            val renderer: CarTrailMapSurfaceRenderer,
            var ownerToken: Any? = null
        )

        private val sessionRenderers = WeakHashMap<CarContext, SessionSurfaceEntry>()
        private val injectedOwners = WeakHashMap<CarTrailMapSurfaceRenderer, Any>()

        private fun getOrCreateSessionRenderer(carContext: CarContext): CarTrailMapSurfaceRenderer {
            sessionRenderers[carContext]?.let { return it.renderer }
            val created = CarTrailMapSurfaceRenderer(
                context = carContext,
                isDarkMode = carContext.isDarkMode
            )
            sessionRenderers[carContext] = SessionSurfaceEntry(renderer = created)
            runCatching {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(created)
            }
            return created
        }

        private fun activeOwnerFor(renderer: CarTrailMapSurfaceRenderer): Any? {
            sessionRenderers.values.firstOrNull { it.renderer === renderer }?.let { return it.ownerToken }
            return injectedOwners[renderer]
        }

        private fun setActiveOwner(renderer: CarTrailMapSurfaceRenderer, token: Any): Boolean {
            val entry = sessionRenderers.values.firstOrNull { it.renderer === renderer }
            if (entry != null) {
                val changed = entry.ownerToken !== token
                entry.ownerToken = token
                return changed
            }
            val previous = injectedOwners.put(renderer, token)
            return previous !== token
        }

        private fun clearOwnerIfMatches(renderer: CarTrailMapSurfaceRenderer, token: Any): Boolean {
            val entry = sessionRenderers.values.firstOrNull { it.renderer === renderer }
            if (entry != null) {
                if (entry.ownerToken !== token) return false
                entry.ownerToken = null
                return true
            }
            if (injectedOwners[renderer] !== token) return false
            injectedOwners.remove(renderer)
            return true
        }

        fun updateActiveDarkMode(carContext: CarContext, isDarkMode: Boolean) {
            sessionRenderers[carContext]?.renderer?.updateDarkMode(isDarkMode)
        }

        fun releaseSession(carContext: CarContext) {
            val entry = sessionRenderers.remove(carContext) ?: return
            runCatching {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
            }
            entry.renderer.release()
        }
    }
}
