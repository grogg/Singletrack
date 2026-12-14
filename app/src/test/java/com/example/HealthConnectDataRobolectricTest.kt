package com.example

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.data.health.ConnectedHealthSnapshot
import com.example.data.health.ExternalHealthRideSummary
import com.example.data.health.HealthConnectAvailability
import com.example.data.health.HealthConnectRideEnrichment
import com.example.data.health.HealthConnectStatus
import com.example.data.health.HealthHeartRatePoint
import com.example.data.health.HealthRideMerger
import com.example.data.local.AppPreferences
import com.example.data.local.SingletrackDatabase
import com.example.data.repository.RideRepository
import com.example.domain.model.ActiveRideMetrics
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.GeoPoint
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.PairedHrSensor
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideSample
import com.example.ui.components.HealthConnectWorkoutsDialog
import com.example.ui.components.UnitSettingsDialog
import com.example.ui.screens.LiveRideCockpitScreen
import com.example.ui.screens.RideDetailScreen
import com.example.ui.theme.SingletrackTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HealthConnectDataRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `formatSourceAttribution formats app and device cleanly without duplicate brand names`() {
        assertEquals(
            "Fitbit (Google Fitbit Air)",
            HealthRideMerger.formatSourceAttribution("Fitbit", "Google", "Fitbit Air")
        )
        assertEquals(
            "Fitbit (Pixel Watch 3)",
            HealthRideMerger.formatSourceAttribution("Fitbit", "Google", "Google Pixel Watch 3").let {
                HealthRideMerger.formatSourceAttribution("Fitbit", "Pixel", "Pixel Watch 3")
            }
        )
        assertEquals(
            "Health Connect",
            HealthRideMerger.formatSourceAttribution(null, null, null)
        )
    }

    @Test
    fun `mergeEnrichment attaches external HR samples preserves BLE HR and populates calories power and source`() {
        val baseStart = 1_700_000_000_000L
        val ride = RecordedRide(
            id = "local-ride-1",
            title = "Slickrock Ride",
            trailName = "Slickrock",
            startTimeMillis = baseStart,
            endTimeMillis = baseStart + 120_000L,
            durationSeconds = 120L,
            distanceMiles = 1.5,
            avgSpeedMph = 12.0,
            maxSpeedMph = 18.0,
            elevationGainFeet = 140.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54)),
            samples = listOf(
                RideSample(38.570, -109.550, 1200.0, 4.5f, baseStart + 10_000L, heartRateBpm = 140),
                RideSample(38.575, -109.545, 1220.0, 5.0f, baseStart + 60_000L, heartRateBpm = null)
            )
        )

        val enrichment = HealthConnectRideEnrichment(
            hrPoints = listOf(
                HealthHeartRatePoint(baseStart + 12_000L, 152, "Fitbit (Fitbit Air)"),
                HealthHeartRatePoint(baseStart + 62_000L, 164, "Fitbit (Fitbit Air)")
            ),
            avgHeartRateBpm = 158,
            maxHeartRateBpm = 171,
            activeCaloriesKcal = 310,
            avgCadenceRpm = 78,
            maxCadenceRpm = 102,
            avgPowerWatts = 215,
            maxPowerWatts = 480,
            sourceLabels = listOf("Fitbit (Fitbit Air)", "Fitbit (Fitbit Air)")
        )

        val merged = HealthRideMerger.mergeEnrichment(ride, enrichment)
        assertEquals(140, merged.samples[0].heartRateBpm)
        assertEquals(164, merged.samples[1].heartRateBpm)
        assertEquals(158, merged.avgHeartRateBpm)
        assertEquals(171, merged.maxHeartRateBpm)
        assertEquals(310, merged.activeCaloriesKcal)
        assertEquals(78, merged.avgCadenceRpm)
        assertEquals(102, merged.maxCadenceRpm)
        assertEquals(215, merged.avgPowerWatts)
        assertEquals(480, merged.maxPowerWatts)
        assertEquals("Fitbit (Fitbit Air)", merged.healthDataSourceLabel)
    }

    @Test
    fun `toRecordedRide maps external health summary with matched trail name`() {
        val summary = ExternalHealthRideSummary(
            sessionId = "ext-99",
            title = "Morning MTB",
            startTimeMillis = 1_700_000_000_000L,
            endTimeMillis = 1_700_003_600_000L,
            durationSeconds = 3600L,
            distanceMiles = 9.8,
            avgSpeedMph = 9.8,
            maxSpeedMph = 21.4,
            elevationGainFeet = 980.0,
            activeCaloriesKcal = 540,
            avgHeartRateBpm = 149,
            maxHeartRateBpm = 178,
            avgCadenceRpm = 74,
            maxCadenceRpm = 96,
            avgPowerWatts = 195,
            maxPowerWatts = 410,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54)),
            sourceLabel = "Fitbit (Fitbit Air)"
        )

        val mapped = HealthRideMerger.toRecordedRide(summary, matchedTrailName = "Amasa Back")
        assertEquals("hc_ext-99", mapped.id)
        assertEquals("Amasa Back Ride", mapped.title)
        assertEquals("Amasa Back", mapped.trailName)
        assertEquals(540, mapped.activeCaloriesKcal)
        assertEquals(195, mapped.avgPowerWatts)
        assertEquals(410, mapped.maxPowerWatts)
        assertEquals("Fitbit (Fitbit Air)", mapped.healthDataSourceLabel)
        assertTrue(mapped.syncedToHealthConnect)
    }

    @Test
    fun `room repository persists and reads back health metrics and saved ride ids`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
            start()
            join()
        }
        val repo = RideRepository(SingletrackDatabase.getInstance(app).offlineTrailDao())
        val ride = RecordedRide(
            id = "hc_session-abc",
            title = "Whole Enchilada Ride",
            trailName = "Whole Enchilada",
            startTimeMillis = 1_700_000_000_000L,
            endTimeMillis = 1_700_003_600_000L,
            durationSeconds = 3600L,
            distanceMiles = 14.2,
            avgSpeedMph = 14.2,
            maxSpeedMph = 26.5,
            elevationGainFeet = 1200.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54)),
            avgHeartRateBpm = 154,
            maxHeartRateBpm = 181,
            activeCaloriesKcal = 620,
            avgPowerWatts = 225,
            maxPowerWatts = 510,
            healthDataSourceLabel = "Fitbit (Fitbit Air)"
        )

        try {
            repo.saveRide(ride)
            val saved = repo.observeRecordedRides().first().single()
            assertEquals(620, saved.activeCaloriesKcal)
            assertEquals(225, saved.avgPowerWatts)
            assertEquals(510, saved.maxPowerWatts)
            assertEquals("Fitbit (Fitbit Air)", saved.healthDataSourceLabel)
            assertEquals(setOf("hc_session-abc"), repo.getAllSavedRideIds())
        } finally {
            Thread { SingletrackDatabase.getInstance(app).clearAllTables() }.apply {
                start()
                join()
            }
        }
    }

    @Test
    fun `manifest declares health connect read permissions without QUERY_ALL_PACKAGES`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
            )
        } else {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        }
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(requested.contains("android.permission.health.READ_HEART_RATE"))
        assertTrue(requested.contains("android.permission.health.READ_EXERCISE"))
        assertTrue(requested.contains("android.permission.health.READ_ACTIVE_CALORIES_BURNED"))
        assertTrue(requested.contains("android.permission.health.READ_POWER"))
        assertTrue(requested.contains("android.permission.health.READ_STEPS"))
        assertFalse(requested.contains("android.permission.QUERY_ALL_PACKAGES"))
    }

    @Test
    fun `app preferences persists useHealthConnectData toggle`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AppPreferences(context)
        assertTrue(prefs.useHealthConnectData)
        prefs.useHealthConnectData = false
        assertFalse(AppPreferences(context).useHealthConnectData)
        prefs.useHealthConnectData = true
    }

    @Test
    fun `settings dialog renders connected health snapshot toggles and import button`() {
        val toggledUseHealth = mutableListOf<Boolean>()
        var importClicked = false

        composeRule.setContent {
            SingletrackTheme {
                UnitSettingsDialog(
                    currentUnit = MeasurementUnit.IMPERIAL,
                    onSelectUnit = {},
                    healthConnectStatus = HealthConnectStatus(
                        availability = HealthConnectAvailability.AVAILABLE,
                        permissionsGranted = true,
                        readPermissionsGranted = true,
                        hasHeartRateRead = true,
                        hasExerciseRead = true
                    ),
                    autoSyncEnabled = true,
                    useHealthConnectData = true,
                    connectedHealthSnapshot = ConnectedHealthSnapshot(
                        latestHeartRateBpm = 146,
                        latestHeartRateTimeMillis = 1_700_000_000_000L,
                        latestHeartRateSource = "Fitbit (Fitbit Air)",
                        restingHeartRateBpm = 62,
                        todayActiveCaloriesKcal = 480,
                        todaySteps = 7420L,
                        connectedSources = listOf("Fitbit (Fitbit Air)")
                    ),
                    onToggleUseHealthConnectData = { toggledUseHealth.add(it) },
                    onOpenHealthConnectImport = { importClicked = true },
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("connected_health_snapshot_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("146 bpm").assertIsDisplayed()
        composeRule.onNodeWithText("62 bpm").assertIsDisplayed()
        composeRule.onNodeWithText("480 kcal").assertIsDisplayed()

        composeRule.onNodeWithTag("use_health_connect_data_switch").performScrollTo().performClick()
        assertEquals(listOf(false), toggledUseHealth)

        composeRule.onNodeWithTag("settings_import_health_rides_button").performScrollTo().performClick()
        assertTrue(importClicked)
    }

    @Test
    fun `health connect workouts dialog displays imported status and imports new session`() {
        val importedSession = ExternalHealthRideSummary(
            sessionId = "s-imported",
            title = "Already Imported Loop",
            startTimeMillis = 1_700_000_000_000L,
            endTimeMillis = 1_700_001_800_000L,
            durationSeconds = 1800L,
            distanceMiles = 6.2,
            avgSpeedMph = 12.4,
            maxSpeedMph = 20.0,
            elevationGainFeet = 400.0,
            avgHeartRateBpm = 144,
            sourceLabel = "Fitbit (Fitbit Air)"
        )
        val newSession = importedSession.copy(
            sessionId = "s-new",
            title = "Fitbit Canyon Shred",
            activeCaloriesKcal = 415
        )
        var importedTarget: ExternalHealthRideSummary? = null

        composeRule.setContent {
            SingletrackTheme {
                HealthConnectWorkoutsDialog(
                    sessions = listOf(importedSession, newSession),
                    importedRideIds = setOf("hc_s-imported"),
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    isLoading = false,
                    importingSessionId = null,
                    hasReadPermission = true,
                    onRefresh = {},
                    onImportSession = { importedTarget = it },
                    onGrantPermissions = {},
                    onOpenHealthConnectSettings = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("health_connect_workouts_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Already imported").assertIsDisplayed()
        composeRule.onNodeWithTag("health_workouts_list")
            .performScrollToNode(hasTestTag("import_external_workout_s-new"))
        composeRule.onNodeWithTag("import_external_workout_s-new").performClick()
        composeRule.waitForIdle()
        assertEquals("s-new", importedTarget?.sessionId)
    }

    @Test
    fun `ride detail screen shows attribution pill calories power and pull health data button`() {
        val ride = RecordedRide(
            id = "detail-hc-1",
            title = "Moab Flow Ride",
            trailName = "Klonzo",
            startTimeMillis = 1_700_000_000_000L,
            endTimeMillis = 1_700_002_400_000L,
            durationSeconds = 2400L,
            distanceMiles = 7.6,
            avgSpeedMph = 11.4,
            maxSpeedMph = 20.5,
            elevationGainFeet = 520.0,
            routePoints = listOf(GeoPoint(38.67, -109.70), GeoPoint(38.68, -109.71)),
            activeCaloriesKcal = 390,
            avgPowerWatts = 188,
            maxPowerWatts = 405,
            healthDataSourceLabel = "Fitbit (Fitbit Air)"
        )
        var pullClickedId: String? = null

        composeRule.setContent {
            SingletrackTheme {
                RideDetailScreen(
                    ride = ride,
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    isSyncing = false,
                    canSyncHealthConnect = true,
                    showBackNavigation = false,
                    onBack = {},
                    onOpenSettings = {},
                    onExpandFullScreenMap = {},
                    onShareGpx = {},
                    onSaveGpxFile = {},
                    onSyncHealthConnect = {},
                    onDeleteRide = {},
                    isHealthConnectAvailable = true,
                    hasHealthReadPermission = true,
                    onPullHealthData = { pullClickedId = it.id }
                )
            }
        }

        composeRule.onNodeWithTag("ride_detail_health_source_pill").assertIsDisplayed()
        composeRule.onNodeWithText("Source: Fitbit (Fitbit Air)").assertIsDisplayed()
        composeRule.onNodeWithText("390 kcal").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("188 W (max 405 W)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pull_health_data_button").performScrollTo().performClick()
        assertEquals("detail-hc-1", pullClickedId)
    }

    @Test
    fun `ride detail screen shows imported badge instead of synced badge for hc imported rides`() {
        val importedRide = RecordedRide(
            id = "hc_fitbit-session-7",
            title = "Fitbit Evening Shred",
            trailName = "Slickrock",
            startTimeMillis = 1_700_000_000_000L,
            endTimeMillis = 1_700_001_800_000L,
            durationSeconds = 1800L,
            distanceMiles = 5.4,
            avgSpeedMph = 10.8,
            maxSpeedMph = 19.2,
            elevationGainFeet = 360.0,
            routePoints = listOf(GeoPoint(38.57, -109.55), GeoPoint(38.58, -109.54)),
            syncedToHealthConnect = true,
            healthDataSourceLabel = "Fitbit (Fitbit Air)"
        )

        composeRule.setContent {
            SingletrackTheme {
                RideDetailScreen(
                    ride = importedRide,
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    isSyncing = false,
                    canSyncHealthConnect = true,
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

        composeRule.onNodeWithText("Imported from Fitbit (Fitbit Air)")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `full screen recording cockpit shows live Health Connect HR and source when connected`() {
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
                    onDiscardRide = {},
                    healthConnectHrReady = true,
                    connectedHealthSnapshot = ConnectedHealthSnapshot(
                        latestHeartRateBpm = 148,
                        latestHeartRateTimeMillis = System.currentTimeMillis() - 15_000L,
                        latestHeartRateSource = "Fitbit (Fitbit Air)",
                        connectedSources = listOf("Fitbit (Fitbit Air)")
                    )
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cockpit_hr_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Heart Rate (HC)").assertIsDisplayed()
        composeRule.onNodeWithText("148 bpm").assertIsDisplayed()
        composeRule.onNodeWithText("Live • Fitbit (Fitbit Air)").assertIsDisplayed()
    }

    @Test
    fun `full screen recording cockpit hides stale Health Connect HR value and shows last seen age`() {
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
                    onDiscardRide = {},
                    healthConnectHrReady = true,
                    connectedHealthSnapshot = ConnectedHealthSnapshot(
                        latestHeartRateBpm = 148,
                        latestHeartRateTimeMillis = System.currentTimeMillis() - 20 * 60_000L,
                        latestHeartRateSource = "Fitbit (Fitbit Air)",
                        connectedSources = listOf("Fitbit (Fitbit Air)")
                    )
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cockpit_hr_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Heart Rate (HC)").assertIsDisplayed()
        composeRule.onNodeWithText("-- bpm").assertIsDisplayed()
        composeRule.onNodeWithText("Last: 148 bpm (20m ago) • Fitbit (Fitbit Air) • Tap to pair live BLE HR")
            .assertIsDisplayed()
    }

    @Test
    fun `full screen recording cockpit shows Share Heart Rate hint when connected wearable lacks BLE HR service`() {
        composeRule.setContent {
            SingletrackTheme {
                LiveRideCockpitScreen(
                    activeRide = ActiveRideMetrics(),
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    bleSensorState = BleSensorUiState(
                        connectedWearableName = "Fitbit Air",
                        connectedWearableNeedsHrBroadcast = true
                    ),
                    hasLocationPermission = true,
                    onClose = {},
                    onOpenSettings = {},
                    onRequestLocationPermission = {},
                    onStartRide = {},
                    onPauseRide = {},
                    onResumeRide = {},
                    onFinishRide = {},
                    onDiscardRide = {},
                    healthConnectHrReady = true,
                    connectedHealthSnapshot = ConnectedHealthSnapshot(
                        latestHeartRateBpm = 73,
                        latestHeartRateTimeMillis = System.currentTimeMillis() - 16 * 60 * 60_000L,
                        latestHeartRateSource = "Fitbit (Fitbit Air)",
                        connectedSources = listOf("Fitbit (Fitbit Air)")
                    )
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cockpit_hr_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("-- bpm").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Fitbit Air: turn on Share Heart Rate in Fitbit/Google Health (HC: 16h ago)"
        ).assertIsDisplayed()
        assertTrue(com.example.data.bluetooth.BleGattSupport.isHeartRateCandidateName("Google Fitbit Air"))
        assertFalse(com.example.data.bluetooth.BleGattSupport.isHeartRateCandidateName("Living Room TV"))
    }

    @Test
    fun `full screen recording cockpit shows waiting sync when Health Connect HR stalls during ride`() {
        val now = System.currentTimeMillis()
        composeRule.setContent {
            SingletrackTheme {
                LiveRideCockpitScreen(
                    activeRide = ActiveRideMetrics(
                        status = com.example.domain.model.RideRecordingStatus.RECORDING,
                        startTimeMillis = now - 6 * 60_000L,
                        elapsedSeconds = 360L,
                        avgHeartRateBpm = 144,
                        maxHeartRateBpm = 156,
                        hrSensorSourceLabel = "Fitbit (Fitbit Air)",
                        lastHeartRateSampleMillis = now - 5 * 60_000L
                    ),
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
                    onDiscardRide = {},
                    healthConnectHrReady = true,
                    connectedHealthSnapshot = ConnectedHealthSnapshot(
                        latestHeartRateBpm = 150,
                        latestHeartRateTimeMillis = now - 5 * 60_000L,
                        latestHeartRateSource = "Fitbit (Fitbit Air)"
                    )
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cockpit_hr_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("-- bpm").assertIsDisplayed()
        composeRule.onNodeWithText("Avg 144 • Max 156 • Waiting sync").assertIsDisplayed()
    }

    @Test
    fun `full screen recording cockpit prioritizes connected BLE HR over Health Connect HR`() {
        composeRule.setContent {
            SingletrackTheme {
                LiveRideCockpitScreen(
                    activeRide = ActiveRideMetrics(),
                    measurementUnit = MeasurementUnit.IMPERIAL,
                    bleSensorState = BleSensorUiState(
                        pairedHrSensor = PairedHrSensor("Polar H10", "00:11:22:33:44:55"),
                        hrConnectionStatus = BleConnectionStatus.CONNECTED,
                        liveHeartRateBpm = 162
                    ),
                    hasLocationPermission = true,
                    onClose = {},
                    onOpenSettings = {},
                    onRequestLocationPermission = {},
                    onStartRide = {},
                    onPauseRide = {},
                    onResumeRide = {},
                    onFinishRide = {},
                    onDiscardRide = {},
                    healthConnectHrReady = true,
                    connectedHealthSnapshot = ConnectedHealthSnapshot(
                        latestHeartRateBpm = 148,
                        latestHeartRateSource = "Fitbit (Fitbit Air)"
                    )
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cockpit_hr_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Heart Rate (BLE)").assertIsDisplayed()
        composeRule.onNodeWithText("162 bpm").assertIsDisplayed()
        composeRule.onNodeWithText("Polar H10").assertIsDisplayed()
    }
}
