package com.example.data.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattConnectionSettings
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.DiscoveredBleSensor
import com.example.domain.model.PairedBleSensor
import com.example.domain.model.PairedHrSensor
import com.example.domain.model.WheelCircumferencePreset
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

data class CscSensorReading(
    val sensorName: String,
    val wheelDataPresent: Boolean,
    val crankDataPresent: Boolean,
    val speedMps: Double?,
    val incrementalDistanceMeters: Double,
    val cadenceRpm: Int?,
    val timestampMillis: Long
)

data class HrSensorReading(
    val sensorName: String,
    val heartRateBpm: Int,
    val timestampMillis: Long
)

class BleCyclingSensorManager(private val context: Context) {

    private enum class SensorKind { CSC, HR }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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

    private var activeCscGatt: BluetoothGatt? = null
    private var activeHrGatt: BluetoothGatt? = null
    private var activeScanner: BluetoothLeScanner? = null
    private var activeScanCallback: ScanCallback? = null
    private var activeScanKind: SensorKind? = null
    private var scanTimeoutJob: Job? = null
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

    private fun isBleSupported(): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&
            bluetoothAdapter != null

    private fun buildInitialState(): BleSensorUiState {
        val savedAddress = prefs.getString(KEY_SENSOR_ADDRESS, null)
        val savedName = prefs.getString(KEY_SENSOR_NAME, null)
        val wheelMm = prefs.getInt(KEY_WHEEL_CIRC_MM, WheelCircumferencePreset.MTB_29.circumferenceMm)
        val paired = if (!savedAddress.isNullOrBlank()) {
            PairedBleSensor(
                name = savedName?.takeIf { it.isNotBlank() } ?: DEFAULT_CSC_NAME,
                address = savedAddress,
                wheelCircumferenceMm = wheelMm
            )
        } else {
            null
        }
        val savedHrAddress = prefs.getString(KEY_HR_SENSOR_ADDRESS, null)
        val savedHrName = prefs.getString(KEY_HR_SENSOR_NAME, null)
        val pairedHr = if (!savedHrAddress.isNullOrBlank()) {
            PairedHrSensor(
                name = savedHrName?.takeIf { it.isNotBlank() } ?: DEFAULT_HR_NAME,
                address = savedHrAddress
            )
        } else {
            null
        }
        return BleSensorUiState(
            isBluetoothSupported = isBleSupported(),
            isBluetoothEnabled = bluetoothAdapter?.isEnabled == true,
            hasBluetoothPermissions = hasRequiredPermissions(),
            pairedSensor = paired,
            pairedHrSensor = pairedHr
        )
    }

    fun hasRequiredPermissions(): Boolean {
        return requiredPermissions().all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun refreshCapabilities() {
        val supported = isBleSupported()
        val enabled = bluetoothAdapter?.isEnabled == true
        val permsGranted = hasRequiredPermissions()
        _sensorState.update {
            it.copy(
                isBluetoothSupported = supported,
                isBluetoothEnabled = enabled,
                hasBluetoothPermissions = permsGranted
            )
        }
    }

    fun startScan() {
        startScanInternal(
            kind = SensorKind.CSC,
            serviceUuid = CSC_SERVICE_UUID,
            scanLabel = "sensors",
            scanningMessage = "Scanning for Bluetooth Speed & Cadence (CSC) sensors…"
        )
    }

    fun stopScan() {
        val wasScanning = _sensorState.value.isScanning
        stopActiveScan(SensorKind.CSC)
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
        stopActiveScan(SensorKind.CSC)
        val wheelMm = getWheelCircumferenceMm()
        val config = PairedBleSensor(
            name = sensor.name,
            address = sensor.address,
            wheelCircumferenceMm = wheelMm
        )
        prefs.edit {
            putString(KEY_SENSOR_ADDRESS, config.address)
            putString(KEY_SENSOR_NAME, config.name)
            putInt(KEY_WHEEL_CIRC_MM, config.wheelCircumferenceMm)
        }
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
        prefs.edit { putInt(KEY_WHEEL_CIRC_MM, circumferenceMm) }
        _sensorState.update { state ->
            state.copy(pairedSensor = state.pairedSensor?.copy(wheelCircumferenceMm = circumferenceMm))
        }
    }

    fun connectPairedSensor() {
        val paired = _sensorState.value.pairedSensor ?: return
        connectSensor(kind = SensorKind.CSC, address = paired.address, name = paired.name)
    }

    fun forgetPairedSensor() {
        disconnect()
        prefs.edit {
            remove(KEY_SENSOR_ADDRESS)
            remove(KEY_SENSOR_NAME)
        }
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
        stopActiveScan(SensorKind.CSC)
        cscWatchdogJob?.cancel()
        cscWatchdogJob = null
        lastWheelPacketAtMillis = 0L
        lastCrankPacketAtMillis = 0L
        disconnectGatt(SensorKind.CSC)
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

    fun getWheelCircumferenceMm(): Int {
        return _sensorState.value.pairedSensor?.wheelCircumferenceMm
            ?: prefs.getInt(KEY_WHEEL_CIRC_MM, WheelCircumferencePreset.MTB_29.circumferenceMm)
    }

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
        startScanInternal(
            kind = SensorKind.HR,
            serviceUuid = HR_SERVICE_UUID,
            scanLabel = "HR monitors",
            scanningMessage = "Scanning for Bluetooth Heart Rate (HR) monitors…"
        )
    }

    fun stopHrScan() {
        val wasScanning = _sensorState.value.isScanningHr
        stopActiveScan(SensorKind.HR)
        if (!wasScanning) return
        _sensorState.update { current ->
            val msg = if (current.discoveredHrSensors.isEmpty() && current.hrConnectionStatus == BleConnectionStatus.DISCONNECTED) {
                "No Heart Rate monitors found. Ensure your chest strap or armband is worn and awake."
            } else {
                null
            }
            current.copy(isScanningHr = false, hrStatusMessage = msg ?: current.hrStatusMessage)
        }
    }

    fun pairAndConnectHr(sensor: DiscoveredBleSensor) {
        stopActiveScan(SensorKind.HR)
        val config = PairedHrSensor(name = sensor.name, address = sensor.address)
        prefs.edit {
            putString(KEY_HR_SENSOR_ADDRESS, config.address)
            putString(KEY_HR_SENSOR_NAME, config.name)
        }
        _sensorState.update {
            it.copy(
                isScanningHr = false,
                pairedHrSensor = config,
                hrStatusMessage = "Paired ${config.name}"
            )
        }
        connectPairedHrSensor()
    }

    fun connectPairedHrSensor() {
        val paired = _sensorState.value.pairedHrSensor ?: return
        connectSensor(kind = SensorKind.HR, address = paired.address, name = paired.name)
    }

    fun forgetPairedHrSensor() {
        disconnectHr()
        prefs.edit {
            remove(KEY_HR_SENSOR_ADDRESS)
            remove(KEY_HR_SENSOR_NAME)
        }
        _sensorState.update {
            it.copy(
                pairedHrSensor = null,
                hrConnectionStatus = BleConnectionStatus.DISCONNECTED,
                liveHeartRateBpm = null,
                hrStatusMessage = null
            )
        }
    }

    fun disconnectHr() {
        stopActiveScan(SensorKind.HR)
        hrWatchdogJob?.cancel()
        hrWatchdogJob = null
        lastHrPacketAtMillis = 0L
        disconnectGatt(SensorKind.HR)
        _sensorState.update {
            it.copy(
                isScanningHr = false,
                hrConnectionStatus = BleConnectionStatus.DISCONNECTED,
                liveHeartRateBpm = null
            )
        }
    }

    fun release() {
        disconnect()
        disconnectHr()
        scope.cancel()
    }

    @SuppressLint("MissingPermission")
    private fun startScanInternal(
        kind: SensorKind,
        serviceUuid: UUID,
        scanLabel: String,
        scanningMessage: String
    ) {
        val scanner = acquireBleScanner(scanLabel) { message ->
            updateChannelStatusMessage(kind, message)
        } ?: return

        stopActiveScan()

        val callback = createScanCallback(kind)
        activeScanner = scanner
        activeScanCallback = callback
        activeScanKind = kind

        _sensorState.update { current ->
            when (kind) {
                SensorKind.CSC -> current.copy(
                    isScanning = true,
                    isScanningHr = false,
                    discoveredSensors = emptyList(),
                    statusMessage = scanningMessage
                )
                SensorKind.HR -> current.copy(
                    isScanning = false,
                    isScanningHr = true,
                    discoveredHrSensors = emptyList(),
                    hrStatusMessage = scanningMessage
                )
            }
        }

        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(serviceUuid)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(filters, settings, callback)
        } catch (_: SecurityException) {
            activeScanner = null
            activeScanCallback = null
            activeScanKind = null
            _sensorState.update { current ->
                when (kind) {
                    SensorKind.CSC -> current.copy(
                        isScanning = false,
                        statusMessage = "Missing Bluetooth scan permission."
                    )
                    SensorKind.HR -> current.copy(
                        isScanningHr = false,
                        hrStatusMessage = "Missing Bluetooth scan permission."
                    )
                }
            }
            return
        }

        scanTimeoutJob?.cancel()
        scanTimeoutJob = scope.launch {
            delay(SCAN_TIMEOUT_MS)
            when (kind) {
                SensorKind.CSC -> stopScan()
                SensorKind.HR -> stopHrScan()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopActiveScan(onlyKind: SensorKind? = null) {
        if (onlyKind != null && activeScanKind != onlyKind) return
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        val scanner = activeScanner
        val callback = activeScanCallback
        activeScanner = null
        activeScanCallback = null
        activeScanKind = null
        if (scanner != null && callback != null && hasScanPermission()) {
            runCatching { scanner.stopScan(callback) }
        }
    }

    private fun acquireBleScanner(
        label: String,
        onError: (String) -> Unit
    ): BluetoothLeScanner? {
        refreshCapabilities()
        val state = _sensorState.value
        if (!state.isBluetoothSupported) {
            onError("Bluetooth Low Energy is not supported on this device.")
            return null
        }
        if (!hasRequiredPermissions()) {
            onError("Bluetooth permission is required to scan for $label.")
            return null
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            onError("Turn on Bluetooth in system settings to scan for $label.")
            return null
        }
        return adapter.bluetoothLeScanner ?: run {
            onError("BLE scanner unavailable.")
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectSensor(kind: SensorKind, address: String, name: String) {
        refreshCapabilities()
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled || !hasConnectPermission()) {
            val message = if (!adapter.isEnabled) {
                "Enable Bluetooth to connect $name"
            } else {
                "Grant Bluetooth permission to connect $name"
            }
            updateConnectionState(kind, BleConnectionStatus.DISCONNECTED, message)
            return
        }

        val currentStatus = when (kind) {
            SensorKind.CSC -> _sensorState.value.connectionStatus
            SensorKind.HR -> _sensorState.value.hrConnectionStatus
        }
        if (currentStatus == BleConnectionStatus.CONNECTED && getActiveGatt(kind) != null) {
            return
        }

        disconnectGatt(kind)
        if (kind == SensorKind.CSC) {
            synchronized(parserLock) {
                parserState = CscParserState()
            }
        }

        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
        if (device == null) {
            val invalidMsg = if (kind == SensorKind.CSC) {
                "Saved sensor address is invalid."
            } else {
                "Saved HR sensor address is invalid."
            }
            updateConnectionState(kind, BleConnectionStatus.ERROR, invalidMsg)
            return
        }

        updateConnectionState(kind, BleConnectionStatus.CONNECTING, "Connecting to $name…")

        try {
            val callback = createGattCallback(kind)
            val gatt = if (Build.VERSION.SDK_INT >= 37) {
                val settings = BluetoothGattConnectionSettings.Builder()
                    .setTransport(BluetoothDevice.TRANSPORT_LE)
                    .setAutoConnectEnabled(false)
                    .build()
                device.connectGatt(settings, context.mainExecutor, callback)
            } else {
                @Suppress("DEPRECATION")
                device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            }
            setActiveGatt(kind, gatt)
            startStaleWatchdog(kind)
        } catch (_: SecurityException) {
            updateConnectionState(kind, BleConnectionStatus.ERROR, "Bluetooth Connect permission required.")
        }
    }

    @SuppressLint("MissingPermission")
    private fun disconnectGatt(kind: SensorKind) {
        val gatt = getActiveGatt(kind)
        setActiveGatt(kind, null)
        if (gatt != null && hasConnectPermission()) {
            runCatching {
                gatt.disconnect()
                gatt.close()
            }
        }
    }

    private fun getActiveGatt(kind: SensorKind): BluetoothGatt? = when (kind) {
        SensorKind.CSC -> activeCscGatt
        SensorKind.HR -> activeHrGatt
    }

    private fun setActiveGatt(kind: SensorKind, gatt: BluetoothGatt?) {
        when (kind) {
            SensorKind.CSC -> activeCscGatt = gatt
            SensorKind.HR -> activeHrGatt = gatt
        }
    }

    private fun updateChannelStatusMessage(kind: SensorKind, message: String) {
        _sensorState.update { current ->
            when (kind) {
                SensorKind.CSC -> current.copy(statusMessage = message)
                SensorKind.HR -> current.copy(hrStatusMessage = message)
            }
        }
    }

    private fun updateConnectionState(
        kind: SensorKind,
        status: BleConnectionStatus,
        message: String
    ) {
        _sensorState.update { current ->
            when (kind) {
                SensorKind.CSC -> current.copy(connectionStatus = status, statusMessage = message)
                SensorKind.HR -> current.copy(hrConnectionStatus = status, hrStatusMessage = message)
            }
        }
    }

    private fun startStaleWatchdog(kind: SensorKind) {
        val job = scope.launch {
            while (isActive) {
                delay(STALE_WATCHDOG_INTERVAL_MS)
                val now = System.currentTimeMillis()
                when (kind) {
                    SensorKind.CSC -> {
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
                    SensorKind.HR -> {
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
            SensorKind.CSC -> {
                cscWatchdogJob?.cancel()
                cscWatchdogJob = job
            }
            SensorKind.HR -> {
                hrWatchdogJob?.cancel()
                hrWatchdogJob = job
            }
        }
    }

    private fun createScanCallback(kind: SensorKind): ScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val fallbackPrefix = if (kind == SensorKind.CSC) "Cycling Sensor" else "HR Monitor"
            val candidate = DiscoveredBleSensor(
                name = resolveScanDeviceName(result, device, address, fallbackPrefix),
                address = address,
                rssi = result.rssi
            )
            _sensorState.update { current ->
                when (kind) {
                    SensorKind.CSC -> {
                        val updated = (current.discoveredSensors.filterNot { it.address == address } + candidate)
                            .sortedByDescending { it.rssi }
                        current.copy(
                            discoveredSensors = updated,
                            statusMessage = "Found ${updated.size} BLE cycling sensor(s)"
                        )
                    }
                    SensorKind.HR -> {
                        val updated = (current.discoveredHrSensors.filterNot { it.address == address } + candidate)
                            .sortedByDescending { it.rssi }
                        current.copy(
                            discoveredHrSensors = updated,
                            hrStatusMessage = "Found ${updated.size} BLE heart rate sensor(s)"
                        )
                    }
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _sensorState.update { current ->
                when (kind) {
                    SensorKind.CSC -> current.copy(
                        isScanning = false,
                        statusMessage = "BLE sensor scan failed (code $errorCode)."
                    )
                    SensorKind.HR -> current.copy(
                        isScanningHr = false,
                        hrStatusMessage = "BLE HR sensor scan failed (code $errorCode)."
                    )
                }
            }
        }
    }

    private fun createGattCallback(kind: SensorKind): BluetoothGattCallback {
        val serviceUuid = if (kind == SensorKind.CSC) CSC_SERVICE_UUID else HR_SERVICE_UUID
        val charUuid = if (kind == SensorKind.CSC) CSC_MEASUREMENT_CHAR_UUID else HR_MEASUREMENT_CHAR_UUID
        val label = if (kind == SensorKind.CSC) "Sensor" else "HR sensor"

        return object : BluetoothGattCallback() {
            @SuppressLint("MissingPermission")
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                val active = getActiveGatt(kind)
                if (active != null && active !== gatt) {
                    if (hasConnectPermission()) {
                        runCatching { gatt.close() }
                    }
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    if (hasConnectPermission()) {
                        gatt.discoverServices()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    if (active === gatt && hasConnectPermission()) {
                        runCatching { gatt.close() }
                        setActiveGatt(kind, null)
                    }
                    onChannelDisconnected(kind, status, newState, label)
                }
            }

            @SuppressLint("MissingPermission")
            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    val errMsg = if (kind == SensorKind.CSC) {
                        "Could not read cycling sensor services."
                    } else {
                        "Could not read heart rate sensor services."
                    }
                    updateConnectionState(kind, BleConnectionStatus.ERROR, errMsg)
                    return
                }

                val characteristic = gatt.getService(serviceUuid)?.getCharacteristic(charUuid)
                if (characteristic == null) {
                    val unsupportedMsg = if (kind == SensorKind.CSC) {
                        "Device does not expose CSC Speed/Cadence service (0x1816)."
                    } else {
                        "Device does not expose Heart Rate service (0x180D)."
                    }
                    updateConnectionState(kind, BleConnectionStatus.ERROR, unsupportedMsg)
                    return
                }

                if (!hasConnectPermission()) return
                enableCharacteristicNotifications(gatt, characteristic)

                val sensorName = when (kind) {
                    SensorKind.CSC -> _sensorState.value.pairedSensor?.name ?: DEFAULT_CSC_NAME
                    SensorKind.HR -> _sensorState.value.pairedHrSensor?.name ?: DEFAULT_HR_NAME
                }
                updateConnectionState(kind, BleConnectionStatus.CONNECTED, "Connected to $sensorName")
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                dispatchPacket(kind, characteristic.uuid, value)
            }

            @Suppress("DEPRECATION")
            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    val value = characteristic.value ?: return
                    dispatchPacket(kind, characteristic.uuid, value)
                }
            }
        }
    }

    private fun onChannelDisconnected(kind: SensorKind, status: Int, newState: Int, label: String) {
        val targetStatus = if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_DISCONNECTED) {
            BleConnectionStatus.ERROR
        } else {
            BleConnectionStatus.DISCONNECTED
        }
        val message = if (status != BluetoothGatt.GATT_SUCCESS) {
            "$label disconnected (status $status)"
        } else {
            "$label disconnected"
        }

        when (kind) {
            SensorKind.CSC -> {
                cscWatchdogJob?.cancel()
                cscWatchdogJob = null
                lastWheelPacketAtMillis = 0L
                lastCrankPacketAtMillis = 0L
                _sensorState.update {
                    it.copy(
                        connectionStatus = targetStatus,
                        liveSpeedMph = null,
                        liveCadenceRpm = null,
                        statusMessage = message
                    )
                }
            }
            SensorKind.HR -> {
                hrWatchdogJob?.cancel()
                hrWatchdogJob = null
                lastHrPacketAtMillis = 0L
                _sensorState.update {
                    it.copy(
                        hrConnectionStatus = targetStatus,
                        liveHeartRateBpm = null,
                        hrStatusMessage = message
                    )
                }
            }
        }
    }

    private fun dispatchPacket(kind: SensorKind, charUuid: UUID, bytes: ByteArray) {
        when (kind) {
            SensorKind.CSC -> handleCscPacket(charUuid, bytes)
            SensorKind.HR -> handleHrPacket(charUuid, bytes)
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

        val sensorName = _sensorState.value.pairedHrSensor?.name ?: DEFAULT_HR_NAME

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

    private fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveScanDeviceName(
        result: ScanResult,
        device: BluetoothDevice,
        address: String,
        fallbackPrefix: String
    ): String {
        val advertised = result.scanRecord?.deviceName
        if (!advertised.isNullOrBlank()) return advertised
        val deviceName = if (hasConnectPermission()) device.name else null
        return deviceName?.takeIf { it.isNotBlank() } ?: "$fallbackPrefix (${address.takeLast(5)})"
    }

    @SuppressLint("MissingPermission")
    private fun enableCharacteristicNotifications(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic
    ) {
        if (!hasConnectPermission()) return
        gatt.setCharacteristicNotification(characteristic, true)
        val cccd = characteristic.getDescriptor(CCCD_UUID) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(cccd)
        }
    }

    companion object {
        private const val PREFS_NAME = "singletrack_ble_prefs"
        private const val KEY_SENSOR_ADDRESS = "paired_sensor_address"
        private const val KEY_SENSOR_NAME = "paired_sensor_name"
        private const val KEY_WHEEL_CIRC_MM = "wheel_circumference_mm"
        private const val KEY_HR_SENSOR_ADDRESS = "paired_hr_sensor_address"
        private const val KEY_HR_SENSOR_NAME = "paired_hr_sensor_name"
        private const val DEFAULT_CSC_NAME = "BLE Cycling Sensor"
        private const val DEFAULT_HR_NAME = "Heart Rate Monitor"
        private const val SCAN_TIMEOUT_MS = 12_000L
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
