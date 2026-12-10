package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppPreferences
import com.example.data.local.CachedTrailEntity
import com.example.data.local.OfflineRegionEntity
import com.example.data.local.SingletrackDatabase
import com.example.data.location.DeviceLocationResult
import com.example.data.location.LocationProvider
import com.example.domain.model.LocationPlace
import com.example.domain.model.TrailDifficulty
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.TrailViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GpsSwitchRobolectricTest {

    @Suppress("DEPRECATION")
    @Test
    fun `selecting current gps when offline map is already loaded switches away from offline region and clears filters`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val prefs = AppPreferences(app)
        prefs.loadOfflineMapsByDefault = true

        val dao = SingletrackDatabase.getInstance(app).offlineTrailDao()
        val offlineRegionId = "region_38.57_-109.55"
        runBlocking {
            dao.replaceRegionWithTrails(
                region = OfflineRegionEntity(
                    id = offlineRegionId,
                    name = "Moab, UT",
                    centerLat = 38.5733,
                    centerLon = -109.5498,
                    radiusMiles = 20.0,
                    trailCount = 1,
                    downloadedAtMillis = System.currentTimeMillis(),
                    approxSizeBytes = 2048L,
                    hasFullGeometry = true
                ),
                trails = listOf(
                    CachedTrailEntity(
                        osmKey = "way/111",
                        regionId = offlineRegionId,
                        osmType = "way",
                        osmId = 111L,
                        name = "Slickrock Bike Trail",
                        difficultyName = TrailDifficulty.ADVANCED.name,
                        rawDifficultyTag = "2",
                        surface = "Rock",
                        centerLat = 38.58,
                        centerLon = -109.52,
                        lengthMiles = 10.5,
                        operatorName = null,
                        networkName = null,
                        description = null,
                        oneway = null,
                        uphillScale = null,
                        isDesignatedMtb = true,
                        geometryEncoded = "38.58,-109.52;38.59,-109.51"
                    )
                )
            )
        }

        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            val startupDeadline = System.currentTimeMillis() + 8_000L
            while (viewModel.uiState.value.activeLocation?.name != "Moab, UT" &&
                System.currentTimeMillis() < startupDeadline
            ) {
                ShadowLooper.idleMainLooper(100L, TimeUnit.MILLISECONDS)
                Thread.sleep(25L)
            }
            assertEquals("Moab, UT", viewModel.uiState.value.activeLocation?.name)
            assertTrue(viewModel.uiState.value.isFromOfflineCache)

            viewModel.updateSearchQuery("Slickrock")
            viewModel.selectDifficultyFilter(TrailDifficulty.ADVANCED)
            viewModel.selectDestination(AppDestination.OFFLINE)

            // Provide a current GPS fix in Bellingham, WA while Moab offline map is loaded
            val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val bellinghamFix = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 48.7519
                longitude = -122.4787
                accuracy = 8f
                time = System.currentTimeMillis()
            }
            shadowOf(locationManager).setLastKnownLocation(LocationManager.GPS_PROVIDER, bellinghamFix)

            viewModel.locateAndScanCurrentPosition(forceRefresh = true)

            val switchDeadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < switchDeadline) {
                ShadowLooper.idleMainLooper(100L, TimeUnit.MILLISECONDS)
                val current = viewModel.uiState.value
                if (!current.isLocating && current.activeLocation?.isCurrentGps == true) {
                    break
                }
                Thread.sleep(25L)
            }

            val updated = viewModel.uiState.value
            val active = updated.activeLocation
            assertNotNull(active)
            assertTrue("Expected active location to switch to current GPS", active!!.isCurrentGps)
            assertEquals(48.7519, active.lat, 0.001)
            assertEquals(-122.4787, active.lon, 0.001)
            assertEquals(AppDestination.EXPLORE, updated.currentDestination)
            assertEquals("", updated.searchQuery)
            assertNull(updated.selectedDifficulty)
            assertFalse("Offline cache banner from previous region must be cleared", updated.isFromOfflineCache)
            assertNull(updated.activeOfflineRegionName)
        } finally {
            store.clear()
            ShadowLooper.idleMainLooper()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `selecting current gps when custom map is loaded and gps is unavailable surfaces feedback instead of silently reloading`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val prefs = AppPreferences(app)
        prefs.loadOfflineMapsByDefault = false

        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            viewModel.selectCustomLocation(LocationPlace("Sedona, AZ", 34.8697, -111.7610, isCurrentGps = false))
            ShadowLooper.idleMainLooper()
            assertEquals("Sedona, AZ", viewModel.uiState.value.activeLocation?.name)

            viewModel.locateAndScanCurrentPosition(forceRefresh = true)

            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper(100L, TimeUnit.MILLISECONDS)
                val current = viewModel.uiState.value
                if (!current.isLocating && current.snackbarMessage != null) {
                    break
                }
                Thread.sleep(25L)
            }

            val state = viewModel.uiState.value
            assertFalse(state.isLocating)
            assertNotNull("Expected user-visible error message when GPS fails over a loaded map", state.snackbarMessage)
        } finally {
            store.clear()
            ShadowLooper.idleMainLooper()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `location provider uses enabled gps provider when network and fused providers are disabled`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        shadowOf(locationManager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
        shadowOf(locationManager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val gpsFix = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 35.2334
            longitude = -82.7343
            accuracy = 6f
            time = System.currentTimeMillis()
        }
        shadowOf(locationManager).setLastKnownLocation(LocationManager.GPS_PROVIDER, gpsFix)

        val provider = LocationProvider(app)
        val result = provider.getCurrentLocation(resolveLabel = false, forceFreshFix = true)
        assertTrue(result is DeviceLocationResult.Success)
        val success = result as DeviceLocationResult.Success
        assertEquals(35.2334, success.lat, 0.0001)
        assertEquals(-82.7343, success.lon, 0.0001)
    }
}
