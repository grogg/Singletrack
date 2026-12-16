package com.example.ui.components

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.DiscoveredBleSensor

@Composable
internal fun BleStatusBadge(status: BleConnectionStatus) {
    val label = when (status) {
        BleConnectionStatus.CONNECTED -> "Connected"
        BleConnectionStatus.CONNECTING -> "Connecting…"
        BleConnectionStatus.DISCONNECTED -> "Disconnected"
        BleConnectionStatus.ERROR -> "Error"
    }
    val connected = status == BleConnectionStatus.CONNECTED
    Surface(
        shape = RoundedCornerShape(50),
        color = if (connected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
internal fun DiscoveredSensorsList(
    header: String,
    sensors: List<DiscoveredBleSensor>,
    tagPrefix: String,
    onPair: (DiscoveredBleSensor) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = header, style = MaterialTheme.typography.labelLarge)
        sensors.forEach { sensor ->
            val signalLabel = when (sensor.rssi) {
                0 -> "Connected on phone"
                -1 -> "Paired on phone"
                else -> "${sensor.rssi} dBm"
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = sensor.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "${sensor.address} • $signalLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onPair(sensor) },
                        modifier = Modifier.testTag("$tagPrefix${sensor.address}")
                    ) { Text("Pair") }
                }
            }
        }
    }
}

@Composable
internal fun BluetoothDeviceIdentityNoteCard(localBluetoothName: String) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bluetooth_mdl_name_notice_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Phone Bluetooth Name: \"$localBluetoothName\"",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Text(
                text = "Fitbit / Google Health identifies this phone using Android's system Bluetooth name (set by an ID/Wallet app). Android blocks third-party apps from changing it automatically—rename your device to \"Singletrack MTB\" in system Bluetooth settings if desired.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("open_bluetooth_settings_button")
            ) {
                Text("Open Bluetooth Settings")
            }
        }
    }
}
