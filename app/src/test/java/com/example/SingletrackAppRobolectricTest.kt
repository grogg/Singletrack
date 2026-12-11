package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.export.GpxExporter
import com.example.data.export.GpxTrackParser
import com.example.data.health.HealthConnectAvailability
import com.example.data.health.HealthConnectStatus
import com.example.data.local.AppPreferences
import com.example.data.local.GpxTrackStorage
import com.example.data.remote.SingletrackImageLoader
import com.example.data.repository.GpxNavigationEngine
import com.example.data.repository.TrailLogAggregator
import com.example.domain.model.ActiveRideMetrics
import com.example.ui.screens.KeepScreenAwakeEffect
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.GeoPoint
import com.example.domain.model.GpxNavigationState
import com.example.domain.model.GpxWaypoint
import com.example.domain.model.LocationPlace
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.ui.components.FormatUtils
import com.example.ui.components.GpxNavigatorTopoMap
import com.example.ui.components.MapCompassButton
import com.example.ui.components.RecordedRideTopoMap
import com.example.ui.components.TrailNavigationHelper
import com.example.ui.components.TrailRadarMap
import com.example.ui.components.UnitSettingsDialog
import com.example.ui.screens.ArchivedRidesScreen
import com.example.ui.screens.LiveRideCockpitScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.RideDetailScreen
import com.example.ui.screens.RideScreen
import com.example.ui.theme.SelectedTrailOrange
import com.example.ui.theme.SelectedTrailOrangeGlow
import com.example.ui.theme.SingletrackTheme
import com.example.ui.viewmodel.AppDestination
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SingletrackAppRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `app name matches Singletrack MTB`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Singletrack MTB", appName)
    }

    @Test
    fun `gpx exporter creates FileProvider share intent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ride = RecordedRide(
            id = "r1",
            title = "Morning Trail Loop",
            trailName = "Ridge Trail",
            startTimeMillis = 1700000000000L,
            endTimeMillis = 1700000600000L,
            durationSeconds = 600L,
            distanceMiles = 3.4,
            avgSpeedMph = 11.2,
            maxSpeedMph = 18.5,
            elevationGainFeet = 420.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54))
        )

        val chooser = GpxExporter.buildShareGpxIntent(context, ride)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val inner = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(inner)
        assertEquals("application/gpx+xml", inner?.type)
        assertTrue((inner?.flags ?: 0) and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun `activities restrict orientation to portrait in manifest`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES.toLong())
            )
        } else {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_ACTIVITIES)
        }
        val mainActivity = pkgInfo.activities?.firstOrNull { it.name == MainActivity::class.java.name }
        assertNotNull(mainActivity)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, mainActivity?.screenOrientation)
        @Suppress("DEPRECATION")
        assertEquals(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
            (mainActivity?.softInputMode ?: 0) and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        )
    }

    @Test
    fun `activities enable edge-to-edge display cutout mode`() {
        val controller = Robolectric.buildActivity(PermissionsRationaleActivity::class.java).setup()
        val activity = controller.get()
        val cutoutMode = activity.window.attributes.layoutInDisplayCutoutMode
        assertEquals(
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
            cutoutMode
        )
    }

    @Test
    fun `trail navigation helper builds geo navigation and share links`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trail = Trail(
            osmKey = "way/42",
            osmType = "way",
            osmId = 42L,
            name = "Slickrock Practice Loop",
            difficulty = TrailDifficulty.INTERMEDIATE,
            rawDifficultyTag = "mtb:scale=2",
            surface = "Rock",
            centerLat = 38.57331,
            centerLon = -109.51944,
            distanceFromUserMiles = 1.8,
            bearingDegrees = 45.0,
            bearingCardinal = "NE",
            lengthMiles = 2.1,
            operatorName = null,
            networkName = null,
            description = null,
            oneway = null,
            uphillScale = null,
            isDesignatedMtb = true
        )

        val uris = TrailNavigationHelper.buildDirectionsUris(trail)
        assertEquals("geo", uris[0].scheme)
        assertEquals("google.navigation", uris[1].scheme)
        assertEquals("https", uris[2].scheme)
        val intent = TrailNavigationHelper.buildDirectionsIntent(context, trail)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertTrue(TrailNavigationHelper.buildShareDirectionsUrl(trail).contains("destination=38.57331,-109.51944"))
    }

    @Test
    fun `manifest declares ride recording foreground service and notification permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(
                    (PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES).toLong()
                )
            )
        } else {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
            )
        }
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(requested.contains(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(requested.contains("android.permission.FOREGROUND_SERVICE"))
        assertTrue(requested.contains("android.permission.FOREGROUND_SERVICE_LOCATION"))
        val recordingService = pkgInfo.services.orEmpty().firstOrNull {
            it.name.contains("RideRecordingService")
        }
        assertNotNull("Expected RideRecordingService in manifest", recordingService)
        assertFalse(recordingService!!.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION, recordingService.foregroundServiceType)
    }

    @Test
    fun `shared coil image loader initializes bounded memory and disk caches`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val loader = SingletrackImageLoader.get(context)
        assertNotNull(loader.memoryCache)
        assertNotNull(loader.diskCache)
    }

    @Test
    fun `gpx track storage round trips and clears active track`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = GpxTrackStorage(context)
        storage.clearActiveTrack()

        val track = GpxTrackParser.buildTrack(
            id = "stored-1",
            name = "Amasa Back Loop",
            fileName = "amasa.gpx",
            rawPoints = listOf(
                Triple(38.5320, -109.5910, 1210.0),
                Triple(38.5360, -109.5960, 1270.0),
                Triple(38.5400, -109.5920, 1245.0)
            ),
            waypoints = listOf(GpxWaypoint(38.5360, -109.5960, "Summit Lookout", "Scenic view")),
            isReversed = true
        )

        storage.saveActiveTrack(track)
        val restored = storage.loadActiveTrack()
        assertNotNull(restored)
        assertEquals("stored-1", restored?.id)
        assertEquals("Amasa Back Loop", restored?.name)
        assertEquals("amasa.gpx", restored?.fileName)
        assertEquals(3, restored?.points?.size)
        assertEquals(1, restored?.waypoints?.size)
        assertTrue(restored?.isReversed == true)
        assertEquals(track.totalDistanceMiles, restored?.totalDistanceMiles ?: 0.0, 0.001)

        storage.clearActiveTrack()
        assertNull(storage.loadActiveTrack())
    }

    @Test
    fun `ride screen displays gpx track navigator at bottom and triggers select and navigate actions`() {
        var selectClicked = false
        var navigateClicked = false
        var reverseClicked = false
        val toggledAudioValues = mutableListOf<Boolean>()

        val track = GpxTrackParser.buildTrack(
            id = "ui-track-1",
            name = "Whole Enchilada Sample",
            fileName = "enchilada.gpx",
            rawPoints = listOf(
                Triple(38.5700, -109.5500, 1200.0),
                Triple(38.5750, -109.5450, 1260.0)
            )
        )
        val idleNavState = GpxNavigationEngine.idleState(track)

        composeRule.setContent {
            SingletrackTheme {
                RideScreen(
                    activeRide = ActiveRideMetrics(),
                    recordedRides = emptyList(),
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    bleSensorState = BleSensorUiState(),
                    healthConnectStatus = HealthConnectStatus(
                        availability = HealthConnectAvailability.UNAVAILABLE,
                        permissionsGranted = false
                    ),
                    syncingRideId = null,
                    hasLocationPermission = true,
                    onOpenSettings = {},
                    onOpenRecordingScreen = {},
                    onRequestLocationPermission = {},
                    onConnectHealthConnect = {},
                    onStartRide = {},
                    onPauseRide = {},
                    onResumeRide = {},
                    onFinishRide = {},
                    onDiscardRide = {},
                    onOpenRideDetail = {},
                    onShareRideGpx = {},
                    onSyncRide = {},
                    onDeleteRide = {},
                    gpxNavigation = idleNavState,
                    onSelectGpxFile = { selectClicked = true },
                    onStartGpxNavigation = { navigateClicked = true },
                    onReverseGpxTrack = { reverseClicked = true },
                    voiceCuesEnabled = true,
                    onToggleVoiceCues = { enabled -> toggledAudioValues.add(enabled) }
                )
            }
        }

        composeRule.onNodeWithTag("ride_screen_title")
            .assertIsDisplayed()
            .assertTextEquals("Ride Tracker")
        composeRule.onNodeWithText("Sync Rides with Google Fit").assertDoesNotExist()
        composeRule.onNodeWithText("Health Connect Unavailable").assertDoesNotExist()

        composeRule.onNodeWithTag("ride_voice_cues_button").performClick()

        composeRule.onNodeWithTag("ride_screen_list")
            .performScrollToNode(hasTestTag("gpx_track_navigator_section"))
        composeRule.onNodeWithTag("gpx_track_navigator_section").assertIsDisplayed()
        composeRule.onNodeWithTag("gpx_voice_cues_button").assertIsDisplayed().performClick()

        composeRule.onNodeWithTag("ride_screen_list")
            .performTouchInput { swipeUp() }

        composeRule.onNodeWithTag("gpx_live_guidance_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("gpx_toggle_navigation_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("gpx_reverse_track_button").performClick()
        composeRule.onNodeWithTag("ride_screen_list").performTouchInput { swipeUp() }
        composeRule.onNodeWithTag("gpx_select_file_button").performClick()

        assertTrue(navigateClicked)
        assertTrue(reverseClicked)
        assertTrue(selectClicked)
        assertEquals(listOf(false, false), toggledAudioValues)
    }

    @Test
    fun `settings dialog displays google fit sync above about section and handles auto sync toggle`() {
        val toggledAutoSync = mutableListOf<Boolean>()

        composeRule.setContent {
            SingletrackTheme {
                UnitSettingsDialog(
                    currentUnit = MeasurementUnit.IMPERIAL,
                    onSelectUnit = {},
                    healthConnectStatus = HealthConnectStatus(
                        availability = HealthConnectAvailability.AVAILABLE,
                        permissionsGranted = true
                    ),
                    autoSyncEnabled = false,
                    onToggleAutoSync = { enabled -> toggledAutoSync.add(enabled) },
                    onDismiss = {}
                )
            }
        }

        val googleFitNode = composeRule.onNodeWithTag("settings_google_fit_section")
        val aboutNode = composeRule.onNodeWithTag("settings_about_section")
        googleFitNode.performScrollTo()
        googleFitNode.assertIsDisplayed()

        val googleFitY = googleFitNode.fetchSemanticsNode().positionInRoot.y
        val aboutY = aboutNode.fetchSemanticsNode().positionInRoot.y
        assertTrue(
            "Expected Google Fit sync ($googleFitY) to appear above About ($aboutY)",
            googleFitY < aboutY
        )

        aboutNode.performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("auto_sync_switch").performScrollTo().performClick()
        assertEquals(listOf(true), toggledAutoSync)
    }

    @Test
    fun `app preferences persist settings including auto sync and voice cues`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AppPreferences(context)
        assertFalse(prefs.gpxFullVoiceNavigationEnabled)
        prefs.measurementUnit = MeasurementUnit.METRIC
        prefs.voiceCuesEnabled = false
        prefs.gpxFullVoiceNavigationEnabled = true
        prefs.autoSyncToHealthConnect = false
        prefs.defaultOfflineRegionId = "region_moab"

        val reloaded = AppPreferences(context)
        assertEquals(MeasurementUnit.METRIC, reloaded.measurementUnit)
        assertFalse(reloaded.voiceCuesEnabled)
        assertTrue(reloaded.gpxFullVoiceNavigationEnabled)
        assertFalse(reloaded.autoSyncToHealthConnect)
        assertEquals("region_moab", reloaded.defaultOfflineRegionId)
    }

    @Test
    fun `settings dialog places full voice GPX navigation below spoken audio cues and toggles it`() {
        val toggledFullVoiceNav = mutableListOf<Boolean>()

        composeRule.setContent {
            SingletrackTheme {
                UnitSettingsDialog(
                    currentUnit = MeasurementUnit.IMPERIAL,
                    onSelectUnit = {},
                    voiceCuesEnabled = true,
                    gpxFullVoiceNavigationEnabled = false,
                    onToggleGpxFullVoiceNavigation = { enabled -> toggledFullVoiceNav.add(enabled) },
                    onDismiss = {}
                )
            }
        }

        val voiceCuesCard = composeRule.onNodeWithTag("settings_voice_cues_card")
        val fullVoiceCard = composeRule.onNodeWithTag("settings_gpx_full_voice_nav_card")
        val fullVoiceSwitch = composeRule.onNodeWithTag("settings_gpx_full_voice_nav_switch")

        fullVoiceCard.performScrollTo().assertIsDisplayed()
        voiceCuesCard.performScrollTo().assertIsDisplayed()

        val voiceCuesY = voiceCuesCard.fetchSemanticsNode().positionInRoot.y
        val fullVoiceY = fullVoiceCard.fetchSemanticsNode().positionInRoot.y
        assertTrue(
            "Expected Full voice navigation ($fullVoiceY) below Spoken Audio Cues ($voiceCuesY)",
            fullVoiceY > voiceCuesY
        )

        fullVoiceSwitch.performScrollTo().performClick()
        assertEquals(listOf(true), toggledFullVoiceNav)
    }

    @Test
    fun `live ride cockpit centers Ride Computer and READY pill horizontally`() {
        composeRule.setContent {
            SingletrackTheme {
                LiveRideCockpitScreen(
                    activeRide = ActiveRideMetrics(),
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    bleSensorState = BleSensorUiState(),
                    hasLocationPermission = true,
                    onClose = {},
                    onOpenSettings = {},
                    onRequestLocationPermission = {},
                    onStartRide = {},
                    onPauseRide = {},
                    onResumeRide = {},
                    onFinishRide = {},
                    onDiscardRide = {}
                )
            }
        }

        val titleBounds = composeRule.onNodeWithTag("cockpit_header_title")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val statusBounds = composeRule.onNodeWithTag("cockpit_status_pill")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val elapsedBounds = composeRule.onNodeWithTag("cockpit_elapsed_time")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot

        val elapsedCenterX = (elapsedBounds.left + elapsedBounds.right) / 2f
        val titleCenterX = (titleBounds.left + titleBounds.right) / 2f
        val statusCenterX = (statusBounds.left + statusBounds.right) / 2f

        assertTrue(
            "Expected title center ($titleCenterX) to match elapsed center ($elapsedCenterX)",
            abs(titleCenterX - elapsedCenterX) < 2f
        )
        assertTrue(
            "Expected status pill center ($statusCenterX) to match elapsed center ($elapsedCenterX)",
            abs(statusCenterX - elapsedCenterX) < 2f
        )
    }

    @Test
    fun `keep screen awake effect toggles FLAG_KEEP_SCREEN_ON and view keepScreenOn`() {
        val keepAwakeState = mutableStateOf(false)
        lateinit var hostView: android.view.View

        composeRule.setContent {
            hostView = LocalView.current
            KeepScreenAwakeEffect(keepAwake = keepAwakeState.value)
        }

        composeRule.runOnIdle {
            assertFalse(hostView.keepScreenOn)
            assertEquals(
                0,
                composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }

        keepAwakeState.value = true
        composeRule.runOnIdle {
            assertTrue(hostView.keepScreenOn)
            assertTrue(
                (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
            )
        }

        keepAwakeState.value = false
        composeRule.runOnIdle {
            assertFalse(hostView.keepScreenOn)
            assertEquals(
                0,
                composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
    }

    @Test
    fun `gpx navigator topo map renders in 2D without 3D toggle`() {
        val track = GpxTrackParser.buildTrack(
            id = "track-2d-1",
            name = "Porcupine Rim",
            fileName = "porcupine.gpx",
            rawPoints = listOf(
                Triple(38.5700, -109.5500, 1200.0),
                Triple(38.5735, -109.5470, 1245.0),
                Triple(38.5770, -109.5440, 1290.0)
            ),
            waypoints = listOf(GpxWaypoint(38.5735, -109.5470, "Overlook", null))
        )
        val navState = GpxNavigationEngine.idleState(track).copy(
            isNavigating = true,
            userLocation = GeoPoint(38.5715, -109.5485),
            userHeadingDegrees = 40f,
            bearingToTargetDegrees = 42.0,
            nearestPointOnTrack = GeoPoint(38.5715, -109.5485)
        )

        composeRule.setContent {
            SingletrackTheme {
                GpxNavigatorTopoMap(
                    track = track,
                    navigationState = navState,
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    onToggleFollowLocation = {},
                    onDisableFollowLocation = {}
                )
            }
        }

        composeRule.onNodeWithTag("gpx_navigator_map").assertIsDisplayed()
        composeRule.onNodeWithTag("gpx_compass_button")
            .assertIsDisplayed()
            .assertContentDescriptionContains("North up", substring = true)
        composeRule.onNodeWithTag("gpx_toggle_follow_button").assertIsDisplayed()
        composeRule.onNodeWithTag("gpx_zoom_in_button").assertIsDisplayed()
        composeRule.onNodeWithTag("gpx_zoom_out_button").assertIsDisplayed()
        composeRule.onNodeWithTag("gpx_recenter_map_button").assertIsDisplayed()
        composeRule.onNodeWithText("© OpenTopoMap • OSM").assertIsDisplayed()
        composeRule.onNodeWithTag("gpx_toggle_3d_pov_button").assertDoesNotExist()
        composeRule.onNodeWithText("3D").assertDoesNotExist()
        composeRule.onNodeWithText("2D").assertDoesNotExist()
        composeRule.onNodeWithText("3D POV • © OpenTopoMap • OSM").assertDoesNotExist()
    }

    @Test
    fun `map compass button defaults north up and resets rotated map back to north`() {
        val rotationState = mutableStateOf(0f)

        composeRule.setContent {
            SingletrackTheme {
                MapCompassButton(
                    rotationDegrees = rotationState.value,
                    onResetNorth = { rotationState.value = 0f },
                    testTag = "test_compass_btn"
                )
            }
        }

        composeRule.onNodeWithTag("test_compass_btn")
            .assertIsDisplayed()
            .assertContentDescriptionContains("North up", substring = true)

        rotationState.value = 42f
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("test_compass_btn")
            .assertContentDescriptionContains("42 degrees", substring = true)
            .performClick()

        composeRule.waitForIdle()
        assertEquals(0f, rotationState.value, 0.001f)
        composeRule.onNodeWithTag("test_compass_btn")
            .assertContentDescriptionContains("North up", substring = true)
    }

    @Test
    fun `trail radar map and recorded ride map display north-up compass controls`() {
        val origin = LocationPlace("Moab, UT", 38.5733, -109.5498)
        val ride = RecordedRide(
            id = "ride-rot-1",
            title = "Moab Ride",
            trailName = "Slickrock",
            startTimeMillis = 1700000000000L,
            endTimeMillis = 1700000600000L,
            durationSeconds = 600L,
            distanceMiles = 2.0,
            avgSpeedMph = 12.0,
            maxSpeedMph = 18.0,
            elevationGainFeet = 300.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54))
        )

        composeRule.setContent {
            SingletrackTheme {
                Column {
                    TrailRadarMap(
                        trails = emptyList(),
                        origin = origin,
                        onOpenTrailDetail = {},
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                    )
                    RecordedRideTopoMap(
                        ride = ride,
                        measurementUnit = MeasurementUnit.IMPERIAL,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                    )
                }
            }
        }

        composeRule.onNodeWithTag("map_compass_button")
            .assertIsDisplayed()
            .assertContentDescriptionContains("North up", substring = true)
        composeRule.onNodeWithTag("ride_map_compass_button")
            .assertIsDisplayed()
            .assertContentDescriptionContains("North up", substring = true)
    }

    @Test
    fun `trail radar map highlights selected trail in bright orange and switches selection on tap`() {
        assertTrue(SelectedTrailOrange.red >= 0.99f)
        assertTrue(SelectedTrailOrange.green in 0.35f..0.55f)
        assertTrue(SelectedTrailOrange.blue <= 0.05f)
        assertTrue(SelectedTrailOrangeGlow.red >= 0.99f)
        assertTrue(SelectedTrailOrangeGlow.green >= 0.55f)

        val origin = LocationPlace("Moab, UT", 38.5733, -109.5498)
        val trailA = Trail(
            osmKey = "way/101",
            osmType = "way",
            osmId = 101L,
            name = "Amasa Back",
            difficulty = TrailDifficulty.ADVANCED,
            rawDifficultyTag = "mtb:scale=3",
            surface = "Slickrock",
            centerLat = 38.5733,
            centerLon = -109.5498,
            distanceFromUserMiles = 0.5,
            bearingDegrees = 45.0,
            bearingCardinal = "NE",
            lengthMiles = 4.2,
            operatorName = null,
            networkName = null,
            description = null,
            oneway = null,
            uphillScale = null,
            isDesignatedMtb = true,
            geometry = listOf(
                GeoPoint(38.5700, -109.5530),
                GeoPoint(38.5733, -109.5498),
                GeoPoint(38.5766, -109.5466)
            )
        )
        val trailB = Trail(
            osmKey = "way/202",
            osmType = "way",
            osmId = 202L,
            name = "Captain Ahab",
            difficulty = TrailDifficulty.EXPERT,
            rawDifficultyTag = "mtb:scale=4",
            surface = "Rock",
            centerLat = 38.5600,
            centerLon = -109.5600,
            distanceFromUserMiles = 1.4,
            bearingDegrees = 220.0,
            bearingCardinal = "SW",
            lengthMiles = 4.5,
            operatorName = null,
            networkName = null,
            description = null,
            oneway = "yes",
            uphillScale = null,
            isDesignatedMtb = true,
            geometry = listOf(
                GeoPoint(38.5580, -109.5620),
                GeoPoint(38.5620, -109.5580)
            )
        )

        var openedTrailKey: String? = null

        composeRule.setContent {
            SingletrackTheme {
                TrailRadarMap(
                    trails = listOf(trailB, trailA),
                    origin = origin,
                    initialSelectedTrail = null,
                    onOpenTrailDetail = { openedTrailKey = it.osmKey },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(360.dp)
                )
            }
        }

        composeRule.onNodeWithTag("selected_trail_preview_card").assertIsDisplayed()
        composeRule.onNodeWithText("Captain Ahab").assertIsDisplayed()

        // Tap center of map where trailA is located (origin == trailA.center)
        composeRule.onNodeWithTag("trail_radar_map").performTouchInput {
            click(Offset(centerX, centerY))
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Amasa Back").assertIsDisplayed()
        composeRule.onNodeWithTag("radar_open_trail_button").performClick()
        assertEquals("way/101", openedTrailKey)
    }

    @Test
    fun `manifest resolves MainActivity as GPX file viewer for content file and send intents`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        fun resolvesMainActivity(intent: Intent): Boolean {
            @Suppress("DEPRECATION")
            val matches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            return matches.any { it.activityInfo?.name == MainActivity::class.java.name }
        }

        val contentGpxTyped = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.google.android.apps.docs.storage/document/12345"),
                "application/gpx+xml"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue("Expected opaque content URI with application/gpx+xml to resolve", resolvesMainActivity(contentGpxTyped))

        val contentPathOctet = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fmy.ride.2026.gpx"),
                "application/octet-stream"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue("Expected content .gpx URI with octet-stream to resolve", resolvesMainActivity(contentPathOctet))

        val contentNoMime = Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse("content://com.android.providers.downloads.documents/document/trail.gpx")
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue("Expected content .gpx URI with null MIME type to resolve", resolvesMainActivity(contentNoMime))

        val fileUriTyped = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("file:///storage/emulated/0/Download/trail.gpx"),
                "application/gpx+xml"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue("Expected file:// .gpx URI with GPX MIME type to resolve", resolvesMainActivity(fileUriTyped))

        val fileUriNoMime = Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse("file:///storage/emulated/0/Download/my.trail.gpx")
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue("Expected file:// .gpx URI with null MIME type to resolve", resolvesMainActivity(fileUriNoMime))

        val sendGpxIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, Uri.parse("content://example.provider/trail.gpx"))
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue("Expected ACTION_SEND GPX intent to resolve", resolvesMainActivity(sendGpxIntent))

        val unrelatedPdf = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.android.externalstorage.documents/document/guide.pdf"),
                "application/pdf"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertFalse("Expected unrelated PDF intent NOT to resolve", resolvesMainActivity(unrelatedPdf))
    }

    @Test
    fun `extractIncomingGpxUri validates scheme action and ignores history relaunches`() {
        val viewUri = Uri.parse("content://com.example.files/track.gpx")
        val viewIntent = Intent(Intent.ACTION_VIEW, viewUri)
        assertEquals(viewUri, GpxTrackParser.extractIncomingGpxUri(viewIntent))

        val historyIntent = Intent(Intent.ACTION_VIEW, viewUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        assertNull(GpxTrackParser.extractIncomingGpxUri(historyIntent))

        val sendUri = Uri.parse("file:///storage/emulated/0/Download/loop.gpx")
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, sendUri)
        }
        assertEquals(sendUri, GpxTrackParser.extractIncomingGpxUri(sendIntent))

        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/trail.gpx"))
        assertNull(GpxTrackParser.extractIncomingGpxUri(webIntent))
    }

    @Test
    fun `ride detail screen renders trail name and start and end ride times`() {
        val ride = RecordedRide(
            id = "ride-time-trail-1",
            title = "Evening Shred",
            trailName = "Slickrock Practice",
            startTimeMillis = 1700000000000L,
            endTimeMillis = 1700003600000L,
            durationSeconds = 3600L,
            distanceMiles = 8.5,
            avgSpeedMph = 8.5,
            maxSpeedMph = 19.2,
            elevationGainFeet = 640.0,
            routePoints = listOf(GeoPoint(38.5733, -109.5498), GeoPoint(38.5790, -109.5420))
        )

        composeRule.setContent {
            SingletrackTheme {
                RideDetailScreen(
                    ride = ride,
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    isSyncing = false,
                    canSyncHealthConnect = false,
                    showBackNavigation = false,
                    onBack = {},
                    onOpenSettings = {},
                    onExpandFullScreenMap = {},
                    onShareGpx = {},
                    onSaveGpxFile = {},
                    onSyncHealthConnect = {},
                    onDeleteRide = {}
                )
            }
        }

        composeRule.onNodeWithText("Evening Shred").assertIsDisplayed()
        composeRule.onAllNodesWithText("Slickrock Practice", substring = true)
            .onFirst()
            .assertIsDisplayed()
        composeRule.onNodeWithText(
            FormatUtils.formatDateTimeRange(ride.startTimeMillis, ride.endTimeMillis)
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Start Time").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(FormatUtils.formatTimeOnly(ride.startTimeMillis))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("End Time").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(FormatUtils.formatTimeOnly(ride.endTimeMillis))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `bottom navigation destinations include Logs to the right of Ride`() {
        assertEquals(
            listOf(
                AppDestination.EXPLORE to "Explore",
                AppDestination.OFFLINE to "Offline",
                AppDestination.RIDE to "Ride",
                AppDestination.LOGS to "Logs"
            ),
            AppDestination.entries.map { it to it.label }
        )
    }

    @Test
    fun `logs screen shows completed trails with best time and expands previous rides on tap`() {
        val rideSlow = RecordedRide(
            id = "log-ride-slow",
            title = "Slickrock Ride",
            trailName = "Slickrock Loop",
            startTimeMillis = 1_700_000_000_000L,
            endTimeMillis = 1_700_002_100_000L,
            durationSeconds = 2_100L, // 00:35:00
            distanceMiles = 10.2,
            avgSpeedMph = 11.1,
            maxSpeedMph = 19.5,
            elevationGainFeet = 820.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54))
        )
        val rideBest = RecordedRide(
            id = "log-ride-best",
            title = "Slickrock Fast Lap",
            trailName = "Slickrock Loop",
            startTimeMillis = 1_700_100_000_000L,
            endTimeMillis = 1_700_101_530_000L,
            durationSeconds = 1_530L, // 00:25:30
            distanceMiles = 10.2,
            avgSpeedMph = 14.2,
            maxSpeedMph = 23.0,
            elevationGainFeet = 820.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54))
        )
        val logs = TrailLogAggregator.buildLogs(listOf(rideSlow, rideBest))
        var openedRideId: String? = null

        composeRule.setContent {
            SingletrackTheme {
                LogsScreen(
                    trailLogs = logs,
                    savedRideCount = 2,
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    onOpenSettings = {},
                    onOpenRideDetail = { openedRideId = it.id }
                )
            }
        }

        composeRule.onNodeWithTag("logs_screen_title")
            .assertIsDisplayed()
            .assertTextEquals("Trail Logs")
        composeRule.onNodeWithTag("logs_screen_list")
            .performScrollToNode(hasTestTag("trail_log_header_slickrock loop"))
        composeRule.onNodeWithTag("trail_log_card_slickrock loop").assertIsDisplayed()
        composeRule.onNodeWithTag("trail_log_best_time_slickrock loop", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("00:25:30").assertIsDisplayed()

        // Expanded ride rows are hidden until the trail card is tapped
        composeRule.onNodeWithTag("trail_log_attempt_log-ride-slow").assertDoesNotExist()
        composeRule.onNodeWithTag("trail_log_header_slickrock loop").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("logs_screen_list")
            .performScrollToNode(hasTestTag("trail_log_attempt_log-ride-best"))
        composeRule.onNodeWithTag("trail_log_attempt_log-ride-best").assertIsDisplayed()
        composeRule.onNodeWithTag("logs_screen_list")
            .performScrollToNode(hasTestTag("trail_log_attempt_log-ride-slow"))
        composeRule.onNodeWithTag("trail_log_attempt_log-ride-slow").assertIsDisplayed()
        composeRule.onNodeWithText("00:35:00").assertIsDisplayed()
        composeRule.onNodeWithText(
            FormatUtils.formatDateTimeRange(rideSlow.startTimeMillis, rideSlow.endTimeMillis)
        ).assertIsDisplayed()

        // Tapping an attempt opens its ride detail
        composeRule.onNodeWithTag("trail_log_attempt_log-ride-slow").performClick()
        assertEquals("log-ride-slow", openedRideId)

        // Tapping the trail header again collapses it
        composeRule.onNodeWithTag("logs_screen_list")
            .performScrollToNode(hasTestTag("trail_log_header_slickrock loop"))
        composeRule.onNodeWithTag("trail_log_header_slickrock loop").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trail_log_attempt_log-ride-slow").assertDoesNotExist()
    }

    @Test
    fun `ride screen triggers archive action from card and opens archived rides button`() {
        val activeRide = RecordedRide(
            id = "active-ride-1",
            title = "Porcupine Rim",
            trailName = "Porcupine Rim",
            startTimeMillis = 1_700_200_000_000L,
            endTimeMillis = 1_700_201_800_000L,
            durationSeconds = 1_800L,
            distanceMiles = 11.4,
            avgSpeedMph = 14.5,
            maxSpeedMph = 24.0,
            elevationGainFeet = 420.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54))
        )
        var archivedTarget: RecordedRide? = null
        var openArchivedClicked = false

        composeRule.setContent {
            SingletrackTheme {
                RideScreen(
                    activeRide = ActiveRideMetrics(),
                    recordedRides = listOf(activeRide),
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    bleSensorState = BleSensorUiState(),
                    healthConnectStatus = HealthConnectStatus(
                        availability = HealthConnectAvailability.UNAVAILABLE,
                        permissionsGranted = false
                    ),
                    syncingRideId = null,
                    hasLocationPermission = true,
                    onOpenSettings = {},
                    onOpenRecordingScreen = {},
                    onRequestLocationPermission = {},
                    onConnectHealthConnect = {},
                    onStartRide = {},
                    onPauseRide = {},
                    onResumeRide = {},
                    onFinishRide = {},
                    onDiscardRide = {},
                    onOpenRideDetail = {},
                    onShareRideGpx = {},
                    onSyncRide = {},
                    onDeleteRide = {},
                    archivedRideCount = 1,
                    onArchiveRide = { archivedTarget = it },
                    onOpenArchivedRides = { openArchivedClicked = true }
                )
            }
        }

        composeRule.onNodeWithTag("ride_screen_list")
            .performScrollToNode(hasTestTag("open_archived_rides_button"))
        composeRule.onNodeWithTag("open_archived_rides_button").assertIsDisplayed()
        composeRule.onNodeWithText("Archived Rides (1)").assertIsDisplayed()
        composeRule.onNodeWithTag("open_archived_rides_button").performClick()
        assertTrue(openArchivedClicked)

        composeRule.onNodeWithTag("ride_screen_list")
            .performScrollToNode(hasTestTag("archive_ride_card_active-ride-1"))
        composeRule.onNodeWithTag("archive_ride_card_active-ride-1").performClick()
        assertEquals("active-ride-1", archivedTarget?.id)
    }

    @Test
    fun `logs screen displays archived badge on archived trail attempts`() {
        val activeRide = RecordedRide(
            id = "active-ride-1",
            title = "Porcupine Rim",
            trailName = "Porcupine Rim",
            startTimeMillis = 1_700_200_000_000L,
            endTimeMillis = 1_700_201_800_000L,
            durationSeconds = 1_800L,
            distanceMiles = 11.4,
            avgSpeedMph = 14.5,
            maxSpeedMph = 24.0,
            elevationGainFeet = 420.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54))
        )
        val archivedRide = activeRide.copy(
            id = "archived-ride-1",
            title = "Porcupine Rim PR",
            durationSeconds = 1_500L,
            isArchived = true
        )
        val logs = TrailLogAggregator.buildLogs(listOf(activeRide, archivedRide))

        composeRule.setContent {
            SingletrackTheme {
                LogsScreen(
                    trailLogs = logs,
                    savedRideCount = 2,
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    onOpenSettings = {},
                    onOpenRideDetail = {}
                )
            }
        }

        composeRule.onNodeWithTag("logs_screen_list")
            .performScrollToNode(hasTestTag("trail_log_header_porcupine rim"))
        composeRule.onNodeWithTag("trail_log_header_porcupine rim").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("logs_screen_list")
            .performScrollToNode(hasTestTag("trail_log_attempt_archived-ride-1"))
        composeRule.onNodeWithTag("trail_log_attempt_archived_archived-ride-1", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("trail_log_attempt_archived_active-ride-1", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun `ride detail screen shows archived pill and triggers restore callback`() {
        val archivedRide = RecordedRide(
            id = "archived-ride-1",
            title = "Porcupine Rim PR",
            trailName = "Porcupine Rim",
            startTimeMillis = 1_700_200_000_000L,
            endTimeMillis = 1_700_201_500_000L,
            durationSeconds = 1_500L,
            distanceMiles = 11.4,
            avgSpeedMph = 16.5,
            maxSpeedMph = 26.0,
            elevationGainFeet = 420.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54)),
            isArchived = true
        )
        var restoredTarget: Pair<RecordedRide, Boolean>? = null

        composeRule.setContent {
            SingletrackTheme {
                RideDetailScreen(
                    ride = archivedRide,
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    isSyncing = false,
                    canSyncHealthConnect = false,
                    showBackNavigation = false,
                    onBack = {},
                    onOpenSettings = {},
                    onExpandFullScreenMap = {},
                    onShareGpx = {},
                    onSaveGpxFile = {},
                    onSyncHealthConnect = {},
                    onDeleteRide = {},
                    onSetRideArchived = { ride, archived -> restoredTarget = ride to archived }
                )
            }
        }

        composeRule.onNodeWithTag("ride_detail_archived_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("archive_ride_detail_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals("archived-ride-1" to false, restoredTarget?.let { it.first.id to it.second })
    }

    @Test
    fun `archived rides screen displays archived rides filters by search and triggers restore and back`() {
        val archivedOne = RecordedRide(
            id = "arch-1",
            title = "Slickrock Session",
            trailName = "Slickrock Loop",
            startTimeMillis = 1_700_100_000_000L,
            endTimeMillis = 1_700_101_500_000L,
            durationSeconds = 1_500L,
            distanceMiles = 8.4,
            avgSpeedMph = 13.0,
            maxSpeedMph = 21.0,
            elevationGainFeet = 600.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54)),
            isArchived = true
        )
        val archivedTwo = archivedOne.copy(
            id = "arch-2",
            title = "Captain Ahab Lap",
            trailName = "Captain Ahab"
        )
        var restoredId: String? = null
        var backClicked = false

        composeRule.setContent {
            SingletrackTheme {
                ArchivedRidesScreen(
                    archivedRides = listOf(archivedOne, archivedTwo),
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    canSyncHealthConnect = false,
                    syncingRideId = null,
                    onBack = { backClicked = true },
                    onOpenSettings = {},
                    onOpenRideDetail = {},
                    onShareRideGpx = {},
                    onSyncRide = {},
                    onConnectHealthConnect = {},
                    onUnarchiveRide = { restoredId = it.id },
                    onDeleteRide = {}
                )
            }
        }

        composeRule.onNodeWithTag("archived_rides_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("archived_rides_list")
            .performScrollToNode(hasTestTag("ride_card_arch-1"))
        composeRule.onNodeWithTag("ride_card_arch-1").assertIsDisplayed()

        composeRule.onNodeWithTag("archived_rides_list")
            .performScrollToNode(hasTestTag("archived_rides_search_input"))
        composeRule.onNodeWithTag("archived_rides_search_input").performTextInput("Ahab")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("ride_card_arch-1").assertDoesNotExist()
        composeRule.onNodeWithTag("archived_rides_list")
            .performScrollToNode(hasTestTag("unarchive_ride_card_arch-2"))
        composeRule.onNodeWithTag("unarchive_ride_card_arch-2").performClick()
        assertEquals("arch-2", restoredId)

        composeRule.onNodeWithTag("archived_rides_back_button").performClick()
        assertTrue(backClicked)
    }

    @Test
    fun `archived rides screen shows empty state when no rides are archived`() {
        composeRule.setContent {
            SingletrackTheme {
                ArchivedRidesScreen(
                    archivedRides = emptyList(),
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    canSyncHealthConnect = false,
                    syncingRideId = null,
                    onBack = {},
                    onOpenSettings = {},
                    onOpenRideDetail = {},
                    onShareRideGpx = {},
                    onSyncRide = {},
                    onConnectHealthConnect = {},
                    onUnarchiveRide = {},
                    onDeleteRide = {}
                )
            }
        }

        composeRule.onNodeWithTag("archived_rides_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("No Archived Rides").assertIsDisplayed()
    }
}
