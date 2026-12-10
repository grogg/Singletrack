package com.example.ui.viewmodel

import com.example.data.local.AppPreferences
import com.example.data.repository.TrailRepository
import com.example.domain.model.LocationPlace
import com.example.domain.model.OfflineRegion
import com.example.domain.model.Trail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class OfflineAndPlaceHelper(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<MainUiState>,
    private val trailRepository: TrailRepository,
    private val appPreferences: AppPreferences
) {
    private var offlineDownloadJob: Job? = null
    private var placeSearchJob: Job? = null

    fun downloadRegionForOffline(name: String, lat: Double, lon: Double) {
        if (offlineDownloadJob?.isActive == true || uiState.value.isDownloadingRegion) return
        uiState.update {
            it.copy(
                isDownloadingRegion = true,
                downloadingRegionName = name
            )
        }
        offlineDownloadJob = scope.launch {
            val result = trailRepository.downloadRegionForOffline(name, lat, lon)
            result.onSuccess { region ->
                uiState.update {
                    it.copy(
                        isDownloadingRegion = false,
                        downloadingRegionName = null,
                        snackbarMessage = "Downloaded ${region.trailCount} trails in ${region.name} for offline use"
                    )
                }
            }.onFailure { error ->
                uiState.update {
                    it.copy(
                        isDownloadingRegion = false,
                        downloadingRegionName = null,
                        snackbarMessage = "Offline download failed: ${error.localizedMessage ?: "Network error"}"
                    )
                }
            }
        }
    }

    suspend fun loadOfflineRegionIntoState(region: OfflineRegion) {
        val place = LocationPlace(
            name = region.name,
            lat = region.centerLat,
            lon = region.centerLon,
            isCurrentGps = false
        )
        val trails = trailRepository.loadOfflineRegionTrails(
            regionId = region.id,
            referenceLat = region.centerLat,
            referenceLon = region.centerLon
        )
        val currentState = uiState.value
        val sortedTrails = withContext(Dispatchers.Default) {
            applyTrailFiltersAndSort(
                trails = trails,
                query = currentState.searchQuery,
                difficulty = currentState.selectedDifficulty,
                sortOrder = currentState.sortOrder
            )
        }
        uiState.update { state ->
            val filtered = if (
                state.searchQuery == currentState.searchQuery &&
                state.selectedDifficulty == currentState.selectedDifficulty &&
                state.sortOrder == currentState.sortOrder
            ) {
                sortedTrails
            } else {
                applyTrailFiltersAndSort(
                    trails = trails,
                    query = state.searchQuery,
                    difficulty = state.selectedDifficulty,
                    sortOrder = state.sortOrder
                )
            }
            state.copy(
                currentDestination = AppDestination.EXPLORE,
                activeLocation = place,
                trails = trails,
                filteredTrails = filtered,
                isLoadingTrails = false,
                trailErrorMessage = null,
                isFromOfflineCache = true,
                usedSingletrackFallback = false,
                activeOfflineRegionName = region.name,
                isCurrentAreaSavedOffline = true,
                selectedTrail = null,
                isLoadingTrailGeometry = false,
                isLoadingElevation = false
            )
        }
    }

    fun deleteOfflineRegion(regionId: String) {
        scope.launch {
            trailRepository.deleteOfflineRegion(regionId)
            var updatedDefaultId: String? = null
            var defaultChanged = false
            uiState.update { state ->
                if (state.defaultOfflineRegionId == regionId) {
                    val nextDefault = state.offlineRegions.firstOrNull { it.id != regionId }?.id
                    updatedDefaultId = nextDefault
                    defaultChanged = true
                    state.copy(
                        defaultOfflineRegionId = nextDefault,
                        snackbarMessage = "Offline region removed"
                    )
                } else {
                    state.copy(snackbarMessage = "Offline region removed")
                }
            }
            if (defaultChanged) {
                appPreferences.defaultOfflineRegionId = updatedDefaultId
            }
        }
    }

    fun updatePlaceSearchQuery(query: String) {
        placeSearchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            uiState.update {
                it.copy(
                    placeSearchQuery = query,
                    placeSearchResults = emptyList(),
                    isSearchingPlaces = false,
                    placeSearchError = null
                )
            }
            return
        }

        uiState.update { it.copy(placeSearchQuery = query, placeSearchError = null) }
        if (trimmed.length >= 3) {
            placeSearchJob = scope.launch {
                delay(300L)
                executePlaceSearch(trimmed)
            }
        }
    }

    fun searchPlaces() {
        val query = uiState.value.placeSearchQuery.trim()
        if (query.length < 2) return
        placeSearchJob?.cancel()
        placeSearchJob = scope.launch {
            executePlaceSearch(query)
        }
    }

    private suspend fun executePlaceSearch(query: String) {
        uiState.update { it.copy(isSearchingPlaces = true, placeSearchError = null) }
        val res = trailRepository.searchPlaces(query)
        res.onSuccess { places ->
            if (uiState.value.placeSearchQuery.trim().equals(query, ignoreCase = true)) {
                uiState.update {
                    it.copy(
                        isSearchingPlaces = false,
                        placeSearchResults = places,
                        placeSearchError = if (places.isEmpty()) "No matching locations found." else null
                    )
                }
            } else {
                uiState.update { it.copy(isSearchingPlaces = false) }
            }
        }.onFailure { err ->
            if (uiState.value.placeSearchQuery.trim().equals(query, ignoreCase = true)) {
                uiState.update {
                    it.copy(
                        isSearchingPlaces = false,
                        placeSearchError = err.localizedMessage ?: "Search failed"
                    )
                }
            } else {
                uiState.update { it.copy(isSearchingPlaces = false) }
            }
        }
    }

    fun clear() {
        offlineDownloadJob?.cancel()
        placeSearchJob?.cancel()
    }
}

internal fun MainUiState.withEnrichedTrail(
    osmKey: String,
    isLoadingTrailGeometry: Boolean = this.isLoadingTrailGeometry,
    isLoadingElevation: Boolean = this.isLoadingElevation,
    transform: (Trail) -> Trail
): MainUiState {
    val enrichItem: (Trail) -> Trail = { item ->
        if (item.osmKey == osmKey) transform(item) else item
    }
    val updatedSelected = selectedTrail?.let { sel ->
        if (sel.osmKey == osmKey) transform(sel) else sel
    }
    return copy(
        selectedTrail = updatedSelected,
        isLoadingTrailGeometry = isLoadingTrailGeometry,
        isLoadingElevation = isLoadingElevation,
        trails = trails.map(enrichItem),
        filteredTrails = filteredTrails.map(enrichItem)
    )
}
