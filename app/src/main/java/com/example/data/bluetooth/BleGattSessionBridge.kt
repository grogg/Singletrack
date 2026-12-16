package com.example.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal enum class BleSensorKind { CSC, HR }

internal class BleGattSessionBridge(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sensorState: MutableStateFlow<BleSensorUiState>,
    private val bluetoothManagerProvider: () -> BluetoothManager?,
    private val adapterProvider: () -> BluetoothAdapter?,
    hasRequiredPermissions: () -> Boolean,
    private val refreshCapabilities: () -> Unit,
    onStopChannel: (BleSensorKind) -> Unit,
    private val onPrepareChannelConnect: (BleSensorKind) -> Unit,
    private val onStartWatchdog: (BleSensorKind) -> Unit,
    private val onChannelDisconnected: (BleSensorKind, Int, String) -> Unit,
    onPacketReceived: (BleSensorKind, UUID, ByteArray) -> Unit,
    private val onPairedAddressResolved: (BleSensorKind, String, String) -> Unit = { _, _, _ -> },
    private val onProbeHrConfirmed: (String, String) -> Unit = { _, _ -> }
) {
    private val cscSlot = BleChannelSlot()
    private val hrSlot = BleChannelSlot()
    @Volatile
    private var lastGattClosedAtMillis: Long = 0L
    @Volatile
    private var hrProbeInProgress: Boolean = false

    private val cachedDevices = ConcurrentHashMap<String, BluetoothDevice>()
    private val verifiedHrAddresses = ConcurrentHashMap.newKeySet<String>()
    private val bondingCoordinator = BleBondingCoordinator(context)

    private val scanCoordinator = BleScanCoordinator(
        context = context,
        scope = scope,
        sensorState = sensorState,
        bluetoothManagerProvider = bluetoothManagerProvider,
        adapterProvider = adapterProvider,
        hasRequiredPermissions = hasRequiredPermissions,
        refreshCapabilities = refreshCapabilities,
        onStopChannel = onStopChannel,
        onDeviceCached = { addr, dev -> cachedDevices[addr] = dev },
        onVerifiedHrAddress = { addr -> verifiedHrAddresses.add(addr) },
        isVerifiedHrAddress = { addr -> verifiedHrAddresses.contains(addr) },
        verifiedHrAddressesSnapshot = { verifiedHrAddresses.toSet() }
    )

    private val callbackFactory = BleGattChannelCallbackFactory(
        context = context,
        scope = scope,
        bondingCoordinator = bondingCoordinator,
        getActiveGatt = { slot(it).activeGatt },
        setActiveGatt = { kind, gatt -> slot(kind).activeGatt = gatt },
        isCurrentGen = { kind, gen -> slot(kind).isCurrentGen(gen) },
        getChannelStatus = ::getChannelStatus,
        cancelConnectTimeout = { slot(it).cancelTimeout() },
        setConnectJob = { kind, job -> slot(kind).connectJob = job },
        markVerifiedHrAddress = { address -> verifiedHrAddresses.add(address) },
        markChannelConnected = ::markChannelConnected,
        updateConnectionState = ::updateConnectionState,
        onHandshakeFailure = ::handleHandshakeFailure,
        onFallbackHrScan = { name, failedAddr, gen ->
            launchHrFallbackScanAndConnect(name, failedAddress = failedAddr, gen = gen)
        },
        onChannelDisconnected = onChannelDisconnected,
        onPacketReceived = onPacketReceived,
        onProbeHrConfirmed = { resolvedName, resolvedAddr ->
            hrProbeInProgress = false
            onProbeHrConfirmed(resolvedName, resolvedAddr)
        },
        onProbeMissingHr = ::handleProbeMissingHr
    )

    private fun slot(kind: BleSensorKind): BleChannelSlot = when (kind) {
        BleSensorKind.CSC -> cscSlot
        BleSensorKind.HR -> hrSlot
    }

    fun isHrProbeInProgress(): Boolean =
        hrProbeInProgress || hrSlot.connectJob?.isActive == true || hrSlot.activeGatt != null

    fun startScan(kind: BleSensorKind, serviceUuid: UUID, scanLabel: String, scanningMessage: String) {
        scanCoordinator.startScan(kind, serviceUuid, scanLabel, scanningMessage)
    }

    fun stopActiveScan(onlyKind: BleSensorKind? = null): Boolean = scanCoordinator.stopActiveScan(onlyKind)

    @SuppressLint("MissingPermission")
    fun probeConnectedWearable(device: BluetoothDevice, address: String, name: String) {
        val adapter = adapterProvider() ?: return
        if (!adapter.isEnabled || !BleGattSupport.hasConnectPermission(context)) return
        if (sensorState.value.pairedHrSensor != null || getChannelStatus(BleSensorKind.HR) != BleConnectionStatus.DISCONNECTED) return
        if (isHrProbeInProgress()) return

        cachedDevices[address] = device
        val gen = hrSlot.nextGen()
        hrProbeInProgress = true
        hrSlot.activeAddress = address

        hrSlot.connectJob = scope.launch {
            val remainingSettle = remainingGattSettleDelay(stoppedScan = false, hadOpenGatt = false)
            if (remainingSettle > 0L) delay(remainingSettle)
            if (!hrSlot.isCurrentGen(gen)) return@launch

            val callback = callbackFactory.create(
                kind = BleSensorKind.HR,
                address = address,
                name = name,
                attempt = 0,
                allowFallbackScan = false,
                gen = gen,
                isProbe = true
            )
            val gatt = runCatching {
                BleGattSupport.connectGattCompat(context = context, device = device, callback = callback)
            }.getOrNull()
            if (gatt == null) {
                handleProbeMissingHr(name, gen)
                return@launch
            }

            hrSlot.activeGatt = gatt
            onStartWatchdog(BleSensorKind.HR)

            hrSlot.connectTimeoutJob = scope.launch {
                delay(PROBE_TIMEOUT_MS)
                if (!hrSlot.isCurrentGen(gen) || !hrProbeInProgress || hrSlot.activeGatt !== gatt) return@launch
                hrSlot.activeGatt = null
                lastGattClosedAtMillis = System.currentTimeMillis()
                BleGattSupport.disconnectAndClose(context, gatt)
                handleProbeMissingHr(name, gen)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun connectSensor(kind: BleSensorKind, address: String, name: String, forceRetry: Boolean = true) {
        refreshCapabilities()
        val adapter = adapterProvider() ?: return
        if (!adapter.isEnabled || !BleGattSupport.hasConnectPermission(context)) {
            val message = if (!adapter.isEnabled) {
                "Enable Bluetooth to connect $name"
            } else {
                "Grant Bluetooth permission to connect $name"
            }
            updateConnectionState(kind, BleConnectionStatus.DISCONNECTED, message)
            return
        }

        val ch = slot(kind)
        val currentStatus = getChannelStatus(kind)
        val hasInFlightWork = ch.activeGatt != null || ch.connectJob?.isActive == true
        if (currentStatus == BleConnectionStatus.CONNECTED && ch.activeGatt != null &&
            (ch.activeAddress == null || ch.activeAddress == address)
        ) {
            return
        }
        if (currentStatus == BleConnectionStatus.CONNECTING && ch.activeAddress == address && hasInFlightWork) {
            return
        }
        val now = System.currentTimeMillis()
        if (!forceRetry &&
            currentStatus == BleConnectionStatus.ERROR &&
            ch.activeAddress == address &&
            (now - ch.lastAttemptAtMillis) < PASSIVE_RETRY_COOLDOWN_MS
        ) {
            return
        }

        if (kind == BleSensorKind.HR) hrProbeInProgress = false
        ch.lastAttemptAtMillis = now
        ch.activeAddress = address

        val gen = ch.nextGen()
        ch.cancelAllJobs()
        val stoppedScan = stopActiveScan(kind)
        val hadOpenGatt = ch.activeGatt != null
        disconnectGatt(kind, cancelConnect = false)
        onPrepareChannelConnect(kind)
        updateConnectionState(kind, BleConnectionStatus.CONNECTING, "Connecting to $name…")

        ch.connectJob = scope.launch {
            val remainingSettle = remainingGattSettleDelay(stoppedScan = stoppedScan, hadOpenGatt = hadOpenGatt)
            if (remainingSettle > 0L) delay(remainingSettle)
            attemptConnect(kind, address, name, attempt = 0, allowFallbackScan = (kind == BleSensorKind.HR), gen = gen)
        }
    }

    fun disconnectGatt(kind: BleSensorKind, cancelConnect: Boolean = true) {
        val ch = slot(kind)
        if (cancelConnect) {
            if (kind == BleSensorKind.HR) hrProbeInProgress = false
            ch.activeAddress = null
            ch.nextGen()
            ch.cancelAllJobs()
        } else {
            ch.cancelTimeout()
        }
        val gatt = ch.activeGatt
        ch.activeGatt = null
        if (gatt != null) {
            lastGattClosedAtMillis = System.currentTimeMillis()
        }
        BleGattSupport.disconnectAndClose(context, gatt)
    }

    private fun handleProbeMissingHr(name: String, gen: Int) {
        if (!hrSlot.isCurrentGen(gen)) return
        hrProbeInProgress = false
        hrSlot.cancelTimeout()
        hrSlot.activeAddress = null
        sensorState.update { current ->
            if (current.pairedHrSensor != null) {
                current
            } else {
                current.copy(
                    hrConnectionStatus = BleConnectionStatus.DISCONNECTED,
                    connectedWearableName = name,
                    connectedWearableNeedsHrBroadcast = true
                )
            }
        }
    }

    private fun remainingGattSettleDelay(stoppedScan: Boolean, hadOpenGatt: Boolean): Long {
        val now = System.currentTimeMillis()
        val sinceStop = now - scanCoordinator.lastScanStoppedAtMillis
        val sinceClose = now - lastGattClosedAtMillis
        return maxOf(
            if (stoppedScan || hadOpenGatt) GATT_SETTLE_DELAY_MS else 0L,
            if (sinceStop in 0..GATT_SETTLE_DELAY_MS) GATT_SETTLE_DELAY_MS - sinceStop else 0L,
            if (sinceClose in 0..GATT_SETTLE_DELAY_MS) GATT_SETTLE_DELAY_MS - sinceClose else 0L
        )
    }

    @SuppressLint("MissingPermission")
    private fun attemptConnect(
        kind: BleSensorKind,
        address: String,
        name: String,
        attempt: Int,
        allowFallbackScan: Boolean,
        gen: Int
    ) {
        val ch = slot(kind)
        if (!ch.isCurrentGen(gen)) return
        val adapter = adapterProvider() ?: return
        if (!adapter.isEnabled || !BleGattSupport.hasConnectPermission(context)) {
            updateConnectionState(kind, BleConnectionStatus.DISCONNECTED, "Bluetooth unavailable for $name.")
            return
        }

        val device = resolveBluetoothDevice(adapter, address)
        if (device == null) {
            if (kind == BleSensorKind.HR && allowFallbackScan) {
                launchHrFallbackScanAndConnect(name, failedAddress = null, gen = gen)
            } else {
                val invalidMsg = if (kind == BleSensorKind.CSC) "Saved sensor address is invalid." else "Saved HR sensor address is invalid."
                updateConnectionState(kind, BleConnectionStatus.ERROR, invalidMsg)
            }
            return
        }

        ch.activeAddress = address
        val statusMsg = if (attempt == 0) "Connecting to $name…" else "Retrying $name…"
        updateConnectionState(kind, BleConnectionStatus.CONNECTING, statusMsg)

        val useAutoConnect = attempt > 0 && (
            device.bondState == BluetoothDevice.BOND_BONDED ||
                device.type == BluetoothDevice.DEVICE_TYPE_DUAL
            )
        val transport = if (attempt > 0 && device.type == BluetoothDevice.DEVICE_TYPE_DUAL) {
            BluetoothDevice.TRANSPORT_AUTO
        } else {
            BluetoothDevice.TRANSPORT_LE
        }

        val callback = callbackFactory.create(kind, address, name, attempt, allowFallbackScan, gen)
        val gatt = try {
            BleGattSupport.connectGattCompat(
                context = context,
                device = device,
                callback = callback,
                autoConnect = useAutoConnect,
                transport = transport
            )
        } catch (_: SecurityException) {
            updateConnectionState(kind, BleConnectionStatus.ERROR, "Bluetooth Connect permission required.")
            return
        }

        if (gatt == null) {
            handleHandshakeFailure(kind, address, name, attempt, allowFallbackScan, 133, gen)
            return
        }

        ch.activeGatt = gatt
        onStartWatchdog(kind)
        scheduleConnectTimeout(kind, gatt, address, name, attempt, allowFallbackScan, gen)
    }

    @SuppressLint("MissingPermission")
    private fun resolveBluetoothDevice(adapter: BluetoothAdapter, address: String): BluetoothDevice? {
        cachedDevices[address]?.let { return it }
        val connected = runCatching {
            bluetoothManagerProvider()?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrDefault(emptyList()).firstOrNull { it.address == address }
        if (connected != null) {
            cachedDevices[address] = connected
            return connected
        }
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }
            .getOrDefault(emptySet())
            .firstOrNull { it.address == address }
        if (bonded != null) {
            cachedDevices[address] = bonded
            return bonded
        }
        return runCatching { adapter.getRemoteDevice(address) }.getOrNull()
    }

    private fun scheduleConnectTimeout(
        kind: BleSensorKind,
        gatt: BluetoothGatt,
        address: String,
        name: String,
        attempt: Int,
        allowFallbackScan: Boolean,
        gen: Int
    ) {
        val ch = slot(kind)
        ch.cancelTimeout()
        val timeoutMs = if (kind == BleSensorKind.HR) HR_CONNECT_TIMEOUT_MS else CSC_CONNECT_TIMEOUT_MS
        ch.connectTimeoutJob = scope.launch {
            delay(timeoutMs)
            if (!ch.isCurrentGen(gen)) return@launch
            if (ch.activeGatt !== gatt || getChannelStatus(kind) == BleConnectionStatus.CONNECTED) return@launch
            ch.activeGatt = null
            lastGattClosedAtMillis = System.currentTimeMillis()
            BleGattSupport.disconnectAndClose(context, gatt)
            handleHandshakeFailure(kind, address, name, attempt, allowFallbackScan, 133, gen)
        }
    }

    private fun handleHandshakeFailure(
        kind: BleSensorKind,
        address: String,
        name: String,
        attempt: Int,
        allowFallbackScan: Boolean,
        status: Int,
        gen: Int
    ) {
        val ch = slot(kind)
        if (!ch.isCurrentGen(gen)) return
        if (attempt < MAX_CONNECT_RETRIES && BleGattSupport.shouldRetryGattStatus(status)) {
            ch.connectJob = scope.launch {
                delay(RETRY_DELAY_MS)
                if (!ch.isCurrentGen(gen)) return@launch
                attemptConnect(kind, address, name, attempt + 1, allowFallbackScan, gen)
            }
            return
        }
        if (kind == BleSensorKind.HR && allowFallbackScan) {
            launchHrFallbackScanAndConnect(name, failedAddress = address, gen = gen)
            return
        }
        val label = if (kind == BleSensorKind.CSC) "Sensor" else "HR sensor"
        onChannelDisconnected(kind, status, label)
    }

    @SuppressLint("MissingPermission")
    private fun launchHrFallbackScanAndConnect(name: String, failedAddress: String?, gen: Int) {
        if (!hrSlot.isCurrentGen(gen)) return
        hrSlot.connectJob = scope.launch {
            updateConnectionState(
                BleSensorKind.HR,
                BleConnectionStatus.CONNECTING,
                "Searching for live Heart Rate broadcast from $name…"
            )
            delay(GATT_SETTLE_DELAY_MS)
            if (!hrSlot.isCurrentGen(gen)) return@launch

            val found = BleHrFallbackScanner.findLiveHrScanResult(
                context = context,
                adapter = adapterProvider(),
                targetName = name,
                excludedAddress = failedAddress
            )
            if (!hrSlot.isCurrentGen(gen)) return@launch

            val foundDevice = found?.device
            val foundAddress = foundDevice?.address
            if (foundDevice == null || foundAddress == null) {
                updateConnectionState(
                    BleSensorKind.HR,
                    BleConnectionStatus.ERROR,
                    "Could not reach Heart Rate service on $name. Confirm 'Share heart rate' is enabled and active, then Scan again."
                )
                return@launch
            }

            cachedDevices[foundAddress] = foundDevice
            verifiedHrAddresses.add(foundAddress)
            val resolvedName = BleGattSupport.resolveScanDeviceName(
                context = context,
                result = found,
                device = foundDevice,
                address = foundAddress,
                fallbackPrefix = name
            )
            val finalName = if (resolvedName.startsWith("HR Monitor (") || resolvedName.isBlank()) name else resolvedName
            onPairedAddressResolved(BleSensorKind.HR, finalName, foundAddress)
            delay(GATT_SETTLE_DELAY_MS)
            attemptConnect(BleSensorKind.HR, foundAddress, finalName, attempt = 0, allowFallbackScan = false, gen = gen)
        }
    }

    private fun markChannelConnected(kind: BleSensorKind, fallbackName: String) {
        val sensorName = when (kind) {
            BleSensorKind.CSC -> sensorState.value.pairedSensor?.name ?: fallbackName
            BleSensorKind.HR -> sensorState.value.pairedHrSensor?.name ?: fallbackName
        }
        updateConnectionState(kind, BleConnectionStatus.CONNECTED, "Connected to $sensorName")
    }

    private fun getChannelStatus(kind: BleSensorKind): BleConnectionStatus = when (kind) {
        BleSensorKind.CSC -> sensorState.value.connectionStatus
        BleSensorKind.HR -> sensorState.value.hrConnectionStatus
    }

    private fun updateConnectionState(kind: BleSensorKind, status: BleConnectionStatus, message: String) {
        sensorState.update { current ->
            when (kind) {
                BleSensorKind.CSC -> current.copy(connectionStatus = status, statusMessage = message)
                BleSensorKind.HR -> current.copy(hrConnectionStatus = status, hrStatusMessage = message)
            }
        }
    }

    private companion object {
        const val GATT_SETTLE_DELAY_MS = 250L
        const val RETRY_DELAY_MS = 450L
        const val PROBE_TIMEOUT_MS = 4_500L
        const val HR_CONNECT_TIMEOUT_MS = 8_000L
        const val CSC_CONNECT_TIMEOUT_MS = 10_000L
        const val PASSIVE_RETRY_COOLDOWN_MS = 120_000L
        const val MAX_CONNECT_RETRIES = 1
    }
}
