package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import com.example.data.repository.TrailLogAggregator
import com.example.domain.model.CompletedTrailLog
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.domain.model.TrailLogSortOrder
import com.example.ui.components.FormatUtils

@Composable
fun LogsScreen(
    trailLogs: List<CompletedTrailLog>,
    savedRideCount: Int,
    measurementUnit: MeasurementUnit,
    onOpenSettings: () -> Unit,
    onOpenRideDetail: (RecordedRide) -> Unit,
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sortOrder by rememberSaveable { mutableStateOf(TrailLogSortOrder.RECENT) }
    var expandedTrailKeys by rememberSaveable { mutableStateOf(emptyList<String>()) }

    val visibleLogs = remember(trailLogs, searchQuery, sortOrder) {
        TrailLogAggregator.filterAndSort(trailLogs, searchQuery, sortOrder)
    }
    val totalLoggedTrailRides = remember(trailLogs) {
        trailLogs.sumOf { it.totalRides }
    }
    val totalLoggedDistanceMiles = remember(trailLogs) {
        trailLogs.sumOf { it.totalDistanceMiles }
    }
    val unmatchedSavedRides = (savedRideCount - totalLoggedTrailRides).coerceAtLeast(0)

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("logs_screen_list"),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = 20.dp + topInset,
            bottom = 20.dp + bottomInset
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "header") {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Trail Logs",
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("logs_screen_title")
                    )
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("logs_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Settings and preferences"
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Best ridden times and recorded attempts across active and archived rides.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (trailLogs.isEmpty()) {
            item(key = "empty_logs") {
                LogsEmptyCard(unmatchedSavedRides = unmatchedSavedRides)
            }
        } else {
            item(key = "summary_banner") {
                LogsSummaryBanner(
                    completedTrailCount = trailLogs.size,
                    totalTrailRides = totalLoggedTrailRides,
                    totalDistanceText = FormatUtils.formatDistance(totalLoggedDistanceMiles, measurementUnit)
                )
            }

            item(key = "search_and_sort") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Filter completed trails…") },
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
                            .testTag("logs_search_input")
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TrailLogSortOrder.entries.forEach { order ->
                            FilterChip(
                                selected = sortOrder == order,
                                onClick = { sortOrder = order },
                                label = { Text(order.label) },
                                modifier = Modifier.testTag("logs_sort_${order.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            if (visibleLogs.isEmpty()) {
                item(key = "empty_search") {
                    LogsNoMatchesCard(
                        searchQuery = searchQuery,
                        onClearSearch = { searchQuery = "" }
                    )
                }
            } else {
                items(items = visibleLogs, key = { it.trailKey }) { log ->
                    val expanded = log.trailKey in expandedTrailKeys
                    CompletedTrailLogCard(
                        log = log,
                        expanded = expanded,
                        measurementUnit = measurementUnit,
                        onToggleExpand = {
                            expandedTrailKeys = if (expanded) {
                                expandedTrailKeys - log.trailKey
                            } else {
                                expandedTrailKeys + log.trailKey
                            }
                        },
                        onOpenRideDetail = onOpenRideDetail
                    )
                }
            }
        }
    }
}
