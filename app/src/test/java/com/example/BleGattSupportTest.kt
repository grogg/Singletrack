package com.example

import android.bluetooth.BluetoothGatt
import com.example.data.bluetooth.BleGattSupport
import com.example.domain.model.DiscoveredBleSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BleGattSupportTest {

    @Test
    fun `verified 0x180D scan replaces unverified preseeded same-name wearable and stays ranked first`() {
        val preseeded = listOf(
            DiscoveredBleSensor(name = "Google Fitbit Air", address = "11:22:33:44:55:66", rssi = 0),
            DiscoveredBleSensor(name = "Pixel Watch 3", address = "AA:BB:CC:DD:EE:01", rssi = -1)
        )
        val liveHrAddress = "77:88:99:AA:BB:CC"
        val liveFitbit = DiscoveredBleSensor(name = "Fitbit Air", address = liveHrAddress, rssi = -54)

        val merged = BleGattSupport.mergeHrDiscoveredSensors(
            existing = preseeded,
            incoming = liveFitbit,
            incomingHasHrUuid = true,
            verifiedHrAddresses = setOf(liveHrAddress)
        )

        assertEquals(2, merged.size)
        assertEquals(liveHrAddress, merged.first().address)
        assertFalse(merged.any { it.address == "11:22:33:44:55:66" })
    }

    @Test
    fun `unverified same-name scan does not shadow verified 0x180D broadcaster`() {
        val liveHrAddress = "77:88:99:AA:BB:CC"
        val existing = listOf(
            DiscoveredBleSensor(name = "Fitbit Air", address = liveHrAddress, rssi = -58)
        )
        val companionPacket = DiscoveredBleSensor(name = "Google Fitbit Air", address = "11:22:33:44:55:66", rssi = -42)

        val merged = BleGattSupport.mergeHrDiscoveredSensors(
            existing = existing,
            incoming = companionPacket,
            incomingHasHrUuid = false,
            verifiedHrAddresses = setOf(liveHrAddress)
        )

        assertEquals(1, merged.size)
        assertEquals(liveHrAddress, merged.single().address)
    }

    @Test
    fun `matchesTargetWearableName handles case and brand prefix variations`() {
        assertTrue(BleGattSupport.matchesTargetWearableName("Fitbit Air", "Google Fitbit Air"))
        assertTrue(BleGattSupport.matchesTargetWearableName("google fitbit air", "Fitbit Air"))
        assertFalse(BleGattSupport.matchesTargetWearableName("Polar H10", "Fitbit Air"))
        assertFalse(BleGattSupport.matchesTargetWearableName("", "Fitbit Air"))
    }

    @Test
    fun `gatt retry and auth status classifiers cover transient and bonding codes`() {
        assertTrue(BleGattSupport.shouldRetryGattStatus(133))
        assertTrue(BleGattSupport.shouldRetryGattStatus(257))
        assertTrue(BleGattSupport.shouldRetryGattStatus(8))
        assertTrue(BleGattSupport.shouldRetryGattStatus(19))
        assertFalse(BleGattSupport.shouldRetryGattStatus(BluetoothGatt.GATT_SUCCESS))

        assertTrue(BleGattSupport.isAuthRequiredGattStatus(BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION))
        assertTrue(BleGattSupport.isAuthRequiredGattStatus(BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION))
        assertTrue(BleGattSupport.isAuthRequiredGattStatus(137))
        assertFalse(BleGattSupport.isAuthRequiredGattStatus(133))
        assertFalse(BleGattSupport.refreshDeviceCache(null))
    }

    @Test
    fun `isMdlPlaceholderDeviceName detects mDL holder device variants`() {
        assertTrue(BleGattSupport.isMdlPlaceholderDeviceName("mDL holder device"))
        assertTrue(BleGattSupport.isMdlPlaceholderDeviceName("  MDL Holder Device  "))
        assertFalse(BleGattSupport.isMdlPlaceholderDeviceName("Singletrack MTB"))
        assertFalse(BleGattSupport.isMdlPlaceholderDeviceName("Pixel 9 Pro"))
        assertFalse(BleGattSupport.isMdlPlaceholderDeviceName(null))
    }
}
