package com.example

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.bluetooth.BleCyclingSensorManager
import com.example.data.export.GpxExporter
import com.example.data.export.GpxTrackParser
import com.example.data.health.HealthConnectSyncManager
import com.example.data.location.RideRecordingService
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.ui.components.GpxNavigatorTopoMap
import com.example.ui.components.RecordedRideTopoMap
import com.example.ui.components.TrailRadarMap
import com.example.ui.screens.GPX_MIME_TYPES
import com.example.ui.screens.KeepScreenAwakeEffect
import com.example.ui.screens.LiveRideCockpitScreen
import com.example.ui.screens.PickerPurpose
import com.example.ui.screens.SingletrackAppActions
import com.example.ui.screens.SingletrackModals
import com.example.ui.screens.SingletrackScaffoldShell
import com.example.ui.screens.SystemBarsAppearanceEffect
import com.example.ui.theme.SingletrackTheme
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.BlePermissionAction
import com.example.ui.viewmodel.TrailViewModel

data class PendingGpxOpenRequest(val uri: Uri, val token: Long)

class MainActivity : ComponentActivity() {
    private var openRecordingFromNotification by mutableStateOf(false)
    private var pendingGpxOpenRequest by mutableStateOf<PendingGpxOpenRequest?>(null)
    private var nextGpxToken = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent, allowGpxOpen = savedInstanceState == null)
        EdgeToEdgeCompat.enable(this)
        setContent {
            SingletrackTheme {
                SingletrackApp(
                    openRecordingFromNotification = openRecordingFromNotification,
                    onConsumedOpenRecordingIntent = { openRecordingFromNotification = false },
                    pendingGpxOpenRequest = pendingGpxOpenRequest,
                    onConsumedGpxOpenIntent = { pendingGpxOpenRequest = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent, allowGpxOpen = true)
    }

    private fun handleIncomingIntent(intent: Intent?, allowGpxOpen: Boolean) {
        if (intent?.getBooleanExtra(RideRecordingService.EXTRA_OPEN_RECORDING_COCKPIT, false) == true) {
            openRecordingFromNotification = true
            intent.removeExtra(RideRecordingService.EXTRA_OPEN_RECORDING_COCKPIT)
        }
        if (allowGpxOpen) {
            GpxTrackParser.extractIncomingGpxUri(intent)?.let { uri ->
                nextGpxToken += 1L
                pendingGpxOpenRequest = PendingGpxOpenRequest(uri = uri, token = nextGpxToken)
            }
        }
    }
}

@Composable
fun SingletrackApp(
    viewModel: TrailViewModel = viewModel(),
    openRecordingFromNotification: Boolean = false,
    onConsumedOpenRecordingIntent: () -> Unit = {},
    pendingGpxOpenRequest: PendingGpxOpenRequest? = null,
    onConsumedGpxOpenIntent: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var pickerPurpose by remember { mutableStateOf(PickerPurpose.NONE) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var pendingBlePermissionAction by remember { mutableStateOf(BlePermissionAction.CONNECT_ALL) }
    var pendingGpxExportRide by remember { mutableStateOf<RecordedRide?>(null) }
    var pendingStartGpxNavAfterPermission by remember { mutableStateOf(false) }
    var pendingOfflineGpsAfterPermission by remember { mutableStateOf(false) }
    var hasAskedNotificationPermission by rememberSaveable { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.syncLocationPermission()
                viewModel.refreshHealthConnectStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        val startGpx = pendingStartGpxNavAfterPermission
        val downloadOffline = pendingOfflineGpsAfterPermission
        pendingStartGpxNavAfterPermission = false
        pendingOfflineGpsAfterPermission = false
        viewModel.onLocationPermissionResult(
            granted = granted,
            triggerExploreScan = !startGpx && !downloadOffline,
            downloadOfflineAfter = downloadOffline
        )
        if (granted && startGpx) {
            viewModel.startGpxNavigation()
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
            viewModel.saveRideGpxToUri(uri, targetRide)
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

    LaunchedEffect(pendingGpxOpenRequest?.token) {
        val request = pendingGpxOpenRequest ?: return@LaunchedEffect
        viewModel.openExternalGpxFile(request.uri)
        onConsumedGpxOpenIntent()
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
            viewModel.shareRideGpx(ride) { intent ->
                context.startActivity(intent)
            }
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

    val actions = remember(
        viewModel,
        requestLocationPermission,
        shareRideGpx,
        saveRideGpxFile,
        launchSelectGpxFile,
        launchHcPermissions
    ) {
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
            onSetRideArchived = viewModel::setRideArchived,
            onSelectGpxFile = launchSelectGpxFile,
            onStartGpxNavigation = {
                if (viewModel.uiState.value.hasLocationPermission) {
                    viewModel.startGpxNavigation()
                } else {
                    pendingStartGpxNavAfterPermission = true
                    requestLocationPermission()
                }
            },
            onPullHealthDataOrConnect = { target ->
                if (viewModel.uiState.value.healthConnectStatus.readPermissionsGranted) {
                    viewModel.pullHealthDataForRide(target)
                } else {
                    launchHcPermissions()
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
            (state.currentDestination == AppDestination.RIDE ||
                state.currentDestination == AppDestination.LOGS) &&
            state.selectedRide != null
        val showCompactArchivedRides = !isExpanded &&
            state.currentDestination == AppDestination.RIDE &&
            state.isArchivedRidesOpen &&
            state.selectedRide == null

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
                !showCompactArchivedRides &&
                state.currentDestination == AppDestination.EXPLORE &&
                !(isExpanded && selectedTrail != null)
            )

        val keepScreenAwake = state.activeRide.status == RideRecordingStatus.RECORDING ||
            state.gpxNavigation.isNavigating
        KeepScreenAwakeEffect(keepAwake = keepScreenAwake)
        SystemBarsAppearanceEffect(hasDarkTopHeader = hasDarkTopHeader)

        SingletrackScaffoldShell(
            state = state,
            viewModel = viewModel,
            actions = actions,
            snackbarHostState = snackbarHostState,
            isTabletOrWide = isTabletOrWide,
            isExpanded = isExpanded,
            showCompactTrailDetail = showCompactTrailDetail,
            showCompactRideDetail = showCompactRideDetail,
            showCompactArchivedRides = showCompactArchivedRides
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
                healthConnectHrReady = state.useHealthConnectData && state.healthConnectStatus.hasHeartRateRead,
                connectedHealthSnapshot = state.connectedHealthSnapshot,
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
                userLocation = state.lastKnownUserLocation,
                onResolveUserLocation = viewModel::resolveCurrentUserLocation,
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

    SingletrackModals(
        state = state,
        viewModel = viewModel,
        pickerPurpose = pickerPurpose,
        showSettingsDialog = showSettingsDialog,
        onDismissPicker = { pickerPurpose = PickerPurpose.NONE },
        onDismissSettings = { showSettingsDialog = false },
        onRequestLocationPermission = { purpose ->
            pendingOfflineGpsAfterPermission = (purpose == PickerPurpose.OFFLINE_DOWNLOAD)
            requestLocationPermission()
        },
        onRequestBleScan = requestBleScan,
        onConnectPairedBle = connectPairedBle,
        onRequestBleHrScan = requestBleHrScan,
        onConnectPairedBleHr = connectPairedBleHr,
        onConnectHealthConnect = launchHcPermissions
    )
}
