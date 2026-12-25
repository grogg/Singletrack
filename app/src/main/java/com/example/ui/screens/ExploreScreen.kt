package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.remote.SingletrackImageLoader
import com.example.domain.model.GeoPoint
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.domain.model.TrailSortOrder
import com.example.domain.model.TrailViewMode
import com.example.ui.components.FormatUtils
import com.example.ui.components.TrailRadarMap
import com.example.ui.viewmodel.ExploreUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    state: ExploreUiState,
    onRequestLocationPermission: () -> Unit,
    onOpenLocationPicker: () -> Unit,
    onOpenSettings: () -> Unit,
    onRefreshTrails: () -> Unit,
    onDownloadRegion: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSelectDifficulty: (TrailDifficulty?) -> Unit,
    onSelectSortOrder: (TrailSortOrder) -> Unit,
    onSelectViewMode: (TrailViewMode) -> Unit,
    onOpenTrailDetail: (Trail) -> Unit,
    onExpandFullScreenMap: () -> Unit,
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp,
    onResolveUserLocation: (suspend () -> GeoPoint?)? = null
) {
    val unit = state.measurementUnit
    var sortMenuExpanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val imageLoader = remember(context) { SingletrackImageLoader.get(context) }

    Column(modifier = modifier.fillMaxSize()) {
        ExploreHeroBanner(
            activeLocation = state.activeLocation,
            isLocating = state.isLocating,
            isDownloadingRegion = state.isDownloadingRegion,
            isCurrentAreaSavedOffline = state.isCurrentAreaSavedOffline,
            measurementUnit = unit,
            imageLoader = imageLoader,
            topInset = topInset,
            onRefreshTrails = onRefreshTrails,
            onOpenLocationPicker = onOpenLocationPicker,
            onOpenSettings = onOpenSettings,
            onDownloadRegion = onDownloadRegion
        )

        if (state.activeLocation == null && !state.isLocating) {
            LocationPermissionPromptCard(
                reason = state.locationUnavailableReason,
                hasPermission = state.hasLocationPermission,
                measurementUnit = unit,
                imageLoader = imageLoader,
                onRequestPermission = onRequestLocationPermission,
                onRetryGps = onRefreshTrails,
                onOpenLocationPicker = onOpenLocationPicker,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            )
            return@Column
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text(stringResource(R.string.search_trails_hint)) },
                    singleLine = true,
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = null)
                    },
                    trailingIcon = {
                        if (state.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchQueryChange("") }) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.cd_search_clear)
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("trail_search_input")
                )

                Box {
                    FilledTonalButton(
                        onClick = { sortMenuExpanded = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                        modifier = Modifier.testTag("sort_trails_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Sort,
                            contentDescription = "Sort trails",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(state.sortOrder.label)
                    }
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false }
                    ) {
                        TrailSortOrder.entries.forEach { order ->
                            DropdownMenuItem(
                                text = { Text(order.label) },
                                onClick = {
                                    onSelectSortOrder(order)
                                    sortMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            val difficultyCounts = remember(state.trails) {
                state.trails.groupingBy { it.difficulty }.eachCount()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = state.selectedDifficulty == null,
                    onClick = { onSelectDifficulty(null) },
                    label = { Text("All (${state.trails.size})") }
                )
                TrailDifficulty.entries.forEach { difficulty ->
                    val count = difficultyCounts[difficulty] ?: 0
                    if (count > 0 || state.selectedDifficulty == difficulty) {
                        FilterChip(
                            selected = state.selectedDifficulty == difficulty,
                            onClick = { onSelectDifficulty(difficulty) },
                            label = { Text("${difficulty.label} ($count)") }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.weight(1f)
                ) {
                    SegmentedButton(
                        selected = state.viewMode == TrailViewMode.LIST,
                        onClick = { onSelectViewMode(TrailViewMode.LIST) },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        icon = {
                            Icon(
                                Icons.AutoMirrored.Filled.FormatListBulleted,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        modifier = Modifier.testTag("view_mode_list")
                    ) {
                        Text(stringResource(R.string.tab_list))
                    }
                    SegmentedButton(
                        selected = state.viewMode == TrailViewMode.MAP,
                        onClick = { onSelectViewMode(TrailViewMode.MAP) },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        icon = {
                            Icon(
                                Icons.Filled.Explore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        modifier = Modifier.testTag("view_mode_map")
                    ) {
                        Text(stringResource(R.string.tab_map))
                    }
                }
            }

            if (state.isFromOfflineCache) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Filled.CloudDone,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Viewing Offline Region${state.activeOfflineRegionName?.let { ": $it" } ?: ""}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }

        when {
            state.isLoadingTrails || state.isLocating -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = if (state.isLocating) {
                                "Locating your position…"
                            } else {
                                "Scanning OpenStreetMap trails within ${FormatUtils.formatRadiusLong(unit = unit)}…"
                            },
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }

            state.trailErrorMessage != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Unable to Scan Trails",
                                style = MaterialTheme.typography.titleLarge
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = state.trailErrorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(onClick = onRefreshTrails) {
                                Text("Retry Scan")
                            }
                        }
                    }
                }
            }

            state.filteredTrails.isEmpty() -> {
                EmptyTrailsCard(
                    onClearFilter = {
                        onSearchQueryChange("")
                        onSelectDifficulty(null)
                    },
                    onOpenLocationPicker = onOpenLocationPicker,
                    hasAnyTrails = state.trails.isNotEmpty(),
                    measurementUnit = unit,
                    imageLoader = imageLoader,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp)
                )
            }

            state.viewMode == TrailViewMode.MAP && state.activeLocation != null -> {
                TrailRadarMap(
                    trails = state.filteredTrails,
                    origin = state.activeLocation,
                    onOpenTrailDetail = onOpenTrailDetail,
                    onToggleFullScreen = onExpandFullScreenMap,
                    initialSelectedTrail = state.selectedTrail,
                    measurementUnit = unit,
                    userLocation = state.lastKnownUserLocation,
                    onResolveUserLocation = onResolveUserLocation,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp + bottomInset)
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("trails_lazy_column"),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = 16.dp + bottomInset
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (state.usedSingletrackFallback) {
                        item(key = "fallback_notice") {
                            Text(
                                text = "Showing nearby mapped singletrack & unpaved bike paths within ${FormatUtils.formatRadiusLong(unit = unit)}.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }

                    items(
                        items = state.filteredTrails,
                        key = { it.osmKey }
                    ) { trail ->
                        TrailCard(
                            trail = trail,
                            isSelected = state.selectedTrail?.osmKey == trail.osmKey,
                            measurementUnit = unit,
                            onClick = { onOpenTrailDetail(trail) }
                        )
                    }

                    item(key = "bottom_spacer") { Spacer(modifier = Modifier.height(16.dp)) }
                }
            }
        }
    }
}
