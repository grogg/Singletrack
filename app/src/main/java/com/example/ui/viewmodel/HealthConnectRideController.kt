package com.example.ui.viewmodel

import com.example.data.bluetooth.BleCyclingSensorManager
import com.example.data.bluetooth.HrSensorReading
import com.example.data.health.ConnectedHealthSnapshot
import com.example.data.health.ExternalHealthRideSummary
import com.example.data.health.HealthConnectSyncManager
import com.example.data.health.HealthRideMerger
import com.example.data.local.AppPreferences
import com.example.data.repository.RideRepository
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class HealthConnectRideController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<MainUiState>,
    private val healthConnectSyncManager: HealthConnectSyncManager,
    private val rideRepository: RideRepository,
    private val bleSensorManager: BleCyclingSensorManager,
    private val appPreferences: AppPreferences,
    private val onApplyLiveHealthHrReading: (HrSensorReading) -> Unit
) {
    private var liveHrPollingJob: Job? = null
    private var lastPolledHrTimestampMillis: Long = 0L
    private var lastPolledStatus: RideRecordingStatus? = null

    fun setUseHealthConnectData(enabled: Boolean) {
        appPreferences.useHealthConnectData = enabled
        uiState.update {
            it.copy(
                useHealthConnectData = enabled,
                connectedHealthSnapshot = if (enabled) it.connectedHealthSnapshot else ConnectedHealthSnapshot()
            )
        }
        if (enabled) {
            refreshConnectedSnapshot()
            syncLiveHrPolling(forceRestart = true)
        } else {
            liveHrPollingJob?.cancel()
            liveHrPollingJob = null
        }
    }

    fun onHealthStatusRefreshed() {
        refreshConnectedSnapshot()
        syncLiveHrPolling(forceRestart = true)
    }

    fun refreshConnectedSnapshot() {
        val state = uiState.value
        if (!state.useHealthConnectData || !state.healthConnectStatus.readPermissionsGranted) {
            uiState.update {
                it.copy(
                    isLoadingHealthData = false,
                    connectedHealthSnapshot = ConnectedHealthSnapshot()
                )
            }
            return
        }
        scope.launch {
            uiState.update { it.copy(isLoadingHealthData = true) }
            val result = healthConnectSyncManager.readConnectedSnapshot()
            result.onSuccess { snapshot ->
                uiState.update {
                    it.copy(
                        connectedHealthSnapshot = snapshot,
                        isLoadingHealthData = false
                    )
                }
            }.onFailure {
                uiState.update { it.copy(isLoadingHealthData = false) }
            }
        }
    }

    fun syncLiveHrPolling(
        status: RideRecordingStatus = uiState.value.activeRide.status,
        forceRestart: Boolean = false
    ) {
        val state = uiState.value
        val shouldPoll = state.isRecordingScreenOpen || status == RideRecordingStatus.RECORDING
        if (!shouldPoll) {
            liveHrPollingJob?.cancel()
            liveHrPollingJob = null
            lastPolledStatus = null
            if (status == RideRecordingStatus.IDLE) {
                lastPolledHrTimestampMillis = 0L
            }
            return
        }
        if (!state.useHealthConnectData || !state.healthConnectStatus.hasHeartRateRead) {
            liveHrPollingJob?.cancel()
            liveHrPollingJob = null
            lastPolledStatus = null
            return
        }
        val statusChanged = lastPolledStatus != status
        lastPolledStatus = status
        if (liveHrPollingJob?.isActive == true && !forceRestart && !statusChanged) return

        if (forceRestart) {
            refreshConnectedSnapshot()
        }
        liveHrPollingJob?.cancel()
        liveHrPollingJob = scope.launch {
            while (isActive) {
                val current = uiState.value
                val stillActive = current.isRecordingScreenOpen ||
                    current.activeRide.status == RideRecordingStatus.RECORDING
                if (!stillActive ||
                    !current.useHealthConnectData ||
                    !current.healthConnectStatus.hasHeartRateRead
                ) {
                    break
                }
                val now = System.currentTimeMillis()
                if (bleSensorManager.getLatestFreshHeartRate(now) == null) {
                    val isRecording = current.activeRide.status == RideRecordingStatus.RECORDING
                    val rideWindowStart = (current.activeRide.startTimeMillis.takeIf { it > 0L } ?: now) -
                        RIDE_HR_LOOKBACK_MS
                    val querySince = if (isRecording) {
                        minOf(rideWindowStart, now - LIVE_IDLE_HR_LOOKBACK_MS)
                    } else {
                        now - LIVE_IDLE_HR_LOOKBACK_MS
                    }
                    val latest = healthConnectSyncManager.readLatestHeartRateSample(querySince)
                    val syncTime = System.currentTimeMillis()
                    if (latest != null) {
                        uiState.update { latestState ->
                            val prevSnap = latestState.connectedHealthSnapshot
                            val prevTs = prevSnap.latestHeartRateTimeMillis ?: 0L
                            val shouldUpdateSnap = latest.timestampMillis > prevTs ||
                                (latest.timestampMillis == prevTs && latest.bpm != prevSnap.latestHeartRateBpm) ||
                                prevSnap.latestHeartRateBpm == null
                            if (shouldUpdateSnap) {
                                val nextSources = if (!latest.sourceLabel.isNullOrBlank() &&
                                    !prevSnap.connectedSources.contains(latest.sourceLabel)
                                ) {
                                    prevSnap.connectedSources + latest.sourceLabel
                                } else {
                                    prevSnap.connectedSources
                                }
                                latestState.copy(
                                    connectedHealthSnapshot = prevSnap.copy(
                                        latestHeartRateBpm = latest.bpm,
                                        latestHeartRateTimeMillis = latest.timestampMillis,
                                        latestHeartRateSource = latest.sourceLabel ?: prevSnap.latestHeartRateSource,
                                        connectedSources = nextSources,
                                        lastSyncedMillis = syncTime
                                    )
                                )
                            } else {
                                latestState.copy(
                                    connectedHealthSnapshot = prevSnap.copy(lastSyncedMillis = syncTime)
                                )
                            }
                        }
                        val isNewRideReading = latest.timestampMillis > lastPolledHrTimestampMillis ||
                            (latest.timestampMillis == lastPolledHrTimestampMillis &&
                                latest.bpm != current.activeRide.currentHeartRateBpm)
                        if (isRecording && latest.timestampMillis >= rideWindowStart && isNewRideReading) {
                            lastPolledHrTimestampMillis = latest.timestampMillis
                            onApplyLiveHealthHrReading(
                                HrSensorReading(
                                    sensorName = latest.sourceLabel ?: "Health Connect",
                                    heartRateBpm = latest.bpm,
                                    timestampMillis = latest.timestampMillis
                                )
                            )
                        }
                    } else {
                        uiState.update { latestState ->
                            latestState.copy(
                                connectedHealthSnapshot = latestState.connectedHealthSnapshot.copy(
                                    lastSyncedMillis = syncTime
                                )
                            )
                        }
                    }
                }
                delay(LIVE_HR_POLL_INTERVAL_MS)
            }
        }
    }

    suspend fun enrichSavedRideIfEnabled(ride: RecordedRide): RecordedRide {
        val state = uiState.value
        if (!state.useHealthConnectData || !state.healthConnectStatus.readPermissionsGranted) {
            return ride
        }
        return healthConnectSyncManager.enrichRideWithConnectedData(ride).getOrDefault(ride)
    }

    fun pullHealthDataForRide(ride: RecordedRide) {
        scope.launch {
            uiState.update { it.copy(enrichingRideId = ride.id) }
            val result = healthConnectSyncManager.enrichRideWithConnectedData(ride)
            result.onSuccess { enriched ->
                if (enriched != ride) {
                    rideRepository.saveRide(enriched)
                    val source = enriched.healthDataSourceLabel ?: "Health Connect"
                    val details = buildList {
                        enriched.avgHeartRateBpm?.let { add("HR $it bpm") }
                        enriched.activeCaloriesKcal?.let { add("$it kcal") }
                        enriched.avgCadenceRpm?.let { add("$it rpm") }
                        enriched.avgPowerWatts?.let { add("$it W") }
                    }.joinToString(", ")
                    val msg = if (details.isNotEmpty()) {
                        "Imported $details from $source"
                    } else {
                        "Updated ride with Health Connect data from $source"
                    }
                    uiState.update { it.copy(enrichingRideId = null, snackbarMessage = msg) }
                } else {
                    uiState.update {
                        it.copy(
                            enrichingRideId = null,
                            snackbarMessage = "No new Fitbit or connected device metrics found for this ride window."
                        )
                    }
                }
            }.onFailure { err ->
                uiState.update {
                    it.copy(
                        enrichingRideId = null,
                        snackbarMessage = "Health Connect read failed: ${err.localizedMessage ?: "Unavailable"}"
                    )
                }
            }
        }
    }

    fun openWorkoutsImport() {
        uiState.update { it.copy(showHealthConnectWorkoutsDialog = true) }
        loadExternalCyclingSessions()
    }

    fun closeWorkoutsImport() {
        uiState.update { it.copy(showHealthConnectWorkoutsDialog = false) }
    }

    fun loadExternalCyclingSessions() {
        scope.launch {
            uiState.update { it.copy(isLoadingExternalHealthSessions = true) }
            val result = healthConnectSyncManager.readExternalCyclingSessions(daysBack = 30L)
            result.onSuccess { sessions ->
                uiState.update {
                    it.copy(
                        externalHealthSessions = sessions,
                        isLoadingExternalHealthSessions = false
                    )
                }
            }.onFailure { err ->
                uiState.update {
                    it.copy(
                        isLoadingExternalHealthSessions = false,
                        snackbarMessage = "Could not load connected workouts: ${err.localizedMessage ?: "Error"}"
                    )
                }
            }
        }
    }

    fun importExternalCyclingSession(summary: ExternalHealthRideSummary) {
        scope.launch {
            uiState.update { it.copy(importingHealthSessionId = summary.sessionId) }
            val candidateId = "hc_${summary.sessionId}"
            val existingIds = rideRepository.getAllSavedRideIds().toHashSet()
            if (existingIds.contains(candidateId)) {
                uiState.update {
                    it.copy(
                        importingHealthSessionId = null,
                        snackbarMessage = "\"${summary.title}\" is already saved in Singletrack."
                    )
                }
                return@launch
            }

            val matchedTrail = if (summary.routePoints.isNotEmpty()) {
                val offlineCandidates = rideRepository.getOfflineTrailsNearRoute(summary.routePoints)
                val allCandidates = (uiState.value.trails + offlineCandidates).distinctBy { it.osmKey }
                RideTrailMatcher.matchTrailNames(summary.routePoints, allCandidates)
            } else {
                null
            }

            val rideToSave = HealthRideMerger.toRecordedRide(summary, matchedTrailName = matchedTrail)
            rideRepository.saveRide(rideToSave)
            uiState.update {
                it.copy(
                    importingHealthSessionId = null,
                    snackbarMessage = "Imported \"${rideToSave.title}\" from ${summary.sourceLabel}"
                )
            }
        }
    }

    fun onPermissionsResult(granted: Set<String>) {
        val hasWrite = granted.containsAll(HealthConnectSyncManager.CORE_PERMISSIONS)
        val hasRead = granted.any { it in HealthConnectSyncManager.CORE_READ_PERMISSIONS }
        val message = when {
            hasWrite && hasRead ->
                "Health Connect connected! Rides can sync out and read HR & metrics from Fitbit and watches."
            hasWrite ->
                "Health Connect write access granted. Grant read access anytime to import HR & watch data."
            hasRead ->
                "Health Connect read access granted for heart rate and connected device metrics."
            else ->
                "Health Connect permissions were not granted."
        }
        uiState.update { it.copy(snackbarMessage = message) }
    }

    fun clear() {
        liveHrPollingJob?.cancel()
        liveHrPollingJob = null
    }

    companion object {
        private const val LIVE_HR_POLL_INTERVAL_MS = 5_000L
        private const val RIDE_HR_LOOKBACK_MS = 120_000L
        private const val LIVE_IDLE_HR_LOOKBACK_MS = 30 * 60_000L
    }
}
