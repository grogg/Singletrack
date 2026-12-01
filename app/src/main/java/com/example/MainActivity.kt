package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.bluetooth.BleCyclingSensorManager
import com.example.data.export.GpxExporter
import com.example.data.health.HealthConnectSyncManager
import com.example.data.location.RideRecordingService
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.ui.components.FormatUtils
import com.example.ui.components.GpxNavigatorTopoMap
import com.example.ui.components.LocationPickerSheet
import com.example.ui.components.RecordedRideTopoMap
import com.example.ui.components.TrailRadarMap
import com.example.ui.components.UnitSettingsDialog
import com.example.ui.screens.LiveRideCockpitScreen
import com.example.ui.screens.PickerPurpose
import com.example.ui.screens.SingletrackAppActions
import com.example.ui.screens.SingletrackScaffoldShell
import com.example.ui.theme.SingletrackTheme
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.BlePermissionAction
import com.example.ui.viewmodel.TrailViewModel

class MainActivity : ComponentActivity() {
    private var openRecordingFromNotification by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleNotificationIntent(intent)
        enableEdgeToEdge()
        setContent {
            SingletrackTheme {
                SingletrackApp(
                    openRecordingFromNotification = openRecordingFromNotification,
                    onConsumedOpenRecordingIntent = { openRecordingFromNotification = false }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(RideRecordingService.EXTRA_OPEN_RECORDING_COCKPIT, false) == true) {
            openRecordingFromNotification = true
            intent.removeExtra(RideRecordingService.EXTRA_OPEN_RECORDING_COCKPIT)
        }
    }
}

@Composable
fun SingletrackApp(
    viewModel: TrailViewModel = viewModel(),
    openRecordingFromNotification: Boolean = false,
    onConsumedOpenRecordingIntent: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var pickerPurpose by remember { mutableStateOf(PickerPurpose.NONE) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var pendingBlePermissionAction by remember { mutableStateOf(BlePermissionAction.CONNECT_ALL) }
    var pendingGpxExportRide by remember { mutableStateOf<RecordedRide?>(null) }
    var pendingStartGpxNavAfterPermission by remember { mutableStateOf(false) }
    var hasAskedNotificationPermission by rememberSaveable { mutableStateOf(false) }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.onLocationPermissionResult(granted)
        if (granted && pendingStartGpxNavAfterPermission) {
            pendingStartGpxNavAfterPermission = false
            viewModel.startGpxNavigation()
        } else {
            pendingStartGpxNavAfterPermission = false
        }
    }

    val openGpxDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.selectGpxFile(uri)
        }
    }

    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = BleCyclingSensorManager.requiredPermissions().all { perm ->
            permissions[perm] == true
        }
        val action = pendingBlePermissionAction
        pendingBlePermissionAction = BlePermissionAction.CONNECT_ALL
        viewModel.onBluetoothPermissionsResult(granted, action = action)
    }

    val saveGpxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/gpx+xml")
    ) { uri ->
        val targetRide = pendingGpxExportRide
        pendingGpxExportRide = null
        if (uri != null && targetRide != null) {
            runCatching {
                GpxExporter.writeGpxToUri(context, uri, targetRide)
            }.onSuccess {
                viewModel.notifyMessage("Saved ${GpxExporter.buildSuggestedFileName(targetRide)}")
            }.onFailure { err ->
                viewModel.notifyMessage("Failed to save GPX: ${err.localizedMessage ?: "Write error"}")
            }
        }
    }

    val healthConnectPermissionLauncher = rememberLauncherForActivityResult(
        contract = PermissionController.createRequestPermissionResultContract()
    ) { grantedPermissions ->
        viewModel.onHealthConnectPermissionsResult(grantedPermissions)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.refreshRecordingNotification()
        } else {
            viewModel.notifyMessage(
                "Ride notification disabled. Enable notifications in Settings to see live ride progress in the status bar."
            )
        }
    }

    LaunchedEffect(openRecordingFromNotification) {
        if (openRecordingFromNotification) {
            viewModel.selectDestination(AppDestination.RIDE)
            viewModel.openRecordingScreen()
            onConsumedOpenRecordingIntent()
        }
    }

    LaunchedEffect(state.activeRide.status) {
        if (state.activeRide.status == RideRecordingStatus.RECORDING &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !RideRecordingService.canPostNotifications(context) &&
            !hasAskedNotificationPermission
        ) {
            hasAskedNotificationPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val message = state.snackbarMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearSnackbar()
        }
    }

    LaunchedEffect(showSettingsDialog) {
        if (showSettingsDialog) {
            viewModel.refreshBleCapabilities()
            viewModel.refreshHealthConnectStatus()
        }
    }

    // Memoize callbacks so 1 Hz active-ride timer ticks don't recompose unrelated tabs/dialogs.
    val requestLocationPermission = remember(locationPermissionLauncher) {
        {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    val shareRideGpx = remember(context, viewModel) {
        { ride: RecordedRide ->
            runCatching {
                context.startActivity(GpxExporter.buildShareGpxIntent(context, ride))
            }.onFailure { err ->
                viewModel.notifyMessage("Could not share GPX: ${err.localizedMessage ?: "No compatible app"}")
            }
            Unit
        }
    }

    val saveRideGpxFile = remember(saveGpxLauncher) {
        { ride: RecordedRide ->
            pendingGpxExportRide = ride
            saveGpxLauncher.launch(GpxExporter.buildSuggestedFileName(ride))
        }
    }

    val launchSelectGpxFile = remember(openGpxDocumentLauncher) {
        {
            openGpxDocumentLauncher.launch(GPX_MIME_TYPES)
        }
    }

    val launchHcPermissions = remember(healthConnectPermissionLauncher) {
        {
            healthConnectPermissionLauncher.launch(HealthConnectSyncManager.REQUIRED_PERMISSIONS)
        }
    }

    val runBleAction = remember(viewModel, bluetoothPermissionLauncher) {
        { action: BlePermissionAction, onPermitted: () -> Unit ->
            if (viewModel.bleSensorManager.hasRequiredPermissions()) {
                onPermitted()
            } else {
                pendingBlePermissionAction = action
                bluetoothPermissionLauncher.launch(BleCyclingSensorManager.requiredPermissions())
            }
        }
    }

    val requestBleScan = remember(runBleAction, viewModel) {
        { runBleAction(BlePermissionAction.SCAN_CSC) { viewModel.startBleSensorScan() } }
    }
    val connectPairedBle = remember(runBleAction, viewModel) {
        { runBleAction(BlePermissionAction.CONNECT_CSC) { viewModel.connectPairedBleSensor() } }
    }
    val requestBleHrScan = remember(runBleAction, viewModel) {
        { runBleAction(BlePermissionAction.SCAN_HR) { viewModel.startBleHrScan() } }
    }
    val connectPairedBleHr = remember(runBleAction, viewModel) {
        { runBleAction(BlePermissionAction.CONNECT_HR) { viewModel.connectPairedBleHrSensor() } }
    }

    val actions = remember(viewModel, context) {
        SingletrackAppActions(
            onSelectDestination = viewModel::selectDestination,
            onRequestLocationPermission = requestLocationPermission,
            onOpenExploreLocationPicker = { pickerPurpose = PickerPurpose.EXPLORE_LOCATION },
            onOpenOfflineLocationPicker = { pickerPurpose = PickerPurpose.OFFLINE_DOWNLOAD },
            onOpenSettings = { showSettingsDialog = true },
            onExpandFullScreenMap = { viewModel.openFullScreenMap() },
            onExpandTrailOnTopoMap = { trail -> viewModel.openFullScreenMap(focusTrail = trail) },
            onUpdateOfflineRegion = { region ->
                viewModel.downloadRegionForOffline(
                    name = region.name,
                    lat = region.centerLat,
                    lon = region.centerLon
                )
            },
            onStartRide = { viewModel.startRide() },
            onConnectHealthConnect = launchHcPermissions,
            onSyncRideOrConnect = { target ->
                if (viewModel.uiState.value.healthConnectStatus.permissionsGranted) {
                    viewModel.syncRideToHealthConnect(target)
                } else {
                    launchHcPermissions()
                }
            },
            onShareRideGpx = shareRideGpx,
            onSaveRideGpxFile = saveRideGpxFile,
            onSelectGpxFile = launchSelectGpxFile,
            onStartGpxNavigation = {
                if (viewModel.uiState.value.hasLocationPermission) {
                    viewModel.startGpxNavigation()
                } else {
                    pendingStartGpxNavAfterPermission = true
                    requestLocationPermission()
                }
            }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isTabletOrWide = maxWidth >= 600.dp
        val isExpanded = maxWidth >= 840.dp
        val showCompactTrailDetail = !isExpanded &&
            state.currentDestination == AppDestination.EXPLORE &&
            state.selectedTrail != null
        val showCompactRideDetail = !isExpanded &&
            state.currentDestination == AppDestination.RIDE &&
            state.selectedRide != null

        val isDark = isSystemInDarkTheme()
        val view = LocalView.current
        val selectedTrail = state.selectedTrail
        val selectedRide = state.selectedRide
        val activeLocation = state.activeLocation
        val gpxTrack = state.gpxNavigation.track
        val hasDarkTopHeader = state.isRecordingScreenOpen || (
            !state.isFullScreenMap &&
                !state.isFullScreenRideMap &&
                !state.gpxNavigation.isFullScreenMap &&
                !showCompactTrailDetail &&
                !showCompactRideDetail &&
                state.currentDestination == AppDestination.EXPLORE &&
                !(isExpanded && selectedTrail != null)
            )

        val keepScreenAwake = state.activeRide.status == RideRecordingStatus.RECORDING ||
            state.gpxNavigation.isNavigating
        KeepScreenAwakeEffect(keepAwake = keepScreenAwake)

        SideEffect {
            if (!view.isInEditMode) {
                val window = findActivity(view.context)?.window
                if (window != null) {
                    val controller = WindowCompat.getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = !isDark && !hasDarkTopHeader
                    controller.isAppearanceLightNavigationBars = !isDark
                }
            }
        }

        SingletrackScaffoldShell(
            state = state,
            viewModel = viewModel,
            actions = actions,
            snackbarHostState = snackbarHostState,
            isTabletOrWide = isTabletOrWide,
            isExpanded = isExpanded,
            showCompactTrailDetail = showCompactTrailDetail,
            showCompactRideDetail = showCompactRideDetail
        )

        if (state.isRecordingScreenOpen) {
            LiveRideCockpitScreen(
                activeRide = state.activeRide,
                measurementUnit = state.measurementUnit,
                bleSensorState = state.bleSensorState,
                hasLocationPermission = state.hasLocationPermission,
                onClose = viewModel::closeRecordingScreen,
                onOpenSettings = actions.onOpenSettings,
                onRequestLocationPermission = requestLocationPermission,
                onStartRide = actions.onStartRide,
                onPauseRide = viewModel::pauseRide,
                onResumeRide = viewModel::resumeRide,
                onFinishRide = viewModel::finishAndSaveRide,
                onDiscardRide = viewModel::discardRide,
                gpxNavigation = state.gpxNavigation,
                voiceCuesEnabled = state.voiceCuesEnabled,
                onToggleVoiceCues = viewModel::setVoiceCuesEnabled,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (state.isFullScreenMap && activeLocation != null) {
            val mapTrails = remember(state.filteredTrails, selectedTrail) {
                if (selectedTrail != null && state.filteredTrails.none { it.osmKey == selectedTrail.osmKey }) {
                    state.filteredTrails + selectedTrail
                } else {
                    state.filteredTrails
                }
            }
            val openTrailFromMap = remember(viewModel) {
                { trail: com.example.domain.model.Trail ->
                    viewModel.closeFullScreenMap()
                    viewModel.openTrailDetail(trail)
                }
            }
            BackHandler { viewModel.closeFullScreenMap() }
            TrailRadarMap(
                trails = mapTrails,
                origin = activeLocation,
                onOpenTrailDetail = openTrailFromMap,
                isFullScreen = true,
                onToggleFullScreen = viewModel::closeFullScreenMap,
                initialSelectedTrail = selectedTrail,
                measurementUnit = state.measurementUnit,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (state.isFullScreenRideMap && selectedRide != null) {
            BackHandler { viewModel.closeFullScreenRideMap() }
            RecordedRideTopoMap(
                ride = selectedRide,
                measurementUnit = state.measurementUnit,
                isFullScreen = true,
                onToggleFullScreen = viewModel::closeFullScreenRideMap,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (state.gpxNavigation.isFullScreenMap && gpxTrack != null) {
            BackHandler { viewModel.closeGpxFullScreenMap() }
            GpxNavigatorTopoMap(
                track = gpxTrack,
                navigationState = state.gpxNavigation,
                measurementUnit = state.measurementUnit,
                onToggleFollowLocation = viewModel::toggleGpxFollowLocation,
                onDisableFollowLocation = viewModel::disableGpxFollowLocation,
                isFullScreen = true,
                onToggleFullScreen = viewModel::closeGpxFullScreenMap,
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    if (pickerPurpose != PickerPurpose.NONE) {
        LocationPickerSheet(
            title = if (pickerPurpose == PickerPurpose.OFFLINE_DOWNLOAD) {
                "Download ${FormatUtils.formatRadiusShort(unit = state.measurementUnit)} Region"
            } else {
                "Choose Riding Area"
            },
            query = state.placeSearchQuery,
            results = state.placeSearchResults,
            isSearching = state.isSearchingPlaces,
            searchError = state.placeSearchError,
            onQueryChange = viewModel::updatePlaceSearchQuery,
            onSearch = viewModel::searchPlaces,
            onUseCurrentGps = {
                if (viewModel.uiState.value.hasLocationPermission) {
                    viewModel.locateAndScanCurrentPosition()
                } else {
                    requestLocationPermission()
                }
            },
            onSelectPlace = { place ->
                if (pickerPurpose == PickerPurpose.OFFLINE_DOWNLOAD) {
                    viewModel.downloadRegionForOffline(place.name, place.lat, place.lon)
                } else {
                    viewModel.selectCustomLocation(place)
                }
            },
            onDismiss = { pickerPurpose = PickerPurpose.NONE },
            measurementUnit = state.measurementUnit
        )
    }

    if (showSettingsDialog) {
        UnitSettingsDialog(
            currentUnit = state.measurementUnit,
            onSelectUnit = viewModel::setMeasurementUnit,
            loadOfflineByDefault = state.loadOfflineMapsByDefault,
            offlineRegions = state.offlineRegions,
            defaultOfflineRegionId = state.defaultOfflineRegionId,
            onToggleLoadOfflineByDefault = viewModel::setLoadOfflineMapsByDefault,
            onSelectDefaultOfflineRegion = viewModel::setDefaultOfflineRegion,
            openRecordingScreenOnStart = state.openRecordingScreenOnStart,
            onToggleOpenRecordingScreenOnStart = viewModel::setOpenRecordingScreenOnStart,
            voiceCuesEnabled = state.voiceCuesEnabled,
            onToggleVoiceCues = viewModel::setVoiceCuesEnabled,
            gpxFullVoiceNavigationEnabled = state.gpxFullVoiceNavigationEnabled,
            onToggleGpxFullVoiceNavigation = viewModel::setGpxFullVoiceNavigationEnabled,
            bleSensorState = state.bleSensorState,
            onRequestBleScan = requestBleScan,
            onStopBleScan = viewModel::stopBleSensorScan,
            onPairBleSensor = viewModel::pairBleSensor,
            onConnectPairedBle = connectPairedBle,
            onForgetBleSensor = viewModel::forgetBleSensor,
            onSelectWheelCircumference = viewModel::setWheelCircumferenceMm,
            onRequestBleHrScan = requestBleHrScan,
            onStopBleHrScan = viewModel::stopBleHrScan,
            onPairBleHrSensor = viewModel::pairBleHrSensor,
            onConnectPairedBleHr = connectPairedBleHr,
            onForgetBleHrSensor = viewModel::forgetBleHrSensor,
            healthConnectStatus = state.healthConnectStatus,
            autoSyncEnabled = state.autoSyncToHealthConnect,
            onConnectHealthConnect = launchHcPermissions,
            onInstallHealthConnect = {
                runCatching {
                    context.startActivity(
                        viewModel.healthConnectSyncManager.buildInstallHealthConnectIntent()
                    )
                }
            },
            onOpenHealthConnectSettings = {
                runCatching {
                    context.startActivity(
                        viewModel.healthConnectSyncManager.buildOpenHealthConnectSettingsIntent()
                    )
                }
            },
            onOpenGoogleFit = {
                viewModel.healthConnectSyncManager.buildOpenGoogleFitIntent()?.let {
                    context.startActivity(it)
                }
            },
            onToggleAutoSync = viewModel::setAutoSyncToHealthConnect,
            onDismiss = {
                viewModel.stopBleSensorScan()
                viewModel.stopBleHrScan()
                showSettingsDialog = false
            }
        )
    }
}

private val GPX_MIME_TYPES = arrayOf(
    "application/gpx+xml",
    "application/xml",
    "text/xml",
    "application/octet-stream",
    "*/*"
)

@Composable
internal fun KeepScreenAwakeEffect(keepAwake: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, keepAwake) {
        val window = findActivity(view.context)?.window
        if (!view.isInEditMode) {
            view.keepScreenOn = keepAwake
            if (keepAwake) {
                window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        onDispose {
            if (!view.isInEditMode) {
                view.keepScreenOn = false
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
}

private tailrec fun findActivity(context: Context): Activity? = when (context) {
    is Activity -> context
    is ContextWrapper -> findActivity(context.baseContext)
    else -> null
}
