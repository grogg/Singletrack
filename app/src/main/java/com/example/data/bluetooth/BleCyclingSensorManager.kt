package com.example.data.bluetooth

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.DiscoveredBleSensor
import com.example.domain.model.PairedBleSensor
import com.example.domain.model.PairedHrSensor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

class BleCyclingSensorManager(private val context: Context) {

    private val preferences = BleSensorPreferences(context)
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _sensorState = MutableStateFlow(buildInitialState())
    val sensorState: StateFlow<BleSensorUiState> = _sensorState.asStateFlow()

    private val _readings = MutableSharedFlow<CscSensorReading>(extraBufferCapacity = 32)
    val readings: SharedFlow<CscSensorReading> = _readings.asSharedFlow()

    private val _hrReadings = MutableSharedFlow<HrSensorReading>(extraBufferCapacity = 32)
    val hrReadings: SharedFlow<HrSensorReading> = _hrReadings.asSharedFlow()

    private var cscWatchdogJob: Job? = null
    private var hrWatchdogJob: Job? = null
    private val parserLock = Any()
    private var parserState = CscParserState()

    @Volatile
    private var lastWheelPacketAtMillis: Long = 0L

    @Volatile
    private var lastCrankPacketAtMillis: Long = 0L

    @Volatile
    private var lastHrPacketAtMillis: Long = 0L

    private val sessionBridge = BleGattSessionBridge(
        context = context,
        scope = scope,
        sensorState = _sensorState,
        bluetoothManagerProvider = { bluetoothManager },
        adapterProvider = { bluetoothAdapter },
        hasRequiredPermissions = ::hasRequiredPermissions,
        refreshCapabilities = ::refreshCapabilities,
        onStopChannel = { kind ->
            if (kind == BleSensorKind.CSC) stopScan() else stopHrScan()
        },
        onPrepareChannelConnect = { kind ->
            if (kind == BleSensorKind.CSC) synchronized(parserLock) { parserState = CscParserState() }
        },
        onStartWatchdog = ::startStaleWatchdog,
        onChannelDisconnected = ::onChannelDisconnected,
        onPacketReceived = ::dispatchPacket,
        onPairedAddressResolved = ::handleResolvedSensorAddress,
        lastExternalGattClosedAtProvider = { wearableProbe.lastClosedAtMillis }
    )

    private val wearableProbe = BleWearableProbe(
        context = context,
        scope = scope,
        sensorState = _sensorState,
        bluetoothManagerProvider = { bluetoothManager },
        adapterProvider = { bluetoothAdapter }
    )

    fun probeConnectedWearableHr() {
        wearableProbe.probeConnectedWearableForHr(::pairAndConnectHr)
    }

    private fun isBleSupported(): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&
            bluetoothAdapter != null

    private fun buildInitialState(): BleSensorUiState = BleSensorUiState(
        isBluetoothSupported = isBleSupported(),
        isBluetoothEnabled = bluetoothAdapter?.isEnabled == true,
        hasBluetoothPermissions = hasRequiredPermissions(),
        pairedSensor = preferences.loadPairedCscSensor(),
        pairedHrSensor = preferences.loadPairedHrSensor()
    )

    fun hasRequiredPermissions(): Boolean = requiredPermissions().all { perm ->
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun refreshCapabilities() {
        _sensorState.update {
            it.copy(
                isBluetoothSupported = isBleSupported(),
                isBluetoothEnabled = bluetoothAdapter?.isEnabled == true,
                hasBluetoothPermissions = hasRequiredPermissions()
            )
        }
    }

    fun startScan() {
        sessionBridge.startScan(
            kind = BleSensorKind.CSC,
            serviceUuid = CSC_SERVICE_UUID,
            scanLabel = "sensors",
            scanningMessage = "Scanning for Bluetooth Speed & Cadence (CSC) sensors…"
        )
    }

    fun stopScan() {
        val wasScanning = _sensorState.value.isScanning
        sessionBridge.stopActiveScan(BleSensorKind.CSC)
        if (!wasScanning) return
        _sensorState.update { current ->
            val msg = if (current.discoveredSensors.isEmpty() && current.connectionStatus == BleConnectionStatus.DISCONNECTED) {
                "No CSC speed or cadence sensors found. Wake your sensor by spinning the wheel or crank."
            } else {
                null
            }
            current.copy(isScanning = false, statusMessage = msg ?: current.statusMessage)
        }
    }

    fun pairAndConnect(sensor: DiscoveredBleSensor) {
        sessionBridge.stopActiveScan(BleSensorKind.CSC)
        val config = PairedBleSensor(
            name = sensor.name,
            address = sensor.address,
            wheelCircumferenceMm = getWheelCircumferenceMm()
        )
        preferences.savePairedCscSensor(config)
        _sensorState.update {
            it.copy(
                isScanning = false,
                pairedSensor = config,
                statusMessage = "Paired ${config.name}"
            )
        }
        connectPairedSensor()
    }

    fun updateWheelCircumference(circumferenceMm: Int) {
        preferences.setWheelCircumferenceMm(circumferenceMm)
        _sensorState.update { state ->
            state.copy(pairedSensor = state.pairedSensor?.copy(wheelCircumferenceMm = circumferenceMm))
        }
    }

    fun connectPairedSensor() {
        val paired = _sensorState.value.pairedSensor ?: return
        sessionBridge.connectSensor(kind = BleSensorKind.CSC, address = paired.address, name = paired.name)
    }

    fun forgetPairedSensor() {
        disconnect()
        preferences.clearPairedCscSensor()
        _sensorState.update {
            it.copy(
                pairedSensor = null,
                connectionStatus = BleConnectionStatus.DISCONNECTED,
                liveSpeedMph = null,
                liveCadenceRpm = null,
                hasWheelCapability = false,
                hasCadenceCapability = false,
                statusMessage = null
            )
        }
    }

    fun disconnect() {
        sessionBridge.stopActiveScan(BleSensorKind.CSC)
        cscWatchdogJob?.cancel()
        cscWatchdogJob = null
        lastWheelPacketAtMillis = 0L
        lastCrankPacketAtMillis = 0L
        sessionBridge.disconnectGatt(BleSensorKind.CSC)
        synchronized(parserLock) {
            parserState = CscParserState()
        }
        _sensorState.update {
            it.copy(
                isScanning = false,
                connectionStatus = BleConnectionStatus.DISCONNECTED,
                liveSpeedMph = null,
                liveCadenceRpm = null
            )
        }
    }

    fun getWheelCircumferenceMm(): Int =
        _sensorState.value.pairedSensor?.wheelCircumferenceMm ?: preferences.getWheelCircumferenceMm()

    fun hasFreshWheelReading(nowMillis: Long = System.currentTimeMillis()): Boolean {
        return _sensorState.value.connectionStatus == BleConnectionStatus.CONNECTED &&
            _sensorState.value.hasWheelCapability &&
            (nowMillis - lastWheelPacketAtMillis) <= READING_FRESH_WINDOW_MS
    }

    fun getLatestFreshCadence(nowMillis: Long = System.currentTimeMillis()): Int? {
        if (_sensorState.value.connectionStatus != BleConnectionStatus.CONNECTED) return null
        if ((nowMillis - lastCrankPacketAtMillis) > READING_FRESH_WINDOW_MS) return null
        return _sensorState.value.liveCadenceRpm
    }

    fun getLatestFreshHeartRate(nowMillis: Long = System.currentTimeMillis()): Int? {
        if (_sensorState.value.hrConnectionStatus != BleConnectionStatus.CONNECTED) return null
        if ((nowMillis - lastHrPacketAtMillis) > READING_FRESH_WINDOW_MS) return null
        return _sensorState.value.liveHeartRateBpm
    }

    fun startHrScan() {
        wearableProbe.cancel()
        sessionBridge.startScan(
            kind = BleSensorKind.HR,
            serviceUuid = HR_SERVICE_UUID,
            scanLabel = "HR monitors",
            scanningMessage = "Scanning for Bluetooth Heart Rate (HR) monitors…"
        )
    }

    fun stopHrScan() {
        val wasScanning = _sensorState.value.isScanningHr
        sessionBridge.stopActiveScan(BleSensorKind.HR)
        if (!wasScanning) return
        _sensorState.update { current ->
            val msg = if (current.discoveredHrSensors.isEmpty() && current.hrConnectionStatus == BleConnectionStatus.DISCONNECTED) {
                "No Heart Rate monitors found. Ensure your chest strap or armband is worn and awake."
            } else null
            current.copy(isScanningHr = false, hrStatusMessage = msg ?: current.hrStatusMessage)
        }
    }

    fun pairAndConnectHr(sensor: DiscoveredBleSensor) {
        wearableProbe.cancel()
        sessionBridge.stopActiveScan(BleSensorKind.HR)
        val config = PairedHrSensor(name = sensor.name, address = sensor.address)
        preferences.savePairedHrSensor(config)
        _sensorState.update {
            it.copy(
                isScanningHr = false,
                pairedHrSensor = config,
                hrStatusMessage = "Paired ${config.name}",
                connectedWearableNeedsHrBroadcast = false
            )
        }
        connectPairedHrSensor()
    }

    fun connectPairedHrSensor() {
        wearableProbe.cancel()
        val paired = _sensorState.value.pairedHrSensor ?: return
        sessionBridge.connectSensor(kind = BleSensorKind.HR, address = paired.address, name = paired.name)
    }

    private fun handleResolvedSensorAddress(kind: BleSensorKind, resolvedName: String, resolvedAddress: String) {
        if (kind != BleSensorKind.HR) return
        val updated = PairedHrSensor(name = resolvedName, address = resolvedAddress)
        preferences.savePairedHrSensor(updated)
        _sensorState.update { it.copy(pairedHrSensor = updated) }
    }

    fun forgetPairedHrSensor() {
        disconnectHr()
        preferences.clearPairedHrSensor()
        _sensorState.update {
            it.copy(pairedHrSensor = null, hrConnectionStatus = BleConnectionStatus.DISCONNECTED, liveHeartRateBpm = null, hrStatusMessage = null)
        }
    }

    fun disconnectHr() {
        wearableProbe.cancel()
        sessionBridge.stopActiveScan(BleSensorKind.HR)
        hrWatchdogJob?.cancel()
        hrWatchdogJob = null
        lastHrPacketAtMillis = 0L
        sessionBridge.disconnectGatt(BleSensorKind.HR)
        _sensorState.update {
            it.copy(isScanningHr = false, hrConnectionStatus = BleConnectionStatus.DISCONNECTED, liveHeartRateBpm = null)
        }
    }

    fun release() {
        wearableProbe.cancel()
        disconnect()
        disconnectHr()
        scope.cancel()
    }

    private fun startStaleWatchdog(kind: BleSensorKind) {
        val job = scope.launch {
            while (isActive) {
                delay(STALE_WATCHDOG_INTERVAL_MS)
                val now = System.currentTimeMillis()
                when (kind) {
                    BleSensorKind.CSC -> {
                        val clearWheel = lastWheelPacketAtMillis > 0L && (now - lastWheelPacketAtMillis) > READING_FRESH_WINDOW_MS
                        val clearCrank = lastCrankPacketAtMillis > 0L && (now - lastCrankPacketAtMillis) > READING_FRESH_WINDOW_MS
                        if (clearWheel || clearCrank) {
                            _sensorState.update { state ->
                                state.copy(
                                    liveSpeedMph = if (clearWheel) null else state.liveSpeedMph,
                                    liveCadenceRpm = if (clearCrank) null else state.liveCadenceRpm
                                )
                            }
                        }
                    }
                    BleSensorKind.HR -> {
                        val clearHr = lastHrPacketAtMillis > 0L && (now - lastHrPacketAtMillis) > READING_FRESH_WINDOW_MS
                        if (clearHr) {
                            _sensorState.update { state ->
                                if (state.liveHeartRateBpm != null) state.copy(liveHeartRateBpm = null) else state
                            }
                        }
                    }
                }
            }
        }
        when (kind) {
            BleSensorKind.CSC -> {
                cscWatchdogJob?.cancel()
                cscWatchdogJob = job
            }
            BleSensorKind.HR -> {
                hrWatchdogJob?.cancel()
                hrWatchdogJob = job
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun onChannelDisconnected(kind: BleSensorKind, status: Int, newState: Int, label: String) {
        val targetStatus = if (status != BluetoothGatt.GATT_SUCCESS) BleConnectionStatus.ERROR else BleConnectionStatus.DISCONNECTED
        val message = when {
            status != BluetoothGatt.GATT_SUCCESS && kind == BleSensorKind.HR ->
                "Could not connect to $label (GATT $status). Confirm 'Share heart rate' is active and try again."
            status != BluetoothGatt.GATT_SUCCESS -> "$label disconnected (status $status)"
            else -> "$label disconnected"
        }

        when (kind) {
            BleSensorKind.CSC -> {
                cscWatchdogJob?.cancel(); cscWatchdogJob = null
                lastWheelPacketAtMillis = 0L; lastCrankPacketAtMillis = 0L
                _sensorState.update {
                    it.copy(connectionStatus = targetStatus, liveSpeedMph = null, liveCadenceRpm = null, statusMessage = message)
                }
            }
            BleSensorKind.HR -> {
                hrWatchdogJob?.cancel(); hrWatchdogJob = null
                lastHrPacketAtMillis = 0L
                _sensorState.update {
                    it.copy(hrConnectionStatus = targetStatus, liveHeartRateBpm = null, hrStatusMessage = message)
                }
            }
        }
    }

    private fun dispatchPacket(kind: BleSensorKind, charUuid: UUID, bytes: ByteArray) {
        when (kind) {
            BleSensorKind.CSC -> handleCscPacket(charUuid, bytes)
            BleSensorKind.HR -> handleHrPacket(charUuid, bytes)
        }
    }

    private fun handleCscPacket(charUuid: UUID, bytes: ByteArray) {
        if (charUuid != CSC_MEASUREMENT_CHAR_UUID) return

        val wheelMm = getWheelCircumferenceMm()
        val parsed = synchronized(parserLock) {
            val result = CscMeasurementParser.parse(
                bytes = bytes,
                previousState = parserState,
                wheelCircumferenceMm = wheelMm
            ) ?: return
            parserState = result.nextState
            result
        }

        val now = System.currentTimeMillis()
        if (parsed.wheelDataPresent && parsed.speedMps != null) {
            lastWheelPacketAtMillis = now
        }
        if (parsed.crankDataPresent && parsed.cadenceRpm != null) {
            lastCrankPacketAtMillis = now
        }

        val speedMph = parsed.speedMps?.let { it * MPS_TO_MPH }
        val sensorName = _sensorState.value.pairedSensor?.name ?: "BLE Sensor"

        _sensorState.update { current ->
            current.copy(
                connectionStatus = BleConnectionStatus.CONNECTED,
                hasWheelCapability = current.hasWheelCapability || parsed.wheelDataPresent,
                hasCadenceCapability = current.hasCadenceCapability || parsed.crankDataPresent,
                liveSpeedMph = speedMph ?: current.liveSpeedMph,
                liveCadenceRpm = parsed.cadenceRpm ?: current.liveCadenceRpm
            )
        }

        _readings.tryEmit(
            CscSensorReading(
                sensorName = sensorName,
                wheelDataPresent = parsed.wheelDataPresent,
                crankDataPresent = parsed.crankDataPresent,
                speedMps = parsed.speedMps,
                incrementalDistanceMeters = parsed.incrementalDistanceMeters,
                cadenceRpm = parsed.cadenceRpm,
                timestampMillis = now
            )
        )
    }

    private fun handleHrPacket(charUuid: UUID, bytes: ByteArray) {
        if (charUuid != HR_MEASUREMENT_CHAR_UUID) return
        val parsed = HrMeasurementParser.parse(bytes) ?: return

        val now = System.currentTimeMillis()
        lastHrPacketAtMillis = now

        val sensorName = _sensorState.value.pairedHrSensor?.name ?: BleSensorPreferences.DEFAULT_HR_NAME

        _sensorState.update { current ->
            current.copy(
                hrConnectionStatus = BleConnectionStatus.CONNECTED,
                liveHeartRateBpm = parsed.heartRateBpm
            )
        }

        _hrReadings.tryEmit(
            HrSensorReading(
                sensorName = sensorName,
                heartRateBpm = parsed.heartRateBpm,
                timestampMillis = now
            )
        )
    }

    companion object {
        private const val STALE_WATCHDOG_INTERVAL_MS = 1_500L
        private const val MPS_TO_MPH = 2.23694
        const val READING_FRESH_WINDOW_MS = 4_500L

        val CSC_SERVICE_UUID: UUID = UUID.fromString("00001816-0000-1000-8000-00805f9b34fb")
        val CSC_MEASUREMENT_CHAR_UUID: UUID = UUID.fromString("00002a5b-0000-1000-8000-00805f9b34fb")
        val HR_SERVICE_UUID: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        val HR_MEASUREMENT_CHAR_UUID: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun requiredPermissions(): Array<String> {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }
    }
}
