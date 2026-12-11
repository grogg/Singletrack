package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedRidesScreen(
    archivedRides: List<RecordedRide>,
    measurementUnit: MeasurementUnit,
    canSyncHealthConnect: Boolean,
    syncingRideId: String?,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenRideDetail: (RecordedRide) -> Unit,
    onShareRideGpx: (RecordedRide) -> Unit,
    onSyncRide: (RecordedRide) -> Unit,
    onConnectHealthConnect: () -> Unit,
    onUnarchiveRide: (RecordedRide) -> Unit,
    onDeleteRide: (String) -> Unit,
    modifier: Modifier = Modifier,
    showBackNavigation: Boolean = true,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp
) {
    if (showBackNavigation) {
        BackHandler(onBack = onBack)
    }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filteredRides = remember(archivedRides, searchQuery) {
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) {
            archivedRides
        } else {
            archivedRides.filter { ride ->
                ride.title.contains(trimmed, ignoreCase = true) ||
                    ride.trailName?.contains(trimmed, ignoreCase = true) == true ||
                    ride.sensorName?.contains(trimmed, ignoreCase = true) == true ||
                    ride.hrSensorName?.contains(trimmed, ignoreCase = true) == true
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("archived_rides_screen")
    ) {
        TopAppBar(
            title = { Text("Archived Rides (${archivedRides.size})") },
            windowInsets = WindowInsets(top = topInset),
            navigationIcon = {
                if (showBackNavigation) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("archived_rides_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                }
            },
            actions = {
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("archived_rides_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = "Settings and preferences"
                    )
                }
            }
        )

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("archived_rides_list"),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 8.dp,
                bottom = 20.dp + bottomInset
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "archived_info") {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Archive,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "Archived rides stay hidden from the main Ride list while keeping their trail times in Logs. Tap restore on any ride to move it back.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (archivedRides.isEmpty()) {
                item(key = "archived_empty") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("archived_rides_empty_state")
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "No Archived Rides",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Archive any ride from the Ride tab or Ride Details to declutter your active list without losing its Logs history.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                item(key = "archived_search") {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search archived rides or trails…") },
                        singleLine = true,
                        leadingIcon = {
                            Icon(Icons.Filled.Search, contentDescription = null)
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.cd_search_clear)
                                    )
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("archived_rides_search_input")
                    )
                }

                if (filteredRides.isEmpty()) {
                    item(key = "archived_no_matches") {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("archived_rides_no_matches")
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "No archived rides match \"$searchQuery\".",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                TextButton(onClick = { searchQuery = "" }) {
                                    Text("Clear filter")
                                }
                            }
                        }
                    }
                } else {
                    items(items = filteredRides, key = { it.id }) { ride ->
                        RecordedRideCard(
                            ride = ride,
                            measurementUnit = measurementUnit,
                            isSyncing = syncingRideId == ride.id,
                            canSyncHealthConnect = canSyncHealthConnect,
                            onOpenDetail = { onOpenRideDetail(ride) },
                            onShareGpx = { onShareRideGpx(ride) },
                            onSync = {
                                if (canSyncHealthConnect) {
                                    onSyncRide(ride)
                                } else {
                                    onConnectHealthConnect()
                                }
                            },
                            onDelete = { onDeleteRide(ride.id) },
                            onArchive = { onUnarchiveRide(ride) }
                        )
                    }
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}
