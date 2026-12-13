package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.OfflineRegion

@Composable
internal fun SettingsOfflineStartupSection(
    loadOfflineByDefault: Boolean,
    offlineRegions: List<OfflineRegion>,
    defaultOfflineRegionId: String?,
    onToggleLoadOfflineByDefault: (Boolean) -> Unit,
    onSelectDefaultOfflineRegion: (OfflineRegion) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Text(text = "Offline Maps on Startup", style = MaterialTheme.typography.titleMedium)
        }

        val activeDefaultRegion = offlineRegions.firstOrNull {
            it.id == defaultOfflineRegionId
        } ?: offlineRegions.firstOrNull()

        SettingsPreferenceToggleRow(
            title = "Load downloaded offline maps by default",
            subtitle = when {
                loadOfflineByDefault && activeDefaultRegion != null ->
                    "Opens ${activeDefaultRegion.name} automatically when the app starts."
                loadOfflineByDefault ->
                    "Download an offline region to load it automatically on launch."
                else ->
                    "Uses online GPS trail scan when the app opens."
            },
            checked = loadOfflineByDefault,
            onCheckedChange = onToggleLoadOfflineByDefault,
            switchTestTag = "settings_offline_default_switch"
        )

        if (loadOfflineByDefault && offlineRegions.size > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Default Startup Region",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    offlineRegions.forEach { region ->
                        val isDefault = region.id == activeDefaultRegion?.id
                        FilterChip(
                            selected = isDefault,
                            onClick = { onSelectDefaultOfflineRegion(region) },
                            label = { Text(region.name) },
                            modifier = Modifier.testTag("settings_default_region_${region.id}")
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsCockpitStartupSection(
    openRecordingScreenOnStart: Boolean,
    onToggleOpenRecordingScreenOnStart: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.OpenInFull,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Text(text = "Ride Recording Screen", style = MaterialTheme.typography.titleMedium)
        }

        SettingsPreferenceToggleRow(
            title = "Open recording screen on ride start",
            subtitle = "Automatically displays full-screen elapsed time, distance, speed, heart rate, cadence, and elevation when a ride begins.",
            checked = openRecordingScreenOnStart,
            onCheckedChange = onToggleOpenRecordingScreenOnStart,
            switchTestTag = "settings_cockpit_auto_open_switch"
        )
    }
}

@Composable
internal fun SettingsAudioCuesSection(
    voiceCuesEnabled: Boolean,
    gpxFullVoiceNavigationEnabled: Boolean,
    onToggleVoiceCues: (Boolean) -> Unit,
    onToggleGpxFullVoiceNavigation: (Boolean) -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.testTag("settings_spoken_audio_cues_section")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Text(text = "Spoken Audio Cues", style = MaterialTheme.typography.titleMedium)
        }

        SettingsPreferenceToggleRow(
            title = "Voice alerts during rides & GPX nav",
            subtitle = "Speaks GPX off-route alerts and each completed mile or kilometer during live GPS rides.",
            checked = voiceCuesEnabled,
            onCheckedChange = onToggleVoiceCues,
            cardTestTag = "settings_voice_cues_card",
            switchTestTag = "settings_voice_cues_switch"
        )

        SettingsPreferenceToggleRow(
            title = "Full voice navigation (GPX)",
            subtitle = "Speaks turn-by-turn directions, switchback warnings, back-on-track cues, and route completion during GPX track navigation.",
            checked = gpxFullVoiceNavigationEnabled,
            onCheckedChange = onToggleGpxFullVoiceNavigation,
            cardTestTag = "settings_gpx_full_voice_nav_card",
            switchTestTag = "settings_gpx_full_voice_nav_switch"
        )
    }
}

@Composable
private fun SettingsPreferenceToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTestTag: String,
    cardTestTag: String? = null
) {
    val baseModifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(14.dp))
        .clickable { onCheckedChange(!checked) }
    val cardModifier = if (cardTestTag != null) baseModifier.testTag(cardTestTag) else baseModifier

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = cardModifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.testTag(switchTestTag)
            )
        }
    }
}
