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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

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
    private val onChannelDisconnected: (BleSensorKind, Int, Int, String) -> Unit,
    onPacketReceived: (BleSensorKind, UUID, ByteArray) -> Unit,
    private val onPairedAddressResolved: (BleSensorKind, String, String) -> Unit = { _, _, _ -> },
    private val lastExternalGattClosedAtProvider: () -> Long = { 0L }
) {
    @Volatile
    private var activeCscGatt: BluetoothGatt? = null
    @Volatile
    private var activeHrGatt: BluetoothGatt? = null
    @Volatile
    private var lastGattClosedAtMillis: Long = 0L
    private var cscConnectJob: Job? = null
    private var hrConnectJob: Job? = null
    private var cscConnectTimeoutJob: Job? = null
    private var hrConnectTimeoutJob: Job? = null
    private val cscConnectGen = AtomicInteger(0)
    private val hrConnectGen = AtomicInteger(0)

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
        getActiveGatt = ::getActiveGatt,
        setActiveGatt = ::setActiveGatt,
        isCurrentGen = ::isCurrentGen,
        getChannelStatus = ::getChannelStatus,
        cancelConnectTimeout = { kind ->
            getConnectTimeoutJob(kind)?.cancel()
            setConnectTimeoutJob(kind, null)
        },
        setConnectJob = ::setConnectJob,
        markVerifiedHrAddress = { address -> verifiedHrAddresses.add(address) },
        markChannelConnected = ::markChannelConnected,
        updateConnectionState = ::updateConnectionState,
        onHandshakeFailure = ::handleHandshakeFailure,
        onFallbackHrScan = { name, failedAddr, gen ->
            launchHrFallbackScanAndConnect(name, failedAddress = failedAddr, gen = gen)
        },
        onChannelDisconnected = onChannelDisconnected,
        onPacketReceived = onPacketReceived
    )

    fun startScan(kind: BleSensorKind, serviceUuid: UUID, scanLabel: String, scanningMessage: String) {
        scanCoordinator.startScan(kind, serviceUuid, scanLabel, scanningMessage)
    }

    fun stopActiveScan(onlyKind: BleSensorKind? = null): Boolean = scanCoordinator.stopActiveScan(onlyKind)

    @SuppressLint("MissingPermission")
    fun connectSensor(kind: BleSensorKind, address: String, name: String) {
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

        if (getChannelStatus(kind) == BleConnectionStatus.CONNECTED && getActiveGatt(kind) != null) {
            return
        }

        val gen = nextConnectGen(kind)
        cancelConnectJobs(kind)
        val stoppedScan = stopActiveScan(kind)
        val hadOpenGatt = getActiveGatt(kind) != null
        disconnectGatt(kind, cancelConnect = false)
        onPrepareChannelConnect(kind)
        updateConnectionState(kind, BleConnectionStatus.CONNECTING, "Connecting to $name…")

        val job = scope.launch {
            val now = System.currentTimeMillis()
            val sinceStop = now - scanCoordinator.lastScanStoppedAtMillis
            val sinceClose = now - maxOf(lastGattClosedAtMillis, lastExternalGattClosedAtProvider())
            val remainingSettle = maxOf(
                if (stoppedScan || hadOpenGatt) GATT_SETTLE_DELAY_MS else 0L,
                if (sinceStop in 0..GATT_SETTLE_DELAY_MS) GATT_SETTLE_DELAY_MS - sinceStop else 0L,
                if (sinceClose in 0..GATT_SETTLE_DELAY_MS) GATT_SETTLE_DELAY_MS - sinceClose else 0L
            )
            if (remainingSettle > 0L) {
                delay(remainingSettle)
            }
            attemptConnect(kind, address, name, attempt = 0, allowFallbackScan = (kind == BleSensorKind.HR), gen = gen)
        }
        setConnectJob(kind, job)
    }

    fun disconnectGatt(kind: BleSensorKind, cancelConnect: Boolean = true) {
        if (cancelConnect) {
            nextConnectGen(kind)
            cancelConnectJobs(kind)
        } else {
            getConnectTimeoutJob(kind)?.cancel()
            setConnectTimeoutJob(kind, null)
        }
        val gatt = getActiveGatt(kind)
        setActiveGatt(kind, null)
        if (gatt != null) {
            lastGattClosedAtMillis = System.currentTimeMillis()
        }
        BleGattSupport.disconnectAndClose(context, gatt)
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
        if (!isCurrentGen(kind, gen)) return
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
            handleHandshakeFailure(kind, address, name, attempt, allowFallbackScan, 133, BluetoothProfile.STATE_DISCONNECTED, gen)
            return
        }

        setActiveGatt(kind, gatt)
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
        getConnectTimeoutJob(kind)?.cancel()
        val timeoutMs = if (kind == BleSensorKind.HR) HR_CONNECT_TIMEOUT_MS else CSC_CONNECT_TIMEOUT_MS
        val timeoutJob = scope.launch {
            delay(timeoutMs)
            if (!isCurrentGen(kind, gen)) return@launch
            if (getActiveGatt(kind) !== gatt || getChannelStatus(kind) == BleConnectionStatus.CONNECTED) return@launch
            setActiveGatt(kind, null)
            BleGattSupport.disconnectAndClose(context, gatt)
            handleHandshakeFailure(kind, address, name, attempt, allowFallbackScan, 133, BluetoothProfile.STATE_DISCONNECTED, gen)
        }
        setConnectTimeoutJob(kind, timeoutJob)
    }

    private fun handleHandshakeFailure(
        kind: BleSensorKind,
        address: String,
        name: String,
        attempt: Int,
        allowFallbackScan: Boolean,
        status: Int,
        newState: Int,
        gen: Int
    ) {
        if (!isCurrentGen(kind, gen)) return
        if (attempt < MAX_CONNECT_RETRIES && BleGattSupport.shouldRetryGattStatus(status)) {
            val retryJob = scope.launch {
                delay(RETRY_DELAY_MS)
                if (!isCurrentGen(kind, gen)) return@launch
                attemptConnect(kind, address, name, attempt + 1, allowFallbackScan, gen)
            }
            setConnectJob(kind, retryJob)
            return
        }
        if (kind == BleSensorKind.HR && allowFallbackScan) {
            launchHrFallbackScanAndConnect(name, failedAddress = null, gen = gen)
            return
        }
        val label = if (kind == BleSensorKind.CSC) "Sensor" else "HR sensor"
        onChannelDisconnected(kind, status, newState, label)
    }

    @SuppressLint("MissingPermission")
    private fun launchHrFallbackScanAndConnect(name: String, failedAddress: String?, gen: Int) {
        if (!isCurrentGen(BleSensorKind.HR, gen)) return
        val job = scope.launch {
            updateConnectionState(
                BleSensorKind.HR,
                BleConnectionStatus.CONNECTING,
                "Searching for live Heart Rate broadcast from $name…"
            )
            delay(GATT_SETTLE_DELAY_MS)
            if (!isCurrentGen(BleSensorKind.HR, gen)) return@launch

            val found = BleHrFallbackScanner.findLiveHrScanResult(
                context = context,
                adapter = adapterProvider(),
                targetName = name,
                excludedAddress = failedAddress
            )
            if (!isCurrentGen(BleSensorKind.HR, gen)) return@launch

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
        setConnectJob(BleSensorKind.HR, job)
    }

    private fun markChannelConnected(kind: BleSensorKind, fallbackName: String) {
        val sensorName = when (kind) {
            BleSensorKind.CSC -> sensorState.value.pairedSensor?.name ?: fallbackName
            BleSensorKind.HR -> sensorState.value.pairedHrSensor?.name ?: fallbackName
        }
        updateConnectionState(kind, BleConnectionStatus.CONNECTED, "Connected to $sensorName")
    }

    private fun getActiveGatt(kind: BleSensorKind): BluetoothGatt? = when (kind) {
        BleSensorKind.CSC -> activeCscGatt
        BleSensorKind.HR -> activeHrGatt
    }

    private fun setActiveGatt(kind: BleSensorKind, gatt: BluetoothGatt?) {
        when (kind) {
            BleSensorKind.CSC -> activeCscGatt = gatt
            BleSensorKind.HR -> activeHrGatt = gatt
        }
    }

    private fun getChannelStatus(kind: BleSensorKind): BleConnectionStatus = when (kind) {
        BleSensorKind.CSC -> sensorState.value.connectionStatus
        BleSensorKind.HR -> sensorState.value.hrConnectionStatus
    }

    private fun nextConnectGen(kind: BleSensorKind): Int = when (kind) {
        BleSensorKind.CSC -> cscConnectGen.incrementAndGet()
        BleSensorKind.HR -> hrConnectGen.incrementAndGet()
    }

    private fun isCurrentGen(kind: BleSensorKind, gen: Int): Boolean = when (kind) {
        BleSensorKind.CSC -> cscConnectGen.get() == gen
        BleSensorKind.HR -> hrConnectGen.get() == gen
    }

    private fun setConnectJob(kind: BleSensorKind, job: Job?) {
        when (kind) {
            BleSensorKind.CSC -> cscConnectJob = job
            BleSensorKind.HR -> hrConnectJob = job
        }
    }

    private fun getConnectTimeoutJob(kind: BleSensorKind): Job? = when (kind) {
        BleSensorKind.CSC -> cscConnectTimeoutJob
        BleSensorKind.HR -> hrConnectTimeoutJob
    }

    private fun setConnectTimeoutJob(kind: BleSensorKind, job: Job?) {
        when (kind) {
            BleSensorKind.CSC -> cscConnectTimeoutJob = job
            BleSensorKind.HR -> hrConnectTimeoutJob = job
        }
    }

    private fun cancelConnectJobs(kind: BleSensorKind) {
        when (kind) {
            BleSensorKind.CSC -> {
                cscConnectJob?.cancel(); cscConnectJob = null
                cscConnectTimeoutJob?.cancel(); cscConnectTimeoutJob = null
            }
            BleSensorKind.HR -> {
                hrConnectJob?.cancel(); hrConnectJob = null
                hrConnectTimeoutJob?.cancel(); hrConnectTimeoutJob = null
            }
        }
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
        const val HR_CONNECT_TIMEOUT_MS = 8_000L
        const val CSC_CONNECT_TIMEOUT_MS = 10_000L
        const val MAX_CONNECT_RETRIES = 1
    }
}
