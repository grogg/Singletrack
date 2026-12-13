package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.example.ui.components.FormatUtils
import com.example.ui.components.HealthConnectWorkoutsDialog
import com.example.ui.components.LocationPickerSheet
import com.example.ui.components.UnitSettingsDialog
import com.example.ui.viewmodel.MainUiState
import com.example.ui.viewmodel.TrailViewModel

@Composable
internal fun SingletrackModals(
    state: MainUiState,
    viewModel: TrailViewModel,
    pickerPurpose: PickerPurpose,
    showSettingsDialog: Boolean,
    onDismissPicker: () -> Unit,
    onDismissSettings: () -> Unit,
    onRequestLocationPermission: (PickerPurpose) -> Unit,
    onRequestBleScan: () -> Unit,
    onConnectPairedBle: () -> Unit,
    onRequestBleHrScan: () -> Unit,
    onConnectPairedBleHr: () -> Unit,
    onConnectHealthConnect: () -> Unit
) {
    val context = LocalContext.current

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
                if (viewModel.syncLocationPermission()) {
                    if (pickerPurpose == PickerPurpose.OFFLINE_DOWNLOAD) {
                        viewModel.downloadCurrentGpsRegionForOffline()
                    } else {
                        viewModel.locateAndScanCurrentPosition(forceRefresh = true)
                    }
                } else {
                    onRequestLocationPermission(pickerPurpose)
                }
            },
            onSelectPlace = { place ->
                if (pickerPurpose == PickerPurpose.OFFLINE_DOWNLOAD) {
                    viewModel.downloadRegionForOffline(place.name, place.lat, place.lon)
                } else {
                    viewModel.selectCustomLocation(place)
                }
            },
            onDismiss = onDismissPicker,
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
            onRequestBleScan = onRequestBleScan,
            onStopBleScan = viewModel::stopBleSensorScan,
            onPairBleSensor = viewModel::pairBleSensor,
            onConnectPairedBle = onConnectPairedBle,
            onForgetBleSensor = viewModel::forgetBleSensor,
            onSelectWheelCircumference = viewModel::setWheelCircumferenceMm,
            onRequestBleHrScan = onRequestBleHrScan,
            onStopBleHrScan = viewModel::stopBleHrScan,
            onPairBleHrSensor = viewModel::pairBleHrSensor,
            onConnectPairedBleHr = onConnectPairedBleHr,
            onForgetBleHrSensor = viewModel::forgetBleHrSensor,
            healthConnectStatus = state.healthConnectStatus,
            autoSyncEnabled = state.autoSyncToHealthConnect,
            useHealthConnectData = state.useHealthConnectData,
            connectedHealthSnapshot = state.connectedHealthSnapshot,
            isLoadingHealthData = state.isLoadingHealthData,
            onConnectHealthConnect = onConnectHealthConnect,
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
            onToggleUseHealthConnectData = viewModel::setUseHealthConnectData,
            onRefreshHealthSnapshot = viewModel::refreshConnectedHealthSnapshot,
            onOpenHealthConnectImport = {
                onDismissSettings()
                viewModel.openHealthConnectWorkoutsDialog()
            },
            onDismiss = {
                viewModel.stopBleSensorScan()
                viewModel.stopBleHrScan()
                onDismissSettings()
            }
        )
    }

    if (state.showHealthConnectWorkoutsDialog) {
        val importedRideIds = remember(state.recordedRides, state.archivedRides) {
            (state.recordedRides + state.archivedRides).map { it.id }.toHashSet()
        }
        HealthConnectWorkoutsDialog(
            sessions = state.externalHealthSessions,
            importedRideIds = importedRideIds,
            measurementUnit = state.measurementUnit,
            isLoading = state.isLoadingExternalHealthSessions,
            importingSessionId = state.importingHealthSessionId,
            hasReadPermission = state.healthConnectStatus.readPermissionsGranted,
            onRefresh = viewModel::loadExternalHealthSessions,
            onImportSession = viewModel::importExternalHealthSession,
            onGrantPermissions = onConnectHealthConnect,
            onOpenHealthConnectSettings = {
                runCatching {
                    context.startActivity(
                        viewModel.healthConnectSyncManager.buildOpenHealthConnectSettingsIntent()
                    )
                }
            },
            onDismiss = viewModel::closeHealthConnectWorkoutsDialog
        )
    }
}

@Composable
internal fun KeepScreenAwakeEffect(keepAwake: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, keepAwake) {
        val window = findHostActivity(view.context)?.window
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

@Composable
internal fun SystemBarsAppearanceEffect(hasDarkTopHeader: Boolean) {
    val isDark = isSystemInDarkTheme()
    val view = LocalView.current
    SideEffect {
        if (!view.isInEditMode) {
            val window = findHostActivity(view.context)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !isDark && !hasDarkTopHeader
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }
    }
}

internal tailrec fun findHostActivity(context: Context): Activity? = when (context) {
    is Activity -> context
    is ContextWrapper -> findHostActivity(context.baseContext)
    else -> null
}
