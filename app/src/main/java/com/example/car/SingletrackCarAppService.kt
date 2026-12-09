package com.example.car

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

class SingletrackCarAppService : CarAppService() {

    @SuppressLint("PrivateResource")
    override fun createHostValidator(): HostValidator {
        return if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(): Session {
        return SingletrackCarSession()
    }

    override fun onCreateSession(sessionInfo: SessionInfo): Session {
        return SingletrackCarSession()
    }
}

class SingletrackCarSession(
    private val dataSourceFactory: (CarContext) -> CarTrailDataSource = { DefaultCarTrailDataSource(it) }
) : Session() {

    private var mapSurfaceRenderer: CarTrailMapSurfaceRenderer? = null
    private var nearbyTrailsScreen: CarNearbyTrailsScreen? = null

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    mapSurfaceRenderer?.release()
                    mapSurfaceRenderer = null
                    nearbyTrailsScreen = null
                }
            }
        )
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val renderer = CarTrailMapSurfaceRenderer(
            context = carContext,
            isDarkMode = carContext.isDarkMode,
            onTrailTapped = { tappedTrail ->
                nearbyTrailsScreen?.onTrailTappedOnMap(tappedTrail)
            }
        )
        mapSurfaceRenderer = renderer
        runCatching {
            carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
        }
        val screen = CarNearbyTrailsScreen(
            carContext = carContext,
            dataSource = dataSourceFactory(carContext),
            mapSurfaceRenderer = renderer
        )
        nearbyTrailsScreen = screen
        return screen
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        super.onCarConfigurationChanged(newConfiguration)
        mapSurfaceRenderer?.updateDarkMode(carContext.isDarkMode)
    }
}
