package com.example

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.bluetooth.BleGattSessionBridge
import com.example.data.bluetooth.BleSensorKind
import com.example.data.bluetooth.BleWearableProbe
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBluetoothAdapter
import org.robolectric.shadows.ShadowBluetoothDevice

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BleSessionDeduplicationTest {

    @Test
    fun `wearable probe enforces cooldown across repeated calls until reset`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = bluetoothManager.adapter
        val shadowAdapter: ShadowBluetoothAdapter = shadowOf(adapter)
        shadowAdapter.setEnabled(true)

        val remoteDevice = adapter.getRemoteDevice("AA:BB:CC:DD:EE:FF")
        val shadowDevice: ShadowBluetoothDevice = shadowOf(remoteDevice)
        shadowDevice.setName("Fitbit Air")
        shadowDevice.setType(BluetoothDevice.DEVICE_TYPE_LE)

        val state = MutableStateFlow(
            BleSensorUiState(
                isBluetoothSupported = true,
                isBluetoothEnabled = true,
                hasBluetoothPermissions = true
            )
        )
        var probeStarts = 0
        val probe = BleWearableProbe(
            context = context,
            sensorState = state,
            bluetoothManagerProvider = { bluetoothManager },
            adapterProvider = { adapter },
            isProbeSessionActive = { false },
            startSingleGattProbe = { _, _, _ -> probeStarts++ },
            connectedWearablesProvider = { listOf(remoteDevice) }
        )

        probe.probeConnectedWearableForHr()
        probe.probeConnectedWearableForHr()
        probe.probeConnectedWearableForHr()
        assertEquals(1, probeStarts)
        assertEquals("Fitbit Air", state.value.connectedWearableName)

        probe.resetCooldown()
        probe.probeConnectedWearableForHr()
        assertEquals(2, probeStarts)
    }

    @Test
    fun `session bridge deduplicates connecting state and passive retries after error`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = bluetoothManager.adapter
        shadowOf(adapter).setEnabled(true)

        val state = MutableStateFlow(
            BleSensorUiState(
                isBluetoothSupported = true,
                isBluetoothEnabled = true,
                hasBluetoothPermissions = true
            )
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var preparedCount = 0
        val bridge = BleGattSessionBridge(
            context = context,
            scope = scope,
            sensorState = state,
            bluetoothManagerProvider = { bluetoothManager },
            adapterProvider = { adapter },
            hasRequiredPermissions = { true },
            refreshCapabilities = {},
            onStopChannel = {},
            onPrepareChannelConnect = { preparedCount++ },
            onStartWatchdog = {},
            onChannelDisconnected = { _, _, _ -> },
            onPacketReceived = { _, _, _ -> }
        )

        try {
            bridge.connectSensor(BleSensorKind.HR, "AA:BB:CC:DD:EE:FF", "Fitbit Air", forceRetry = false)
            assertEquals(BleConnectionStatus.CONNECTING, state.value.hrConnectionStatus)
            assertEquals(1, preparedCount)

            // Repeated call while already CONNECTING to same address must not cancel/reopen GATT
            bridge.connectSensor(BleSensorKind.HR, "AA:BB:CC:DD:EE:FF", "Fitbit Air", forceRetry = true)
            assertEquals(1, preparedCount)

            // Passive retry while in ERROR within cooldown is suppressed, explicit forceRetry proceeds
            state.value = state.value.copy(hrConnectionStatus = BleConnectionStatus.ERROR)
            bridge.connectSensor(BleSensorKind.HR, "AA:BB:CC:DD:EE:FF", "Fitbit Air", forceRetry = false)
            assertEquals(1, preparedCount)
            assertEquals(BleConnectionStatus.ERROR, state.value.hrConnectionStatus)

            bridge.connectSensor(BleSensorKind.HR, "AA:BB:CC:DD:EE:FF", "Fitbit Air", forceRetry = true)
            assertEquals(2, preparedCount)
            assertEquals(BleConnectionStatus.CONNECTING, state.value.hrConnectionStatus)
            assertTrue(bridge.isHrProbeInProgress())
        } finally {
            bridge.disconnectGatt(BleSensorKind.HR)
            scope.cancel()
        }
    }
}
