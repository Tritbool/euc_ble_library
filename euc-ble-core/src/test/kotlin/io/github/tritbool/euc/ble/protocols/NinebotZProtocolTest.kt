/*
 *
 *  * Copyright (C) ${YEAR} Gauthier Le Bartz Lyan (Tritbool)
 *  * euc_ble_library — version 1.3.0 — licence GPL-3.0
 *  * https://github.com/Tritbool/euc_ble_library
 *
 */

package io.github.tritbool.euc.ble.protocols

import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertEquals
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertFalse
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertNotNull
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertTrue
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class NinebotZProtocolTest {

    private lateinit var protocol: NinebotZProtocol

    @BeforeEach
    fun setUp() {
        protocol = NinebotZProtocol()
    }

    @AfterEach
    fun tearDown() {
        protocol.close()
    }

    @Test
    fun decodeWheelLogStyleFrameProducesTelemetry() {
        val frame = byteArrayOf(
            0x55.toByte(),
            0x18.toByte(),
            0x01.toByte(),
            0x01.toByte(),
            0xD0.toByte(), 0x1A.toByte(), // 68.64V
            0xFE.toByte(), 0x00.toByte(), // 2.54 km/h
            0x40.toByte(), 0x42.toByte(), 0x0F.toByte(), 0x00.toByte(), // 1000.0 km
            0x2C.toByte(), 0x01.toByte(), // 3.0A
            0xA6.toByte(), 0x09.toByte(), // 24.7C
            0x48.toByte(), // 72%
            0x01.toByte(), // charging
            0xC8.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(), // 200s ride time
            0x00.toByte() // checksum placeholder
        )

        val decoded = protocol.decode(frame)
        assertNotNull(decoded)
        assertEquals("Ninebot", decoded?.manufacturer)
        assertEquals(68.64, decoded?.voltage ?: 0.0, 0.01)
        assertEquals(2.54, decoded?.speed ?: 0.0, 0.01)
        assertEquals(72, decoded?.batteryLevel)
        assertEquals(true, decoded?.isCharging)
        assertEquals(200L, decoded?.rideTime)
    }

    @Test
    fun createCommandSupportsCommonControlCommands() {
        assertArrayEquals(
            byteArrayOf(0x55, 0x05, 0x21, 0x50, 0x01, 0x75),
            protocol.createCommand(CommandType.LIGHT_ON, Unit)
        )
        assertArrayEquals(
            byteArrayOf(0x55, 0x05, 0x21, 0x31, 0x00, 0x15),
            protocol.createCommand(CommandType.UNLOCK, Unit)
        )
        assertArrayEquals(
            byteArrayOf(0x55, 0x04, 0x22, 0x10, 0x36),
            protocol.createCommand(CommandType.REQUEST_SERIAL, Unit)
        )
        assertArrayEquals(
            byteArrayOf(0x55, 0x04, 0x22, 0x1a, 0x3c),
            protocol.createCommand(CommandType.REQUEST_FIRMWARE, Unit)
        )
        assertArrayEquals(
            byteArrayOf(0x5a, 0xa5.toByte(), 0x01, 0x00, 0x00, 0x00, 0x24),
            protocol.createCommand(CommandType.REQUEST_BATTERY_INFO, Unit)
        )
    }

    @Test
    fun createCommandClampsSpeedLimitAndRejectsInvalidValues() {
        assertArrayEquals(
            byteArrayOf(0x55, 0x05, 0x21, 0x70, 0x05, 0x51),
            protocol.createCommand(CommandType.SET_SPEED_LIMIT, -1)
        )
        assertArrayEquals(
            byteArrayOf(0x55, 0x05, 0x21, 0x70, 0x3c, 0x68),
            protocol.createCommand(CommandType.SET_SPEED_LIMIT, 100)
        )
        assertTrue(protocol.createCommand(CommandType.SET_SPEED_LIMIT, "fast").isEmpty())
        assertTrue(protocol.createCommand(CommandType.POWER_OFF, Unit).isEmpty())
    }

    @Test
    fun decodeWheelLogB0UsesLegacyOffsetsAndScale() {
        val payload = ByteArray(32)
        payload[8] = 95.toByte()
        writeSignedShortLE(payload, 10, -123) // 12.3 km/h
        writeIntLE(payload, 14, 123_456) // 123.456 km
        writeShortLE(payload, 22, 235) // 23.5 C
        writeShortLE(payload, 24, 5_600) // 56.0 V
        writeSignedShortLE(payload, 26, -250) // -2.5 A

        val frame = wheelLogFrame(0xB0, payload)
        val decoded = protocol.decode(frame)

        assertNotNull(decoded)
        assertEquals(12.3, decoded?.speed ?: 0.0, 0.001)
        assertEquals(123.456, decoded?.distance ?: 0.0, 0.001)
        assertEquals(56.0, decoded?.voltage ?: 0.0, 0.001)
        assertEquals(-2.5, decoded?.current ?: 0.0, 0.001)
        assertEquals(23.5, decoded?.temperature ?: 0.0, 0.001)
        assertEquals(95, decoded?.batteryLevel)
        assertEquals(123.456, decoded?.totalDistance ?: 0.0, 0.001)
    }

    @Test
    fun decodeWheelLogTelemetryCarriesSerialAndFirmware() {
        protocol.decode(wheelLogFrame(0x10, "N3OTL2047C003".toByteArray()))
        protocol.decode(wheelLogFrame(0x1A, byteArrayOf(0x21, 0x30)))

        val payload = ByteArray(32)
        payload[8] = 90.toByte()
        writeSignedShortLE(payload, 10, 50)
        writeIntLE(payload, 14, 10_000)
        writeShortLE(payload, 22, 200)
        writeShortLE(payload, 24, 5_500)
        writeSignedShortLE(payload, 26, 100)

        val decoded = protocol.decode(wheelLogFrame(0xB0, payload))
        assertNotNull(decoded)
        assertEquals("N3OTL2047C003", decoded?.serialNumber)
        assertEquals("3.2.1", decoded?.firmwareVersion)
    }

    @Test
    fun decodeNinebotZSettingsFramesUpdateDelegateSnapshot() {
        protocol.decode(wheelLogFrame(0x74, byteArrayOf(0x98.toByte(), 0x08)))
        protocol.decode(wheelLogFrame(0x7D, byteArrayOf(0x66, 0x08)))
        protocol.decode(wheelLogFrame(0xD3, byteArrayOf(0x05, 0x00)))

        val payload = ByteArray(32)
        payload[8] = 90.toByte()
        writeSignedShortLE(payload, 10, 50)
        writeIntLE(payload, 14, 10_000)
        writeShortLE(payload, 22, 200)
        writeShortLE(payload, 24, 5_500)
        writeSignedShortLE(payload, 26, 100)

        val decoded = protocol.decode(wheelLogFrame(0xB0, payload))
        assertNotNull(decoded)
        assertEquals(22.0, decoded?.speedLimit ?: 0.0, 0.001)
        assertEquals(22, decoded?.wheelMaxSpeed)
        assertEquals(22, decoded?.alarm1Speed)
        assertEquals(1, decoded?.lightMode)

        val snapshot = protocol.getZSettingsSnapshot()
        assertEquals(22.0, snapshot.speedLimitKmh ?: 0.0, 0.001)
        assertEquals(22, snapshot.alarm1SpeedKmh)
        assertEquals(5, snapshot.driveFlags)
        assertEquals(true, snapshot.drlEnabled)
        assertEquals(true, snapshot.headlightEnabled)
    }

    @Test
    fun decodeNinebotZAuthAndBmsFramesExposeDataThroughWrapper() {
        protocol.decode(wheelLogFrame(0x1D, "AUTH-Z".toByteArray()))
        protocol.decode(wheelLogFrame(0x24, byteArrayOf(0xD0.toByte(), 0x15, 0x64, 0x00, 0x68, 0x10, 0x64, 0x10, 0x60, 0x10, 0x5C, 0x10)))

        val settings = protocol.getZSettingsSnapshot()
        assertEquals("AUTH-Z", settings.authKeyAscii)
        assertEquals("415554482D5A", settings.authKeyHex)

        val bmsSnapshots = protocol.getZBmsSnapshots()
        assertEquals(1, bmsSnapshots.size)
        assertEquals(55.84, bmsSnapshots[0].voltage ?: 0.0, 0.001)
        assertEquals(1.0, bmsSnapshots[0].current ?: 0.0, 0.001)
        assertEquals(4, bmsSnapshots[0].cellVoltages?.size)

        val bmsData = protocol.getBMSData()
        assertNotNull(bmsData)
        assertEquals(1, bmsData?.size)
        assertEquals(1, bmsData?.first()?.bmsIndex)
    }

    @Test
    fun matchesQueryResponseUsesSpecificFrameTypesForKnownCustomQueries() {
        val plan = protocol.getPollingPlan()
        val authQuery = plan.startupQueries.first { it.id == "ninebot-z.auth-key" }
        val bms1Query = plan.startupQueries.first { it.id == "ninebot-z.bms1" }
        val params1Query = plan.startupQueries.first { it.id == "ninebot-z.params-1" }

        assertTrue(protocol.matchesQueryResponse(authQuery, wheelLogFrame(0x1D, byteArrayOf(0x01))))
        assertFalse(protocol.matchesQueryResponse(authQuery, wheelLogFrame(0x70, byteArrayOf(0x01))))
        assertTrue(protocol.matchesQueryResponse(bms1Query, wheelLogFrame(0x24, byteArrayOf(0x01, 0x00))))
        assertFalse(protocol.matchesQueryResponse(bms1Query, wheelLogFrame(0x25, byteArrayOf(0x01, 0x00))))
        assertTrue(protocol.matchesQueryResponse(params1Query, wheelLogFrame(0x7D, byteArrayOf(0x66, 0x08))))
        assertFalse(protocol.matchesQueryResponse(params1Query, wheelLogFrame(0xC6, byteArrayOf(0x03))))
    }

    private fun wheelLogFrame(parameter: Int, payload: ByteArray): ByteArray {
        return byteArrayOf(
            0x5A,
            0xA5.toByte(),
            payload.size.toByte(),
            0x14,
            0x3E,
            0x04,
            parameter.toByte()
        ) + payload + byteArrayOf(0x00, 0x00)
    }

    private fun writeShortLE(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun writeSignedShortLE(target: ByteArray, offset: Int, value: Int) {
        writeShortLE(target, offset, value and 0xFFFF)
    }

    private fun writeIntLE(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value shr 8) and 0xFF).toByte()
        target[offset + 2] = ((value shr 16) and 0xFF).toByte()
        target[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }
}
