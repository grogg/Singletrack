package com.example.car

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator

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

    override fun onCreateScreen(intent: Intent): Screen {
        return CarNearbyTrailsScreen(carContext, dataSourceFactory(carContext))
    }
}
