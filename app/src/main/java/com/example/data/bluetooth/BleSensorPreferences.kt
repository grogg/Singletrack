package com.example.data.bluetooth

import android.content.Context
import androidx.core.content.edit
import com.example.domain.model.PairedBleSensor
import com.example.domain.model.PairedHrSensor
import com.example.domain.model.WheelCircumferencePreset

internal class BleSensorPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadPairedCscSensor(): PairedBleSensor? {
        val savedAddress = prefs.getString(KEY_SENSOR_ADDRESS, null) ?: return null
        if (savedAddress.isBlank()) return null
        val savedName = prefs.getString(KEY_SENSOR_NAME, null)
        val wheelMm = prefs.getInt(KEY_WHEEL_CIRC_MM, WheelCircumferencePreset.MTB_29.circumferenceMm)
        return PairedBleSensor(
            name = savedName?.takeIf { it.isNotBlank() } ?: DEFAULT_CSC_NAME,
            address = savedAddress,
            wheelCircumferenceMm = wheelMm
        )
    }

    fun loadPairedHrSensor(): PairedHrSensor? {
        val savedAddress = prefs.getString(KEY_HR_SENSOR_ADDRESS, null) ?: return null
        if (savedAddress.isBlank()) return null
        val savedName = prefs.getString(KEY_HR_SENSOR_NAME, null)
        return PairedHrSensor(
            name = savedName?.takeIf { it.isNotBlank() } ?: DEFAULT_HR_NAME,
            address = savedAddress
        )
    }

    fun savePairedCscSensor(sensor: PairedBleSensor) {
        prefs.edit {
            putString(KEY_SENSOR_ADDRESS, sensor.address)
            putString(KEY_SENSOR_NAME, sensor.name)
            putInt(KEY_WHEEL_CIRC_MM, sensor.wheelCircumferenceMm)
        }
    }

    fun clearPairedCscSensor() {
        prefs.edit {
            remove(KEY_SENSOR_ADDRESS)
            remove(KEY_SENSOR_NAME)
        }
    }

    fun getWheelCircumferenceMm(): Int =
        prefs.getInt(KEY_WHEEL_CIRC_MM, WheelCircumferencePreset.MTB_29.circumferenceMm)

    fun setWheelCircumferenceMm(circumferenceMm: Int) {
        prefs.edit { putInt(KEY_WHEEL_CIRC_MM, circumferenceMm) }
    }

    fun savePairedHrSensor(sensor: PairedHrSensor) {
        prefs.edit {
            putString(KEY_HR_SENSOR_ADDRESS, sensor.address)
            putString(KEY_HR_SENSOR_NAME, sensor.name)
        }
    }

    fun clearPairedHrSensor() {
        prefs.edit {
            remove(KEY_HR_SENSOR_ADDRESS)
            remove(KEY_HR_SENSOR_NAME)
        }
    }

    companion object {
        private const val PREFS_NAME = "singletrack_ble_prefs"
        private const val KEY_SENSOR_ADDRESS = "paired_sensor_address"
        private const val KEY_SENSOR_NAME = "paired_sensor_name"
        private const val KEY_WHEEL_CIRC_MM = "wheel_circumference_mm"
        private const val KEY_HR_SENSOR_ADDRESS = "paired_hr_sensor_address"
        private const val KEY_HR_SENSOR_NAME = "paired_hr_sensor_name"
        const val DEFAULT_CSC_NAME = "BLE Cycling Sensor"
        const val DEFAULT_HR_NAME = "Heart Rate Monitor"
    }
}
