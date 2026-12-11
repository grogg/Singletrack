package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.audio.VoiceCueAlertEngine
import com.example.data.audio.VoiceCueSpeaker
import com.example.data.bluetooth.BleCyclingSensorManager
import com.example.data.export.GpxTrackParser
import com.example.data.health.HealthConnectSyncManager
import com.example.data.local.AppPreferences
import com.example.data.local.CachedTrailEntity
import com.example.data.local.GeometrySerializer
import com.example.data.local.GpxTrackStorage
import com.example.data.local.OfflineRegionEntity
import com.example.data.local.SingletrackDatabase
import com.example.data.location.DeviceLocationResult
import com.example.data.location.LocationProvider
import com.example.data.location.RideNotificationSnapshot
import com.example.data.location.RideRecordingService
import com.example.data.location.RideTracker
import com.example.data.repository.RideRepository
import com.example.domain.model.GeoPoint
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.domain.model.TrailDifficulty
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.MainUiState
import com.example.ui.viewmodel.RideRecordingController
import com.example.ui.viewmodel.TrailViewModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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

    @Test
    fun `openExternalGpxFile parses file uri switches to Ride tab and opens full screen GPX viewer`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempFile = File(app.cacheDir, "external_test_route.gpx").apply {
            writeText(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <gpx version="1.1">
                  <trk>
                    <name>Mag 7 Epic</name>
                    <trkseg>
                      <trkpt lat="38.5800" lon="-109.6200"><ele>1420.0</ele></trkpt>
                      <trkpt lat="38.5850" lon="-109.6150"><ele>1460.0</ele></trkpt>
                    </trkseg>
                  </trk>
                </gpx>
                """.trimIndent()
            )
        }

        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            viewModel.openExternalGpxFile(Uri.fromFile(tempFile))

            val deadline = System.currentTimeMillis() + 8_000L
            while (viewModel.uiState.value.gpxNavigation.track?.name != "Mag 7 Epic" &&
                System.currentTimeMillis() < deadline
            ) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            ShadowLooper.idleMainLooper()

            val state = viewModel.uiState.value
            assertEquals(AppDestination.RIDE, state.currentDestination)
            assertEquals("Mag 7 Epic", state.gpxNavigation.track?.name)
            assertTrue("Expected external GPX file open to launch full-screen GPX viewer", state.gpxNavigation.isFullScreenMap)
        } finally {
            viewModel.clearGpxTrack()
            store.clear()
            tempFile.delete()
            GpxTrackStorage(app).clearActiveTrack()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `free ride recording without preselected trail resolves trail name from nearby offline trail on finish`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val dao = SingletrackDatabase.getInstance(app).offlineTrailDao()
        val region = OfflineRegionEntity(
            id = "region_moab_match",
            name = "Moab Match",
            centerLat = 38.5733,
            centerLon = -109.5498,
            radiusMiles = 20.0,
            trailCount = 1,
            downloadedAtMillis = 1_700_000_000_000L,
            approxSizeBytes = 2048L,
            hasFullGeometry = true
        )
        val cachedTrail = CachedTrailEntity(
            regionId = region.id,
            osmKey = "way/7777",
            osmType = "way",
            osmId = 7777L,
            name = "Pipe Dream",
            difficultyName = TrailDifficulty.INTERMEDIATE.name,
            rawDifficultyTag = "mtb:scale=1",
            surface = "Dirt",
            centerLat = 38.5733,
            centerLon = -109.5498,
            lengthMiles = 2.0,
            operatorName = null,
            networkName = null,
            description = null,
            oneway = null,
            uphillScale = null,
            isDesignatedMtb = true,
            geometryEncoded = GeometrySerializer.encodeSegments(
                listOf(
                    listOf(
                        GeoPoint(38.5730, -109.5500),
                        GeoPoint(38.5760, -109.5500)
                    )
                )
            )
        )
        dao.replaceRegionWithTrails(region, listOf(cachedTrail))

        val rideRepo = RideRepository(dao)
        val uiState = MutableStateFlow(MainUiState(hasLocationPermission = true))
        val gpsFlow = MutableSharedFlow<Location>(extraBufferCapacity = 8)
        val fakeTracker = object : RideTracker(app) {
            override fun trackLocationUpdates(): Flow<Location> = gpsFlow
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = RideRecordingController(
            application = app,
            scope = scope,
            uiState = uiState,
            rideRepository = rideRepo,
            locationProvider = LocationProvider(app),
            rideTracker = fakeTracker,
            bleSensorManager = BleCyclingSensorManager(app),
            healthConnectSyncManager = HealthConnectSyncManager(app),
            voiceCueAlertEngine = VoiceCueAlertEngine(),
            voiceCueSpeaker = object : VoiceCueSpeaker {
                override fun speak(text: String, interrupt: Boolean) = Unit
                override fun stop() = Unit
                override fun release() = Unit
            },
            onConnectPairedSensors = {},
            onSyncGpxGpsLoop = {},
            onGpxTransitionDuringRide = { _, _ -> }
        )

        try {
            controller.startRide(trailName = null)
            ShadowLooper.idleMainLooper()

            val pt1 = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 38.5735
                longitude = -109.5500
                accuracy = 8f
                speed = 4.5f
                time = System.currentTimeMillis()
            }
            val pt2 = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 38.5750
                longitude = -109.5500
                accuracy = 8f
                speed = 5.0f
                time = System.currentTimeMillis() + 5_000L
            }
            assertTrue(gpsFlow.tryEmit(pt1))
            assertTrue(gpsFlow.tryEmit(pt2))
            ShadowLooper.idleMainLooper()

            controller.finishAndSaveRide()
            ShadowLooper.idleMainLooper()

            var saved: RecordedRide? = null
            val deadline = System.currentTimeMillis() + 8_000L
            while (System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                saved = rideRepo.observeRecordedRides().first().firstOrNull()
                if (saved != null) break
                Thread.sleep(25L)
            }
            assertNotNull("Expected finished ride to be saved to Room", saved)
            assertEquals("Pipe Dream", saved!!.trailName)
            assertEquals("Pipe Dream Ride", saved.title)
            assertTrue(saved.endTimeMillis >= saved.startTimeMillis)
        } finally {
            controller.discardRide()
            controller.clear()
            scope.cancel()
            RideRecordingService.stopNotification(app)
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `completedTrailLogs queries only rides that remain saved in Room and updates when rides are deleted`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
            start()
            join()
        }

        val dao = SingletrackDatabase.getInstance(app).offlineTrailDao()
        val rideRepo = RideRepository(dao)

        val fastRide = RecordedRide(
            id = "saved-fast",
            title = "Amasa Fast",
            trailName = "Amasa Back",
            startTimeMillis = 1_700_200_000_000L,
            endTimeMillis = 1_700_201_200_000L,
            durationSeconds = 1_200L,
            distanceMiles = 6.0,
            avgSpeedMph = 15.0,
            maxSpeedMph = 22.0,
            elevationGainFeet = 600.0,
            routePoints = listOf(GeoPoint(38.53, -109.59), GeoPoint(38.54, -109.58))
        )
        val slowRide = RecordedRide(
            id = "saved-slow",
            title = "Amasa Cruise",
            trailName = "Amasa Back",
            startTimeMillis = 1_700_100_000_000L,
            endTimeMillis = 1_700_101_900_000L,
            durationSeconds = 1_900L,
            distanceMiles = 6.0,
            avgSpeedMph = 10.5,
            maxSpeedMph = 18.0,
            elevationGainFeet = 600.0,
            routePoints = listOf(GeoPoint(38.53, -109.59), GeoPoint(38.54, -109.58))
        )
        rideRepo.saveRide(fastRide)
        rideRepo.saveRide(slowRide)

        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            val deadline1 = System.currentTimeMillis() + 6_000L
            while (viewModel.uiState.value.completedTrailLogs.isEmpty() && System.currentTimeMillis() < deadline1) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            ShadowLooper.idleMainLooper()

            viewModel.selectDestination(AppDestination.LOGS)
            assertEquals(AppDestination.LOGS, viewModel.uiState.value.currentDestination)
            val initialLog = viewModel.uiState.value.completedTrailLogs.single()
            assertEquals("Amasa Back", initialLog.trailName)
            assertEquals(1_200L, initialLog.bestTimeSeconds)
            assertEquals(2, initialLog.totalRides)

            // Deleting the faster ride updates Logs best time strictly from remaining saved rides
            viewModel.deleteRide("saved-fast")
            val deadline2 = System.currentTimeMillis() + 6_000L
            while ((viewModel.uiState.value.completedTrailLogs.firstOrNull()?.totalRides ?: 0) > 1 &&
                System.currentTimeMillis() < deadline2
            ) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            ShadowLooper.idleMainLooper()

            val afterFirstDelete = viewModel.uiState.value.completedTrailLogs.single()
            assertEquals(1_900L, afterFirstDelete.bestTimeSeconds)
            assertEquals(1, afterFirstDelete.totalRides)

            // Deleting the last ride removes the trail completely from Logs
            viewModel.deleteRide("saved-slow")
            val deadline3 = System.currentTimeMillis() + 6_000L
            while (viewModel.uiState.value.completedTrailLogs.isNotEmpty() && System.currentTimeMillis() < deadline3) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            ShadowLooper.idleMainLooper()

            assertTrue(viewModel.uiState.value.completedTrailLogs.isEmpty())
        } finally {
            store.clear()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `archiving a ride hides it from Ride tab while keeping it in Logs and allows restoring`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
            start()
            join()
        }

        val dao = SingletrackDatabase.getInstance(app).offlineTrailDao()
        val rideRepo = RideRepository(dao)

        val fastRide = RecordedRide(
            id = "archive-fast",
            title = "Whole Enchilada Best",
            trailName = "Whole Enchilada",
            startTimeMillis = 1_700_300_000_000L,
            endTimeMillis = 1_700_301_200_000L,
            durationSeconds = 1_200L,
            distanceMiles = 12.0,
            avgSpeedMph = 18.0,
            maxSpeedMph = 27.0,
            elevationGainFeet = 1400.0,
            routePoints = listOf(GeoPoint(38.55, -109.42), GeoPoint(38.57, -109.54))
        )
        val slowRide = RecordedRide(
            id = "active-slow",
            title = "Whole Enchilada Chill",
            trailName = "Whole Enchilada",
            startTimeMillis = 1_700_250_000_000L,
            endTimeMillis = 1_700_252_000_000L,
            durationSeconds = 2_000L,
            distanceMiles = 12.0,
            avgSpeedMph = 12.0,
            maxSpeedMph = 21.0,
            elevationGainFeet = 1400.0,
            routePoints = listOf(GeoPoint(38.55, -109.42), GeoPoint(38.57, -109.54))
        )
        rideRepo.saveRide(fastRide)
        rideRepo.saveRide(slowRide)

        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        try {
            val deadline1 = System.currentTimeMillis() + 6_000L
            while (viewModel.uiState.value.recordedRides.size < 2 && System.currentTimeMillis() < deadline1) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            ShadowLooper.idleMainLooper()
            assertEquals(2, viewModel.uiState.value.recordedRides.size)

            // Archive the fastest ride
            viewModel.setRideArchived(fastRide, true)
            val deadline2 = System.currentTimeMillis() + 6_000L
            while (viewModel.uiState.value.archivedRides.size != 1 && System.currentTimeMillis() < deadline2) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            ShadowLooper.idleMainLooper()

            val archivedState = viewModel.uiState.value
            assertEquals(listOf("active-slow"), archivedState.recordedRides.map { it.id })
            assertEquals(listOf("archive-fast"), archivedState.archivedRides.map { it.id })
            assertEquals(2, archivedState.totalSavedRideCount)
            assertEquals(listOf("active-slow"), rideRepo.observeRecordedRides().first().map { it.id })

            val log = archivedState.completedTrailLogs.single()
            assertEquals(1_200L, log.bestTimeSeconds)
            assertEquals(2, log.totalRides)
            assertTrue(log.entries.first { it.ride.id == "archive-fast" }.ride.isArchived)

            // Restore the archived ride
            val archivedEntry = archivedState.archivedRides.single()
            viewModel.setRideArchived(archivedEntry, false)
            val deadline3 = System.currentTimeMillis() + 6_000L
            while (viewModel.uiState.value.archivedRides.isNotEmpty() && System.currentTimeMillis() < deadline3) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(25L)
            }
            ShadowLooper.idleMainLooper()

            assertEquals(2, viewModel.uiState.value.recordedRides.size)
            assertTrue(viewModel.uiState.value.archivedRides.isEmpty())
        } finally {
            store.clear()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `archived rides navigation state returns from ride detail and clears when switching tabs`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[TrailViewModel::class.java]

        val sampleArchivedRide = RecordedRide(
            id = "nav-archived-1",
            title = "Nav Archived Ride",
            trailName = "Portal",
            startTimeMillis = 1_700_100_000_000L,
            endTimeMillis = 1_700_101_000_000L,
            durationSeconds = 1_000L,
            distanceMiles = 5.0,
            avgSpeedMph = 12.0,
            maxSpeedMph = 20.0,
            elevationGainFeet = 400.0,
            routePoints = emptyList(),
            isArchived = true
        )

        try {
            viewModel.selectDestination(AppDestination.RIDE)
            assertFalse(viewModel.uiState.value.isArchivedRidesOpen)

            viewModel.openArchivedRides()
            assertTrue(viewModel.uiState.value.isArchivedRidesOpen)
            assertNull(viewModel.uiState.value.selectedRide)

            viewModel.openRideDetail(sampleArchivedRide)
            assertTrue(viewModel.uiState.value.isArchivedRidesOpen)
            assertEquals("nav-archived-1", viewModel.uiState.value.selectedRide?.id)

            // Closing ride detail keeps user on Archived Rides screen
            viewModel.closeRideDetail()
            assertTrue(viewModel.uiState.value.isArchivedRidesOpen)
            assertNull(viewModel.uiState.value.selectedRide)

            viewModel.closeArchivedRides()
            assertFalse(viewModel.uiState.value.isArchivedRidesOpen)

            // Switching to another tab clears archived rides screen state
            viewModel.openArchivedRides()
            assertTrue(viewModel.uiState.value.isArchivedRidesOpen)
            viewModel.selectDestination(AppDestination.LOGS)
            assertFalse(viewModel.uiState.value.isArchivedRidesOpen)
        } finally {
            store.clear()
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }
}
