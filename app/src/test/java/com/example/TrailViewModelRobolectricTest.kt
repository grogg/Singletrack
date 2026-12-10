package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.export.GpxTrackParser
import com.example.data.local.AppPreferences
import com.example.data.local.GpxTrackStorage
import com.example.data.local.SingletrackDatabase
import com.example.data.location.DeviceLocationResult
import com.example.data.location.LocationProvider
import com.example.data.location.RideNotificationSnapshot
import com.example.data.location.RideRecordingService
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.ui.viewmodel.TrailViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailViewModelRobolectricTest {

    private fun awaitSavedRide(
        viewModel: TrailViewModel,
        title: String,
        timeoutMs: Long = 10_000L
    ): RecordedRide {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            val match = viewModel.uiState.value.recordedRides.firstOrNull { it.title == title }
            if (match != null) return match
            Thread.sleep(25L)
        }
        return viewModel.uiState.value.recordedRides.first { it.title == title }
    }

    @Test
    fun `starting gpx navigation starts ride recording and stopping navigation finishes and saves it`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val storage = GpxTrackStorage(app)
        val track = GpxTrackParser.buildTrack(
            id = "auto-record-track",
            name = "Captain Ahab Loop",
            fileName = "ahab.gpx",
            rawPoints = listOf(
                Triple(38.5250, -109.5930, 1280.0),
                Triple(38.5290, -109.5970, 1340.0)
            )
        )
        storage.saveActiveTrack(track)

        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            val deadline = System.currentTimeMillis() + 10_000L
            while (viewModel.uiState.value.gpxNavigation.track == null && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            assertNotNull(
                "Expected saved GPX track to load",
                viewModel.uiState.value.gpxNavigation.track
            )
            assertEquals(RideRecordingStatus.IDLE, viewModel.uiState.value.activeRide.status)

            viewModel.startGpxNavigation()
            ShadowLooper.idleMainLooper()

            val startedState = viewModel.uiState.value
            assertTrue(startedState.gpxNavigation.isNavigating)
            assertEquals(RideRecordingStatus.RECORDING, startedState.activeRide.status)
            assertEquals("Captain Ahab Loop", startedState.activeRide.targetTrailName)

            viewModel.stopGpxNavigation()
            val savedRide = awaitSavedRide(viewModel, "Captain Ahab Loop Ride")

            val stoppedState = viewModel.uiState.value
            assertFalse(stoppedState.gpxNavigation.isNavigating)
            assertEquals(RideRecordingStatus.IDLE, stoppedState.activeRide.status)
            assertEquals("Captain Ahab Loop Ride", savedRide.title)
            assertEquals("Captain Ahab Loop", savedRide.trailName)
        } finally {
            viewModel.stopGpxNavigation()
            viewModel.discardRide()
            store.clear()
            storage.clearActiveTrack()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `starting gpx navigation preserves an already active or paused ride and stopping saves it`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val storage = GpxTrackStorage(app)
        val track = GpxTrackParser.buildTrack(
            id = "preserve-ride-track",
            name = "Hymasa Trail",
            fileName = "hymasa.gpx",
            rawPoints = listOf(
                Triple(38.5320, -109.5910, 1210.0),
                Triple(38.5360, -109.5960, 1270.0)
            )
        )
        storage.saveActiveTrack(track)

        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            val deadline = System.currentTimeMillis() + 10_000L
            while (viewModel.uiState.value.gpxNavigation.track == null && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            assertNotNull(viewModel.uiState.value.gpxNavigation.track)

            viewModel.startRide(trailName = "Existing Ride")
            ShadowLooper.idleMainLooper()
            val originalStartTime = viewModel.uiState.value.activeRide.startTimeMillis

            viewModel.startGpxNavigation()
            ShadowLooper.idleMainLooper()

            val afterRecordingNav = viewModel.uiState.value
            assertTrue(afterRecordingNav.gpxNavigation.isNavigating)
            assertEquals(RideRecordingStatus.RECORDING, afterRecordingNav.activeRide.status)
            assertEquals("Existing Ride", afterRecordingNav.activeRide.targetTrailName)
            assertEquals(originalStartTime, afterRecordingNav.activeRide.startTimeMillis)

            viewModel.stopGpxNavigation()
            val savedActive = awaitSavedRide(viewModel, "Existing Ride Ride")
            assertEquals(RideRecordingStatus.IDLE, viewModel.uiState.value.activeRide.status)
            assertEquals("Existing Ride", savedActive.trailName)

            viewModel.startRide(trailName = "Paused Ride")
            viewModel.pauseRide()
            ShadowLooper.idleMainLooper()
            val pausedStartTime = viewModel.uiState.value.activeRide.startTimeMillis

            viewModel.startGpxNavigation()
            ShadowLooper.idleMainLooper()

            val afterPausedNav = viewModel.uiState.value
            assertTrue(afterPausedNav.gpxNavigation.isNavigating)
            assertEquals(RideRecordingStatus.PAUSED, afterPausedNav.activeRide.status)
            assertEquals("Paused Ride", afterPausedNav.activeRide.targetTrailName)
            assertEquals(pausedStartTime, afterPausedNav.activeRide.startTimeMillis)

            viewModel.stopGpxNavigation()
            val savedPaused = awaitSavedRide(viewModel, "Paused Ride Ride")
            assertFalse(viewModel.uiState.value.gpxNavigation.isNavigating)
            assertEquals(RideRecordingStatus.IDLE, viewModel.uiState.value.activeRide.status)
            assertEquals("Paused Ride", savedPaused.trailName)
        } finally {
            viewModel.stopGpxNavigation()
            viewModel.discardRide()
            store.clear()
            storage.clearActiveTrack()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `clearing idle gpx track does not finish an unrelated active ride`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val storage = GpxTrackStorage(app)
        val track = GpxTrackParser.buildTrack(
            id = "idle-clear-track",
            name = "Porcupine Rim",
            fileName = "porcupine.gpx",
            rawPoints = listOf(
                Triple(38.5700, -109.4900, 1450.0),
                Triple(38.5740, -109.4940, 1410.0)
            )
        )
        storage.saveActiveTrack(track)

        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            val deadline = System.currentTimeMillis() + 10_000L
            while (viewModel.uiState.value.gpxNavigation.track == null && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            assertNotNull(viewModel.uiState.value.gpxNavigation.track)

            viewModel.startRide(trailName = "Standalone Ride")
            ShadowLooper.idleMainLooper()

            viewModel.clearGpxTrack()
            ShadowLooper.idleMainLooper()

            val state = viewModel.uiState.value
            assertEquals(null, state.gpxNavigation.track)
            assertEquals(RideRecordingStatus.RECORDING, state.activeRide.status)
            assertEquals("Standalone Ride", state.activeRide.targetTrailName)
        } finally {
            viewModel.discardRide()
            store.clear()
            storage.clearActiveTrack()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `debounced coordinate place search resolves offline location and clearing resets results`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            viewModel.updatePlaceSearchQuery("38.5733, -109.5498")

            val deadline = System.currentTimeMillis() + 5_000L
            while (viewModel.uiState.value.placeSearchResults.isEmpty() && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper(350L, TimeUnit.MILLISECONDS)
                Thread.sleep(25L)
            }

            val results = viewModel.uiState.value.placeSearchResults
            assertEquals(1, results.size)
            assertEquals(38.5733, results.first().lat, 0.0001)
            assertEquals(-109.5498, results.first().lon, 0.0001)
            assertFalse(viewModel.uiState.value.isSearchingPlaces)

            viewModel.updatePlaceSearchQuery("")
            ShadowLooper.idleMainLooper()
            assertTrue(viewModel.uiState.value.placeSearchResults.isEmpty())
            assertFalse(viewModel.uiState.value.isSearchingPlaces)
        } finally {
            store.clear()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `ride recording notification formats metrics units and actions for recording and paused states`() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        val recordingNotification = RideRecordingService.buildNotification(
            context = app,
            snapshot = RideNotificationSnapshot(
                status = RideRecordingStatus.RECORDING,
                trailName = "The Whole Enchilada",
                elapsedSeconds = 3725L,
                distanceMiles = 12.34,
                currentSpeedMph = 14.5,
                elevationGainFeet = 1250.0,
                measurementUnit = MeasurementUnit.IMPERIAL,
                heartRateBpm = 152
            )
        )
        assertEquals(RideRecordingService.CHANNEL_ID, recordingNotification.channelId)
        assertTrue((recordingNotification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertEquals(
            "Recording: The Whole Enchilada",
            recordingNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        )
        val recText = recordingNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(recText.contains("01:02:05"))
        assertTrue(recText.contains("12.34 mi"))
        assertTrue(recText.contains("14.5 mph"))
        val bigText = recordingNotification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        assertTrue(bigText.contains("Gain +1,250 ft"))
        assertTrue(bigText.contains("152 bpm"))
        assertEquals(listOf("Pause", "Finish"), recordingNotification.actions.map { it.title.toString() })

        val pausedMetricNotification = RideRecordingService.buildNotification(
            context = app,
            snapshot = RideNotificationSnapshot(
                status = RideRecordingStatus.PAUSED,
                trailName = null,
                elapsedSeconds = 95L,
                distanceMiles = 1.0,
                currentSpeedMph = 0.0,
                measurementUnit = MeasurementUnit.METRIC
            )
        )
        assertEquals(
            "Ride Paused",
            pausedMetricNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        )
        val pausedText = pausedMetricNotification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(pausedText.contains("00:01:35"))
        assertTrue(pausedText.contains("1.61 km"))
        assertTrue(pausedText.contains("0.0 km/h"))
        assertEquals(listOf("Resume", "Finish"), pausedMetricNotification.actions.map { it.title.toString() })
    }

    @Test
    fun `ride recording starts notification service updates on pause and resume and stops on finish`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS
        )
        val notificationManager = app.getSystemService(NotificationManager::class.java)

        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            viewModel.startRide(trailName = "Amasa Back")
            ShadowLooper.idleMainLooper()

            val startedServiceIntent = shadowOf(app).nextStartedService
            assertNotNull("Expected RideRecordingService to be started", startedServiceIntent)
            assertEquals(RideRecordingService::class.java.name, startedServiceIntent.component?.className)

            val serviceController = Robolectric.buildService(RideRecordingService::class.java, startedServiceIntent)
            serviceController.create().startCommand(0, 0)
            ShadowLooper.idleMainLooper()

            val activeNotification = shadowOf(notificationManager).getNotification(RideRecordingService.NOTIFICATION_ID)
            assertNotNull(activeNotification)
            assertEquals(
                "Recording: Amasa Back",
                activeNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            )

            // Pause via notification action intent
            val pauseIntent = Intent(app, RideRecordingService::class.java).apply {
                action = RideRecordingService.ACTION_PAUSE
            }
            serviceController.get().onStartCommand(pauseIntent, 0, 1)
            ShadowLooper.idleMainLooper()
            assertEquals(RideRecordingStatus.PAUSED, viewModel.uiState.value.activeRide.status)

            val pausedNotification = shadowOf(notificationManager).getNotification(RideRecordingService.NOTIFICATION_ID)
            assertNotNull(pausedNotification)
            assertEquals(
                "Paused: Amasa Back",
                pausedNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            )

            // Resume via notification action intent
            val resumeIntent = Intent(app, RideRecordingService::class.java).apply {
                action = RideRecordingService.ACTION_RESUME
            }
            serviceController.get().onStartCommand(resumeIntent, 0, 2)
            ShadowLooper.idleMainLooper()
            assertEquals(RideRecordingStatus.RECORDING, viewModel.uiState.value.activeRide.status)

            // Finish via notification action intent saves ride and clears notification
            val finishIntent = Intent(app, RideRecordingService::class.java).apply {
                action = RideRecordingService.ACTION_FINISH
            }
            serviceController.get().onStartCommand(finishIntent, 0, 3)
            val savedRide = awaitSavedRide(viewModel, "Amasa Back Ride")
            assertEquals("Amasa Back Ride", savedRide.title)
            assertEquals(RideRecordingStatus.IDLE, viewModel.uiState.value.activeRide.status)
            assertNull(shadowOf(notificationManager).getNotification(RideRecordingService.NOTIFICATION_ID))
        } finally {
            viewModel.discardRide()
            RideRecordingService.stopNotification(app)
            store.clear()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `startup without default offline map finishes GPS query cleanly within timeout when no fix is available`() {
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
            val deadline = System.currentTimeMillis() + 8_000L
            while (System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper(100L, TimeUnit.MILLISECONDS)
                val current = viewModel.uiState.value
                if (!current.isLocating && (current.activeLocation != null || current.locationUnavailableReason != null)) {
                    break
                }
                Thread.sleep(25L)
            }
            ShadowLooper.idleMainLooper()
            val state = viewModel.uiState.value
            assertFalse("Expected isLocating to complete rather than hang indefinitely", state.isLocating)
            assertNotNull(
                "Expected either a location or an unavailable reason after timeout",
                state.activeLocation ?: state.locationUnavailableReason
            )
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
    fun `location provider returns recent platform lastKnown location immediately without hanging`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val recentFix = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 38.5733
            longitude = -109.5498
            accuracy = 12f
            time = System.currentTimeMillis()
        }
        shadowOf(locationManager).setLastKnownLocation(LocationManager.GPS_PROVIDER, recentFix)

        val provider = LocationProvider(app)
        val startMs = System.currentTimeMillis()
        val result = provider.getCurrentLocation(resolveLabel = false)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue(result is DeviceLocationResult.Success)
        val success = result as DeviceLocationResult.Success
        assertEquals(38.5733, success.lat, 0.0001)
        assertEquals(-109.5498, success.lon, 0.0001)
        assertTrue("Expected cached platform fix to return quickly (took ${elapsedMs}ms)", elapsedMs < 2_000L)
    }
}
