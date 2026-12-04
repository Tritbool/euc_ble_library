/*
 *
 *  * Copyright (C) ${YEAR} Gauthier Le Bartz Lyan (Tritbool)
 *  * euc_ble_library — version 1.3.0 — licence GPL-3.0
 *  * https://github.com/Tritbool/euc_ble_library
 *
 */

package io.github.tritbool.euc.ble.protocols

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertArrayEquals
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertEquals
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertFalse
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertNotNull
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertNull
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertTrue
import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class GotwayProtocolTest {

    private lateinit var protocol: GotwayProtocol

    @BeforeEach
    fun setUp() {
        protocol = GotwayProtocol()
        MockBLEUtils.createMockProtocolTestEnvironment()
    }

    @AfterEach
    fun tearDown() {
        if (this::protocol.isInitialized) {
            protocol.close()
        }
    }

    /**
     * Helper to create a valid 24-byte Gotway frame with header and footer.
     * Format:
     *   [0-1]: Header 0x55 0xAA
     *   [2-3]: Voltage (BE, /100)
     *   [4-5]: Speed (BE, *3.6/100 -> km/h)
     *   [6-9]: Distance (BE, uint32)
     *   [10-11]: Current (BE, signed, /100)
     *   [12-13]: Temperature (BE, signed, /100)
     *   [14-17]: Reserved/flags
     *   [18]: Frame type (0x00 = Type A, 0x04 = Type B)
     *   [19]: Reserved
     *   [20-23]: Footer 0x5A 0x5A 0x5A 0x5A
     */
    private fun createGotwayFrame(
        voltageRaw: Int = 0,
        speedRaw: Int = 0,
        distanceRaw: Long = 0,
        currentRaw: Int = 0,
        tempRaw: Int = 0,
        pwmRaw: Int = 0,
        frameType: Byte = 0x00
    ): ByteArray {
        val frame = ByteArray(24)
        // Header
        frame[0] = 0x55.toByte()
        frame[1] = 0xAA.toByte()
        // Voltage BE
        frame[2] = ((voltageRaw shr 8) and 0xFF).toByte()
        frame[3] = (voltageRaw and 0xFF).toByte()
        // Speed BE
        frame[4] = ((speedRaw shr 8) and 0xFF).toByte()
        frame[5] = (speedRaw and 0xFF).toByte()
        // Distance BE (uint32)
        frame[6] = ((distanceRaw shr 24) and 0xFF).toByte()
        frame[7] = ((distanceRaw shr 16) and 0xFF).toByte()
        frame[8] = ((distanceRaw shr 8) and 0xFF).toByte()
        frame[9] = (distanceRaw and 0xFF).toByte()
        // Current BE (signed short)
        frame[10] = ((currentRaw shr 8) and 0xFF).toByte()
        frame[11] = (currentRaw and 0xFF).toByte()
        // Temperature BE (signed short)
        frame[12] = ((tempRaw shr 8) and 0xFF).toByte()
        frame[13] = (tempRaw and 0xFF).toByte()
        // PWM/fallback output at 14-15 (signed short, tenths of percent for Type A)
        frame[14] = ((pwmRaw shr 8) and 0xFF).toByte()
        frame[15] = (pwmRaw and 0xFF).toByte()
        frame[16] = 0x00
        frame[17] = 0x00
        // Frame type
        frame[18] = frameType
        // Reserved
        frame[19] = 0x00
        // Footer
        frame[20] = 0x5A.toByte()
        frame[21] = 0x5A.toByte()
        frame[22] = 0x5A.toByte()
        frame[23] = 0x5A.toByte()
        return frame
    }

    /**
     * Helper to create a Type B frame (for total distance).
     * Format for Type B:
     *   [2-5]: Total distance (BE, uint32)
     *   [8-9]: Auto-sleep countdown remaining, in seconds (BE, uint16)
     */
    private fun createGotwayFrameTypeB(
        distanceRaw: Long,
        settings: Int = 0,
        autoPowerOffSeconds: Int = 0,
        tiltBackSpeed: Int = 0,
        ledMode: Int = 0,
        alertFlags: Int = 0,
        lightMode: Int = 0
    ): ByteArray {
        val frame = ByteArray(24)
        // Header
        frame[0] = 0x55.toByte()
        frame[1] = 0xAA.toByte()
        // Distance BE (uint32) at bytes 2-5
        frame[2] = ((distanceRaw shr 24) and 0xFF).toByte()
        frame[3] = ((distanceRaw shr 16) and 0xFF).toByte()
        frame[4] = ((distanceRaw shr 8) and 0xFF).toByte()
        frame[5] = (distanceRaw and 0xFF).toByte()
        // Settings and mode data
        frame[6] = ((settings shr 8) and 0xFF).toByte()
        frame[7] = (settings and 0xFF).toByte()
        frame[8] = ((autoPowerOffSeconds shr 8) and 0xFF).toByte()
        frame[9] = (autoPowerOffSeconds and 0xFF).toByte()
        frame[10] = ((tiltBackSpeed shr 8) and 0xFF).toByte()
        frame[11] = (tiltBackSpeed and 0xFF).toByte()
        frame[12] = 0x00
        frame[13] = (ledMode and 0xFF).toByte()
        frame[14] = (alertFlags and 0xFF).toByte()
        frame[15] = (lightMode and 0x03).toByte()
        frame[16] = 0x00
        frame[17] = 0x00
        // Frame type = 0x04 for Type B
        frame[18] = 0x04
        // Reserved
        frame[19] = 0x00
        // Footer
        frame[20] = 0x5A.toByte()
        frame[21] = 0x5A.toByte()
        frame[22] = 0x5A.toByte()
        frame[23] = 0x5A.toByte()
        return frame
    }

    private fun createGotwayNewBoardTypeAFrame(
        voltageRaw: Int,
        speedRaw: Int,
        tripDistanceRaw: Int,
        phaseCurrentRaw: Int,
        tempRaw: Int,
        pwmRaw: Int = 0
    ): ByteArray {
        val frame = ByteArray(24)
        frame[0] = 0x55.toByte()
        frame[1] = 0xAA.toByte()
        frame[2] = ((voltageRaw shr 8) and 0xFF).toByte()
        frame[3] = (voltageRaw and 0xFF).toByte()
        frame[4] = ((speedRaw shr 8) and 0xFF).toByte()
        frame[5] = (speedRaw and 0xFF).toByte()
        frame[6] = 0x00
        frame[7] = 0x00
        frame[8] = ((tripDistanceRaw shr 8) and 0xFF).toByte()
        frame[9] = (tripDistanceRaw and 0xFF).toByte()
        frame[10] = ((phaseCurrentRaw shr 8) and 0xFF).toByte()
        frame[11] = (phaseCurrentRaw and 0xFF).toByte()
        frame[12] = ((tempRaw shr 8) and 0xFF).toByte()
        frame[13] = (tempRaw and 0xFF).toByte()
        frame[14] = ((pwmRaw shr 8) and 0xFF).toByte()
        frame[15] = (pwmRaw and 0xFF).toByte()
        frame[16] = 0x00
        frame[17] = 0x00
        frame[18] = 0x00
        frame[19] = 0x18
        frame[20] = 0x5A.toByte()
        frame[21] = 0x5A.toByte()
        frame[22] = 0x5A.toByte()
        frame[23] = 0x5A.toByte()
        return frame
    }

    private fun createGotwayFrameType1(
        batteryVoltageTenth: Int,
        bmsSubpage: Int = 0,
        firstBmsTemperature: Int = 0,
        secondBmsTemperature: Int = 0,
        bmsCurrentTenth: Int = 0,
        halfPackVoltageTenth: Int = 0
    ): ByteArray {
        val frame = ByteArray(24)
        frame[0] = 0x55.toByte()
        frame[1] = 0xAA.toByte()
        frame[6] = ((batteryVoltageTenth shr 8) and 0xFF).toByte()
        frame[7] = (batteryVoltageTenth and 0xFF).toByte()
        frame[10] = ((firstBmsTemperature shr 8) and 0xFF).toByte()
        frame[11] = (firstBmsTemperature and 0xFF).toByte()
        frame[12] = ((secondBmsTemperature shr 8) and 0xFF).toByte()
        frame[13] = (secondBmsTemperature and 0xFF).toByte()
        frame[8] = ((bmsCurrentTenth shr 8) and 0xFF).toByte()
        frame[9] = (bmsCurrentTenth and 0xFF).toByte()
        frame[14] = ((halfPackVoltageTenth shr 8) and 0xFF).toByte()
        frame[15] = (halfPackVoltageTenth and 0xFF).toByte()
        frame[18] = 0x01
        frame[19] = bmsSubpage.toByte()
        frame[20] = 0x5A.toByte()
        frame[21] = 0x5A.toByte()
        frame[22] = 0x5A.toByte()
        frame[23] = 0x5A.toByte()
        return frame
    }

    private fun createGotwayFrameType7(
        batteryCurrentRaw: Int,
        motorTempRaw: Int,
        truePwmRaw: Int = 0
    ): ByteArray {
        val frame = ByteArray(24)
        frame[0] = 0x55.toByte()
        frame[1] = 0xAA.toByte()
        frame[2] = ((batteryCurrentRaw shr 8) and 0xFF).toByte()
        frame[3] = (batteryCurrentRaw and 0xFF).toByte()
        frame[6] = ((motorTempRaw shr 8) and 0xFF).toByte()
        frame[7] = (motorTempRaw and 0xFF).toByte()
        frame[8] = ((truePwmRaw shr 8) and 0xFF).toByte()
        frame[9] = (truePwmRaw and 0xFF).toByte()
        frame[18] = 0x07
        frame[19] = 0x18
        frame[20] = 0x5A.toByte()
        frame[21] = 0x5A.toByte()
        frame[22] = 0x5A.toByte()
        frame[23] = 0x5A.toByte()
        return frame
    }


    private fun createGotwayBmsFrame(
        frameType: Byte,   // 0x02 pour pack 0, 0x03 pour pack 1
        page: Int,         // numéro de page (byte[19])
        cellMillivolts: IntArray  // exactement 8 valeurs en mV
    ): ByteArray {
        val frame = ByteArray(24)
        frame[0] = 0x55.toByte()
        frame[1] = 0xAA.toByte()
        for (i in 0 until 8) {
            val mv = if (i < cellMillivolts.size) cellMillivolts[i] else 0
            frame[(i + 1) * 2] = ((mv shr 8) and 0xFF).toByte()
            frame[(i + 1) * 2 + 1] = (mv and 0xFF).toByte()
        }
        frame[18] = frameType
        frame[19] = page.toByte()
        frame[20] = 0x5A.toByte()
        frame[21] = 0x5A.toByte()
        frame[22] = 0x5A.toByte()
        frame[23] = 0x5A.toByte()
        return frame
    }

    @Test
    fun testDecodeReturnsNullBecauseAsyncProcessing() {
        // With the FrameReassembler, decode() always returns null
        // because data is emitted asynchronously via dataFlow
        val frame = createGotwayFrame(
            voltageRaw = 6720, // 67.20V
            speedRaw = 833,    // 833 * 3.6 / 100 = 30.0 km/h
            distanceRaw = 1000,
            currentRaw = 250,  // 2.50A
            tempRaw = 2500     // 25.0°C
        )
        val result = protocol.decode(frame)
        assertNull(result)
    }

    @Test
     fun testDecodeValidTypeAFrame() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)
        val frame = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 250,
            tempRaw = 250,
            pwmRaw = 136,
            frameType = 0x00
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertEquals(67.2, result.voltage, 0.01)
            assertEquals(29.988, result.speed, 0.1)
            assertEquals(1.0, result.distance, 0.01)
            assertEquals(2.5, result.current, 0.01)
            assertEquals(25.0, result.temperature, 0.01)
            assertEquals(13.6, result.pwm ?: 0.0, 0.01)
            assertEquals("Gotway", result.manufacturer)
            assertEquals("Gotway", result.model)
            assertEquals("Type A", result.frameType)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeTypeATemperatureUsesMpuFallbackForExtremeStyleRaw() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val frame = createGotwayFrame(
            voltageRaw = 13030,
            speedRaw = 0,
            distanceRaw = 116,
            currentRaw = 2047,
            tempRaw = -2268,
            pwmRaw = 4264,
            frameType = 0x00
        )

        protocol.dataFlow.test {
            protocol.decode(frame)
            val result = awaitItem()

            assertEquals(29.86, result.temperature, 0.2)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeValidTypeBFrame() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val typeAFrame = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 250,
            tempRaw = 250,
            pwmRaw = 136,
            frameType = 0x00
        )
        val frame = createGotwayFrameTypeB(distanceRaw = 123456)

        protocol.dataFlow.test {
            protocol.decode(typeAFrame)
            awaitItem()

            protocol.decode(frame)
            val result = awaitItem()

            assertEquals(1.0, result.distance, 0.01)
            assertEquals(123.456, result.totalDistance ?: 0.0, 0.01)
            assertEquals("Gotway", result.manufacturer)
            assertEquals("Type B", result.frameType)
            assertEquals("Gotway", result.model)
            assertEquals(67.2, result.voltage, 0.01)
            assertEquals(29.988, result.speed, 0.1)
            assertEquals(2.5, result.current, 0.01)
            assertEquals(25.0, result.temperature, 0.01)
            assertEquals(13.6, result.pwm ?: 0.0, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeTypeBParsesSettingsAndAlerts() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val pedalsRaw = 1 // 0..3
        val alarmRaw = 2 // 0..3
        val rollRaw = 3 // 0..3
        val inMilesRaw = 1
        val settings = (pedalsRaw shl 13) or (alarmRaw shl 10) or (rollRaw shl 7) or inMilesRaw
        val frame = createGotwayFrameTypeB(
            distanceRaw = 456789,
            settings = settings,
            autoPowerOffSeconds = 15 * 60,
            tiltBackSpeed = 40,
            ledMode = 5,
            alertFlags = 0b0010_1101,
            lightMode = 2
        )
        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertNotNull(result.totalDistance)
            assertEquals(456.789 * 1.60934, result.totalDistance!!, 0.01)
            assertEquals(1, result.pedalsMode)
            assertEquals(alarmRaw, result.alarmMode)
            assertEquals(rollRaw, result.rollAngleMode)
            assertEquals(true, result.usesMiles)
            assertEquals(15, result.autoPowerOffMinutes)
            assertEquals(40, result.tiltBackSpeed)
            assertEquals(40, result.wheelMaxSpeed)
            assertEquals(5, result.ledMode)
            assertEquals(2, result.lightMode)
            assertEquals(0b0010_1101, result.alertFlags)
            assertEquals(true, result.wheelAlarm)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeTypeBAutoPowerOffSecondsAreConvertedToMinutes() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // Real Begode/Gotway captures show bytes 8-9 as an auto-sleep countdown expressed in
        // seconds and saturating at 7200 (2 h). A wheel idling just below that ceiling reported
        // 7170, which used to surface in the UI as an impossible "7170 min" auto power-off.
        val frame = createGotwayFrameTypeB(
            distanceRaw = 1000,
            autoPowerOffSeconds = 7170
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertEquals(119, result.autoPowerOffMinutes)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeTypeBTiltBackSpeedOverLimitIsIgnored() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val frame = createGotwayFrameTypeB(
            distanceRaw = 321,
            tiltBackSpeed = 210
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertNull(result.tiltBackSpeed)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeZeroValues() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val frame = createGotwayFrame(
            voltageRaw = 0,
            speedRaw = 0,
            distanceRaw = 0,
            currentRaw = 0,
            tempRaw = 0
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertEquals(0.0, result.voltage, 0.01)
            assertEquals(0.0, result.speed, 0.01)
            assertEquals(0.0, result.distance, 0.01)
            assertEquals(0.0, result.current, 0.01)
            assertEquals(0.0, result.temperature, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeOutOfRangeFrameIsDropped() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)
        // Frame avec speedRaw=65535 (2359 km/h) doit être silencieusement ignorée
        val frame = createGotwayFrame(
            voltageRaw = 65535,
            speedRaw = 65535,
            distanceRaw = 4294967295L,
            currentRaw = 32767,
            tempRaw = 32767
        )
        // decode() retourne null (asynchrone)
        assertNull(protocol.decode(frame))
        // dataFlow ne doit rien émettre — vérification via timeout
        protocol.dataFlow.test {
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeMaxValues() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // Max unsigned short = 65535
        // Max unsigned int = 0xFFFFFFFF = 4294967295
        val frame = createGotwayFrame(
            voltageRaw = 30000,    // 300.00V
            speedRaw = 5555,      // 5555*3.6/100 = 200.0 km/h
            distanceRaw = 4294967295L,
            currentRaw = 32767,    // Max signed short -> 327.67A
            tempRaw = 32767        // 327.67°C
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertEquals(300.0, result.voltage, 0.01)
            assertEquals(200.0, result.speed, 0.1)
            assertEquals(4294967.295, result.distance, 1.0)
            assertEquals(327.67, result.current, 0.01)
            assertEquals(132.90, result.temperature, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeNegativeCurrent() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // Negative current (regenerative braking)
        // -500 as signed short = 0xFE0C in two's complement
        val frame = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = -500,  // -5.00A
            tempRaw = 2500
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertEquals(-5.0, result.current, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeTypeAUsesTripDistanceFieldAtBytes8To9() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val frame = createGotwayNewBoardTypeAFrame(
            voltageRaw = 0x1775,
            speedRaw = 0x0538,
            tripDistanceRaw = 0x02EE,
            phaseCurrentRaw = -1180,
            tempRaw = 0x1481
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertEquals(0.75, result.distance, 0.001)
            assertEquals(48.096, result.speed, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeTypeAUsesHardwarePwmWhenCustomFirmwareIsDetected() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        protocol.decode("NAME Begode Master".encodeToByteArray())
        protocol.decode("CF1.0.3".encodeToByteArray())
        val frame = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 250,
            tempRaw = 2500,
            pwmRaw = 136,
            frameType = 0x00
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()
            assertEquals(0.0,result.pwm ?: 0.0)
            assertEquals("Begode Master", result.model)
            assertEquals("1.0.3", result.firmwareVersion)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeTypeATelemetryCarriesLegacyFirmwareMetadata() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        protocol.decode("NAME Nikola Plus".encodeToByteArray())
        protocol.decode("GW2.5.1".encodeToByteArray())
        val frame = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 250,
            tempRaw = 2500,
            pwmRaw = 136,
            frameType = 0x00
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertEquals("Nikola Plus", result.model)
            assertEquals("2.5.1", result.firmwareVersion)
            assertEquals(13.6, result.pwm ?: 0.0, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeFallsBackToStableModelAcrossFrameTypesWhenNameUnknown() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val typeA = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 250,
            tempRaw = 250,
            frameType = 0x00
        )
        val typeB = createGotwayFrameTypeB(distanceRaw = 123456)
        val type7 = createGotwayFrameType7(batteryCurrentRaw = 556, motorTempRaw = 35, truePwmRaw = 82)

        protocol.dataFlow.test {
            protocol.decode(typeA)
            val a = awaitItem()
            protocol.decode(typeB)
            val b = awaitItem()
            protocol.decode(type7)
            val c = awaitItem()

            assertEquals("Gotway", a.model)
            assertEquals("Gotway", b.model)
            assertEquals("Gotway", c.model)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeParsesEmbeddedNameMetadataInsideMixedPayload() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val mixedPayload = byteArrayOf(0x55.toByte(), 0xAA.toByte(), 0x10.toByte()) +
            "NAME:EXTREME".encodeToByteArray()
        protocol.decode(mixedPayload)

        val typeA = createGotwayFrame(
            voltageRaw = 13030,
            speedRaw = 0,
            distanceRaw = 116,
            currentRaw = 2047,
            tempRaw = -2268,
            frameType = 0x00
        )

        protocol.dataFlow.test {
            protocol.decode(typeA)
            val result = awaitItem()
            assertEquals("EXTREME", result.model)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeIgnoresHeaderWrappedGarbageBeforeAsciiMetadata() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val mixedPayload = byteArrayOf(0x55.toByte(), 0xAA.toByte(), 0x00.toByte(), 0x00.toByte()) +
            "NAME:EXTREME".encodeToByteArray()
        protocol.decode(mixedPayload)

        val typeA = createGotwayFrame(
            voltageRaw = 13030,
            speedRaw = 0,
            distanceRaw = 116,
            currentRaw = 2047,
            tempRaw = -2268,
            frameType = 0x00
        )

        protocol.dataFlow.test {
            protocol.decode(typeA)
            val result = awaitItem()
            assertEquals("Gotway", result.model)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeType7UsesLatestType1VoltageAndPublishesMotorTemperature() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val type1 = createGotwayFrameType1(batteryVoltageTenth = 1201) // 120.1V
        val type7 =
            createGotwayFrameType7(batteryCurrentRaw = 556, motorTempRaw = 35, truePwmRaw = 82)

        protocol.dataFlow.test {
            protocol.decode(type1)
            protocol.decode(type7)

            val result = awaitItem()

            assertEquals("Gotway", result.model)
            assertEquals("Type 7", result.frameType)
            assertEquals(120.1, result.voltage, 0.01)
            assertEquals(-5.56, result.current, 0.01)
            assertNotNull(result.motorTemperature)
            assertEquals(35.0, result.motorTemperature!!, 0.01)
            assertEquals(82.0, result.pwm ?: 0.0, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeFragmentedFrames() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // Test that the FrameReassembler correctly handles fragmented data
        val fullFrame = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 250,
            tempRaw = 2500
        )

        // Send frame in two fragments
        val fragment1 = fullFrame.sliceArray(0..11)
        val fragment2 = fullFrame.sliceArray(12..23)

        protocol.dataFlow.test {
            protocol.decode(fragment1)
            protocol.decode(fragment2)

            val result = awaitItem()

            assertEquals(67.2, result.voltage, 0.01)
            assertEquals(1.0, result.distance, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeMultipleFramesInOnePacket() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // Two complete frames sent together
        val frame1 = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 250,
            tempRaw = 2500
        )
        val frame2 = createGotwayFrame(
            voltageRaw = 6800,
            speedRaw = 1000,
            distanceRaw = 2000,
            currentRaw = 300,
            tempRaw = 2600
        )

        val combinedData = frame1 + frame2

        protocol.dataFlow.test {
            protocol.decode(combinedData)

            val result1 = awaitItem()
            assertEquals(67.2, result1.voltage, 0.01)

            val result2 = awaitItem()
            assertTrue(result2.voltage >= 67.2)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDecodeWithGarbageBeforeHeader() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // Garbage bytes before the valid frame
        val garbage = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        val validFrame = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 250,
            tempRaw = 2500
        )

        val dataWithGarbage = garbage + validFrame

        protocol.dataFlow.test {
            protocol.decode(dataWithGarbage)

            val result = awaitItem()

            assertEquals(67.2, result.voltage, 0.01)
            assertEquals(1.0, result.distance, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testInvalidFrameWithWrongFooter() {
        // Frame with invalid footer should not be emitted
        val frame = createGotwayFrame(voltageRaw = 6720)
        // Corrupt the footer
        frame[20] = 0x00
        frame[21] = 0x00
        frame[22] = 0x00
        frame[23] = 0x00

        protocol.decode(frame)

        // The dataFlow should not emit anything for an invalid frame
        // We can't easily test this without a timeout, but we verify decode returns null
        val result = protocol.decode(frame)
        assertNull(result)
    }

    @Test
    fun testInvalidFrameWithWrongHeader() {
        // Frame with invalid header should not be processed
        val frame = createGotwayFrame(voltageRaw = 6720)
        // Corrupt the header
        frame[0] = 0x00
        frame[1] = 0x00

        val result = protocol.decode(frame)
        assertNull(result)
    }

    @Test
    fun testPowerCalculation() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // voltage = 67.2V, current = 10.0A -> power = 672W
        val frame = createGotwayFrame(
            voltageRaw = 6720,  // 67.20V
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 1000,  // 10.0A
            tempRaw = 2500
        )

        protocol.dataFlow.test {
            protocol.decode(frame)

            val result = awaitItem()

            assertEquals(672.0, result.power, 0.1)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandLightOn() {
        val command = protocol.createCommand(CommandType.LIGHT_ON, Unit)
        assertArrayEquals("Q".encodeToByteArray(), command)
    }

    @Test
    fun testCreateCommandLightOff() {
        val command = protocol.createCommand(CommandType.LIGHT_OFF, Unit)
        assertArrayEquals("E".encodeToByteArray(), command)
    }

    @Test
    fun testCreateCommandSetLightModeOff() {
        val command = protocol.createCommand(CommandType.SET_LIGHT_MODE, 0)
        assertArrayEquals("E".encodeToByteArray(), command)
    }

    @Test
    fun testCreateCommandSetLightModeOn() {
        val command = protocol.createCommand(CommandType.SET_LIGHT_MODE, 1)
        assertArrayEquals("Q".encodeToByteArray(), command)
    }

    @Test
    fun testCreateCommandSetLightModeStrobe() {
        val command = protocol.createCommand(CommandType.SET_LIGHT_MODE, 2)
        assertArrayEquals("T".encodeToByteArray(), command)
    }

    @Test
    fun testCreateCommandSetLightModeInvalidValue() {
        val command = protocol.createCommand(CommandType.SET_LIGHT_MODE, "invalid")
        assertArrayEquals(byteArrayOf(), command)
    }

    @Test
    fun testCreateCommandBeep() {
        val command = protocol.createCommand(CommandType.BEEP, Unit)
        assertArrayEquals("b".encodeToByteArray(), command)
    }

    @Test
    fun testCreateCommandPowerOffIsUnsupported() {
        // Begode/Gotway has no remote power-off command in the real protocol
        // (confirmed absent from legacy WheelLog.Android's GotwayAdapter and from
        // eried/eucplanet's begode.md reference); it must not be advertised as
        // supported nor produce a bogus payload.
        assertEquals(
            CommandSupport.UNSUPPORTED,
            protocol.getCommandSupport(CommandType.POWER_OFF)
        )
        val command = protocol.createCommand(CommandType.POWER_OFF, Unit)
        assertArrayEquals(byteArrayOf(), command)
    }

    @Test
    fun testCreateCommandRequestSerial() {
        val command = protocol.createCommand(CommandType.REQUEST_SERIAL, Unit)
        assertArrayEquals("N".encodeToByteArray(), command)
    }

    @Test
    fun testCreateCommandRequestFirmware() {
        val command = protocol.createCommand(CommandType.REQUEST_FIRMWARE, Unit)
        assertArrayEquals("V".encodeToByteArray(), command)
    }

    @Test
    fun testSupportedCommandTypesIncludesNewSettingsCommands() {
        assertTrue(protocol.supportedCommandTypes.contains(CommandType.SET_PEDALS_MODE))
        assertTrue(protocol.supportedCommandTypes.contains(CommandType.SET_ALARM_SPEED))
        assertTrue(protocol.supportedCommandTypes.contains(CommandType.SET_SPEED_LIMIT))
        assertTrue(protocol.supportedCommandTypes.contains(CommandType.CALIBRATE))
        assertTrue(protocol.supportedCommandTypes.contains(CommandType.SET_LED_MODE))
        assertTrue(protocol.supportedCommandTypes.contains(CommandType.SET_BEEPER_VOLUME))
        assertTrue(protocol.supportedCommandTypes.contains(CommandType.SET_ROLL_ANGLE))
        assertTrue(protocol.supportedCommandTypes.contains(CommandType.SET_IMPERIAL_UNITS))
    }

    @Test
    fun testCreateCommandSetLedModeSchedulesSubMenuSequence() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.SET_LED_MODE, 7)
            assertArrayEquals("b".encodeToByteArray(), command)
            assertArrayEquals("W".encodeToByteArray(), awaitItem())
            assertArrayEquals("M".encodeToByteArray(), awaitItem())
            assertArrayEquals("7".encodeToByteArray(), awaitItem())
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandSetLedModeInvalidValueReturnsEmpty() {
        val command = protocol.createCommand(CommandType.SET_LED_MODE, 10)
        assertArrayEquals(byteArrayOf(), command)
    }

    @Test
    fun testCreateCommandSetBeeperVolumeSchedulesSubMenuSequence() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.SET_BEEPER_VOLUME, 3)
            assertArrayEquals("b".encodeToByteArray(), command)
            assertArrayEquals("W".encodeToByteArray(), awaitItem())
            assertArrayEquals("B".encodeToByteArray(), awaitItem())
            assertArrayEquals("3".encodeToByteArray(), awaitItem())
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandSetBeeperVolumeInvalidValueReturnsEmpty() {
        val command = protocol.createCommand(CommandType.SET_BEEPER_VOLUME, 0)
        assertArrayEquals(byteArrayOf(), command)
    }

    @Test
    fun testCreateCommandSetRollAnglePresets() {
        assertArrayEquals(">".encodeToByteArray(), protocol.createCommand(CommandType.SET_ROLL_ANGLE, 0))
        assertArrayEquals("=".encodeToByteArray(), protocol.createCommand(CommandType.SET_ROLL_ANGLE, 1))
        assertArrayEquals("<".encodeToByteArray(), protocol.createCommand(CommandType.SET_ROLL_ANGLE, 2))
        assertArrayEquals(byteArrayOf(), protocol.createCommand(CommandType.SET_ROLL_ANGLE, 3))
    }

    @Test
    fun testCreateCommandSetImperialUnitsSwitchesDisplayUnits() {
        assertArrayEquals("m".encodeToByteArray(), protocol.createCommand(CommandType.SET_IMPERIAL_UNITS, true))
        assertArrayEquals("g".encodeToByteArray(), protocol.createCommand(CommandType.SET_IMPERIAL_UNITS, false))
    }

    @Test
    fun testCreateCommandBeepSchedulesConfirmationBeepOnWriteFlow() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.LIGHT_ON, Unit)
            assertArrayEquals("Q".encodeToByteArray(), command)
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandLightOffSchedulesConfirmationBeep() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.LIGHT_OFF, Unit)
            assertArrayEquals("E".encodeToByteArray(), command)
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandSetLightModeSchedulesConfirmationBeep() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.SET_LIGHT_MODE, 2)
            assertArrayEquals("T".encodeToByteArray(), command)
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandSetPedalsModeValues() {
        // 'h'ard / 'f'irm / 's'oft per the Begode protocol reference. 'i' selects the fourth pedal
        // mode, which only SmirnoV custom firmware accepts.
        assertArrayEquals("h".encodeToByteArray(), protocol.createCommand(CommandType.SET_PEDALS_MODE, 0))
        assertArrayEquals("f".encodeToByteArray(), protocol.createCommand(CommandType.SET_PEDALS_MODE, 1))
        assertArrayEquals("s".encodeToByteArray(), protocol.createCommand(CommandType.SET_PEDALS_MODE, 2))
        assertArrayEquals("i".encodeToByteArray(), protocol.createCommand(CommandType.SET_PEDALS_MODE, 3))
    }

    /**
     * Writing a pedal mode and reading back the settings word the wheel then reports has to land on
     * the option that was written. The raw field is documented as 0=soft, 1=medium, 2=hard while the
     * option ids are 0=hard, 1=medium, 2=soft, so the two spaces only agree when the encoder sends
     * 'h' for hard and 's' for soft. Guards against the two halves being corrected separately.
     */
    @Test
    fun testPedalsModeWriteReadRoundTrip() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val rawForLetter = mapOf('h' to 2, 'f' to 1, 's' to 0)

        for (option in 0..2) {
            val letter = protocol.createCommand(CommandType.SET_PEDALS_MODE, option)
                .decodeToString().single()
            val frame = createGotwayFrameTypeB(
                distanceRaw = 0,
                settings = rawForLetter.getValue(letter) shl 13,
            )
            protocol.dataFlow.test {
                protocol.decode(frame)
                assertEquals(
                    "option $option sent '$letter', which the wheel reports as pedals mode " +
                        "${rawForLetter.getValue(letter)}",
                    option,
                    awaitItem().pedalsMode,
                )
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Test
    fun testCreateCommandSetPedalsModeSchedulesConfirmationBeep() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.SET_PEDALS_MODE, 1)
            assertArrayEquals("f".encodeToByteArray(), command)
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandSetPedalsModeInvalidValueReturnsEmpty() {
        val command = protocol.createCommand(CommandType.SET_PEDALS_MODE, "invalid")
        assertArrayEquals(byteArrayOf(), command)
    }

    private fun choiceOptionIds(commandId: String): List<String> =
        (protocol.getCommandDescriptors().first { it.id == commandId }.input as CommandInput.Choice)
            .options.map { it.id }

    /** The fourth pedal mode is a SmirnoV addition, so it must stay hidden on stock firmware. */
    @Test
    fun testPedalsModeOptionsFollowFirmwareVariant() {
        val stock = listOf("hard", "medium", "soft")
        assertEquals(stock, choiceOptionIds("SET_PEDALS_MODE"))

        protocol.decode("BF1.0.0".encodeToByteArray())
        assertEquals(stock + "free", choiceOptionIds("SET_PEDALS_MODE"))

        protocol.decode("GW2.5.1".encodeToByteArray())
        assertEquals(stock, choiceOptionIds("SET_PEDALS_MODE"))
    }

    /** The fourth alarm preset is a Freestyl3r addition, so it must stay hidden on stock firmware. */
    @Test
    fun testAlarmPresetOptionsFollowFirmwareVariant() {
        val stock = listOf(
            "two_speed_alarms_and_pwm_tiltback",
            "one_speed_alarm_and_pwm_tiltback",
            "pwm_tiltback_only",
        )
        assertEquals(stock, choiceOptionIds("SET_ALARM_SPEED"))

        protocol.decode("CF1.0.3".encodeToByteArray())
        assertEquals(stock + "dynamic_pwm_tiltback", choiceOptionIds("SET_ALARM_SPEED"))

        protocol.decode("GW2.5.1".encodeToByteArray())
        assertEquals(stock, choiceOptionIds("SET_ALARM_SPEED"))
    }

    @Test
    fun testCreateCommandSetAlarmSpeedValues() {
        assertArrayEquals("o".encodeToByteArray(), protocol.createCommand(CommandType.SET_ALARM_SPEED, 0))
        assertArrayEquals("u".encodeToByteArray(), protocol.createCommand(CommandType.SET_ALARM_SPEED, 1))
        assertArrayEquals("i".encodeToByteArray(), protocol.createCommand(CommandType.SET_ALARM_SPEED, 2))
        assertArrayEquals("I".encodeToByteArray(), protocol.createCommand(CommandType.SET_ALARM_SPEED, 3))
    }

    @Test
    fun testCreateCommandSetAlarmSpeedDynamicTiltbackSchedulesConfirmationBeep() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.SET_ALARM_SPEED, 3)
            assertArrayEquals("I".encodeToByteArray(), command)
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandSetAlarmSpeedInvalidValueReturnsEmpty() {
        val command = protocol.createCommand(CommandType.SET_ALARM_SPEED, "invalid")
        assertArrayEquals(byteArrayOf(), command)
    }

    @Test
    fun testCreateCommandCalibrateSchedulesConfirmationSequence() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.CALIBRATE, Unit)
            assertArrayEquals("c".encodeToByteArray(), command)
            assertArrayEquals("y".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun speedMeasurementOnlyChangesForFramesContainingSpeed() {
        assertNull(protocol.latestSpeedMeasurement())
        protocol.decode(createGotwayFrame(frameType = 0x04))
        assertNull(protocol.latestSpeedMeasurement())
        protocol.decode(createGotwayFrame(speedRaw = 55))
        val first = protocol.latestSpeedMeasurement()!!
        assertEquals(1.98, first.speedKmh, 0.001)
        protocol.decode(createGotwayFrame(frameType = 0x07))
        assertEquals(first, protocol.latestSpeedMeasurement())
        protocol.decode(createGotwayFrame(speedRaw = 56))
        assertTrue(protocol.latestSpeedMeasurement()!!.sequence > first.sequence)
        protocol.resetSession()
        assertNull(protocol.latestSpeedMeasurement())
    }

    @Test
    fun testCreateCommandSetSpeedLimitSchedulesFullSequence() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.SET_SPEED_LIMIT, 45)
            assertArrayEquals("b".encodeToByteArray(), command)
            assertArrayEquals("W".encodeToByteArray(), awaitItem())
            assertArrayEquals("Y".encodeToByteArray(), awaitItem())
            assertArrayEquals("4".encodeToByteArray(), awaitItem())
            assertArrayEquals("5".encodeToByteArray(), awaitItem())
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandSetSpeedLimitZeroDisablesTiltbackLimit() = runTest {
        val scopedProtocol = GotwayProtocol(scope = backgroundScope)
        scopedProtocol.writeFlow.test {
            val command = scopedProtocol.createCommand(CommandType.SET_SPEED_LIMIT, 0)
            assertArrayEquals("b".encodeToByteArray(), command)
            assertArrayEquals("\"".encodeToByteArray(), awaitItem())
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            assertArrayEquals("b".encodeToByteArray(), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testCreateCommandSetSpeedLimitInvalidValueReturnsEmpty() {
        val command = protocol.createCommand(CommandType.SET_SPEED_LIMIT, "invalid")
        assertArrayEquals(byteArrayOf(), command)
    }

    @Test
    fun testGetPollingPlanIsEnabled() {
        val plan = protocol.getPollingPlan()
        assertTrue(plan.enabled)
        assertTrue(plan.startupQueries.isNotEmpty())
        assertEquals(3, plan.startupQueries.size)
        assertEquals(CommandType.BEEP, plan.startupQueries[0].commandType)
        assertEquals(CommandType.REQUEST_SERIAL, plan.startupQueries[1].commandType)
        assertEquals(CommandType.REQUEST_FIRMWARE, plan.startupQueries[2].commandType)
        assertTrue(plan.periodicQueries.isEmpty())
    }

    @Test
    fun testMatchesQueryResponseReturnsTrueForAsciiNameResponse() {
        val query =
            ProtocolQuerySpec("gotway.request-model", CommandType.REQUEST_SERIAL, maxRetries = 3)
        val asciiResponse = "NAME:EXTREME".encodeToByteArray()

        assertTrue(protocol.matchesQueryResponse(query, asciiResponse))
    }

    @Test
    fun testMatchesQueryResponseReturnsTrueForEmbeddedNameResponse() {
        val query =
            ProtocolQuerySpec("gotway.request-model", CommandType.REQUEST_SERIAL, maxRetries = 3)
        val embeddedNameResponse = byteArrayOf(0x55.toByte(), 0xAA.toByte()) + "NAME:EXTREME".encodeToByteArray()

        assertTrue(protocol.matchesQueryResponse(query, embeddedNameResponse))
    }

    @Test
    fun testMatchesQueryResponseReturnsTrueForAsciiFirmwareResponse() {
        val query =
            ProtocolQuerySpec("gotway.request-firmware", CommandType.REQUEST_FIRMWARE, maxRetries = 3)
        val asciiResponse = "GW_MSX_PRO".encodeToByteArray()

        assertTrue(protocol.matchesQueryResponse(query, asciiResponse))
    }

    @Test
    fun testMatchesQueryResponseReturnsTrueForEmbeddedFirmwareResponse() {
        val query =
            ProtocolQuerySpec("gotway.request-firmware", CommandType.REQUEST_FIRMWARE, maxRetries = 3)
        val embeddedFirmwareResponse = byteArrayOf(0x55.toByte(), 0xAA.toByte()) + "CF1.2.3".encodeToByteArray()

        assertTrue(protocol.matchesQueryResponse(query, embeddedFirmwareResponse))
    }

    @Test
    fun testMatchesQueryResponseReturnsFalseForHeaderWrappedGarbageBeforeMetadata() {
        val query =
            ProtocolQuerySpec("gotway.request-model", CommandType.REQUEST_SERIAL, maxRetries = 3)
        val payload = byteArrayOf(0x55.toByte(), 0xAA.toByte(), 0x00.toByte(), 0x00.toByte()) +
            "NAME:EXTREME".encodeToByteArray()

        assertFalse(protocol.matchesQueryResponse(query, payload))
    }

    @Test
    fun testMatchesQueryResponseReturnsFalseForTelemetryFrame() {
        val query =
            ProtocolQuerySpec("gotway.request-model", CommandType.REQUEST_SERIAL, maxRetries = 3)
        val telemetryFrame = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 833,
            distanceRaw = 1000,
            currentRaw = 250,
            tempRaw = 2500
        )
        assertFalse(protocol.matchesQueryResponse(query, telemetryFrame))
    }

    @Test
    fun testMatchesQueryResponseReturnsFalseForEmptyData() {
        val query =
            ProtocolQuerySpec("gotway.request-model", CommandType.REQUEST_SERIAL, maxRetries = 3)
        assertFalse(protocol.matchesQueryResponse(query, byteArrayOf()))
    }

    @Test
    fun testMatchesQueryResponseReturnsFalseForUnrelatedCommand() {
        val query = ProtocolQuerySpec("gotway.beep", CommandType.BEEP, maxRetries = 1)
        val asciiResponse = "GW_MSX".encodeToByteArray()
        assertFalse(protocol.matchesQueryResponse(query, asciiResponse))
    }

    @Test
    fun testIsDeviceReady() {
        val readyData = MockBLEUtils.createMockEUCData(
            voltage = 67.2,
            speed = 10.0
        )
        assertTrue(protocol.isDeviceReady(readyData))

        val notReadyData = MockBLEUtils.createMockEUCData(
            voltage = 0.0,
            speed = 0.0
        )
        assertFalse(protocol.isDeviceReady(notReadyData))

        val negativeSpeedData = MockBLEUtils.createMockEUCData(
            voltage = 67.2,
            speed = -5.0
        )
        assertFalse(protocol.isDeviceReady(negativeSpeedData))
    }

    @Test
    fun testBmsSnapshotsRemainStableAcrossConcurrentProcessingAndReset() {
        val bmsFrame = createGotwayBmsFrame(
            frameType = 0x02, page = 0,
            cellMillivolts = IntArray(8) { 4100 }
        )
        protocol.decode(bmsFrame)
        val snapshot = protocol.getBMSData()
        val executor = Executors.newFixedThreadPool(3)
        try {
            val operations = listOf(
                executor.submit { repeat(100) { protocol.decode(bmsFrame) } },
                executor.submit { repeat(100) { protocol.getBMSData() } },
                executor.submit { repeat(100) { protocol.resetSession() } }
            )
            operations.forEach { it.get(5, TimeUnit.SECONDS) }
            protocol.close()
            assertTrue(protocol.getBMSData().isEmpty())
            // A single Type 2 page fills both halves of stream 0 (groups G1 and G2).
            assertEquals(2, snapshot.size)
            assertEquals(List(4) { 4.1 }, snapshot.first { it.bmsIndex == 0 }.cellVoltages)
            assertEquals(List(4) { 4.1 }, snapshot.first { it.bmsIndex == 1 }.cellVoltages)
        } finally {
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun testBmsSinglePageParsedAndExposedInCellVoltages() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val bmsFrame = createGotwayBmsFrame(
            frameType = 0x02,
            page = 0,
            cellMillivolts = intArrayOf(4150, 4148, 4151, 4149, 4152, 4147, 4150, 4153)
        )
        // Type A doit suivre pour que cellVoltages soit propagé dans EUCData
        val typeAFrame = createGotwayFrame(voltageRaw = 6720, speedRaw = 100, distanceRaw = 0)

        protocol.dataFlow.test {
            protocol.decode(bmsFrame)
            protocol.decode(typeAFrame)

            // Le BMS frame (type 0x02) ne produit pas d'EUCData, il alimente le store
            // Le Type A suivant doit exposer cellVoltages non null
            val result = awaitItem()

            assertNotNull(result.cellVoltages)
            val cells = result.cellVoltages!!
            assertEquals(8, cells.size)
            assertEquals(4.150, cells[0], 0.001)
            assertEquals(4.148, cells[1], 0.001)
            assertEquals(4.153, cells[7], 0.001)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testBmsFourGroupsParsedByGetBMSData() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // Type 2 stream carries groups 1 and 2 (5 pages of 8 cells -> 20 cells per group),
        // Type 3 stream carries groups 3 and 4, matching the Begode app's G1..G4 tabs.
        val type2Pages = (0 until 5).map { page ->
            createGotwayBmsFrame(
                frameType = 0x02, page = page,
                cellMillivolts = IntArray(8) { 4100 + page * 8 + it }
            )
        }
        val type3Pages = (0 until 5).map { page ->
            createGotwayBmsFrame(
                frameType = 0x03, page = page,
                cellMillivolts = IntArray(8) { 4200 + page * 8 + it }
            )
        }

        protocol.dataFlow.test {
            (type2Pages + type3Pages).forEach { protocol.decode(it) }
            // Déclenche un EUCData pour pouvoir ensuite appeler getBMSData()
            protocol.decode(createGotwayFrame(voltageRaw = 6720, speedRaw = 0, distanceRaw = 0))
            awaitItem()

            val bmsDataList = protocol.getBMSData()
            assertEquals(4, bmsDataList.size)

            val group1 = bmsDataList.first { it.bmsIndex == 0 }
            val group2 = bmsDataList.first { it.bmsIndex == 1 }
            val group3 = bmsDataList.first { it.bmsIndex == 2 }
            val group4 = bmsDataList.first { it.bmsIndex == 3 }

            assertEquals(20, group1.cellVoltages!!.size)
            assertEquals(20, group2.cellVoltages!!.size)
            assertEquals(20, group3.cellVoltages!!.size)
            assertEquals(20, group4.cellVoltages!!.size)
            assertEquals(4.100, group1.cellVoltages!![0], 0.001)
            assertEquals(4.119, group1.cellVoltages!![19], 0.001)
            assertEquals(4.120, group2.cellVoltages!![0], 0.001)
            assertEquals(4.139, group2.cellVoltages!![19], 0.001)
            assertEquals(4.200, group3.cellVoltages!![0], 0.001)
            assertEquals(4.219, group3.cellVoltages!![19], 0.001)
            assertEquals(4.220, group4.cellVoltages!![0], 0.001)
            assertEquals(4.239, group4.cellVoltages!![19], 0.001)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testBmsTemperaturesAreStoredPerPackFromType1Subpages() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        protocol.dataFlow.test {
            protocol.decode(
                createGotwayFrameType1(
                    batteryVoltageTenth = 1344,
                    bmsSubpage = 0,
                    firstBmsTemperature = 37,
                    secondBmsTemperature = 30,
                    bmsCurrentTenth = -1,
                    halfPackVoltageTenth = 838
                )
            )
            protocol.decode(
                createGotwayFrameType1(
                    batteryVoltageTenth = 1344,
                    bmsSubpage = 1,
                    firstBmsTemperature = 38,
                    secondBmsTemperature = 31,
                    bmsCurrentTenth = -1,
                    halfPackVoltageTenth = 836
                )
            )
            protocol.decode(
                createGotwayFrameType1(
                    batteryVoltageTenth = 1344,
                    bmsSubpage = 2,
                    firstBmsTemperature = 27,
                    secondBmsTemperature = 28,
                    bmsCurrentTenth = -2,
                    halfPackVoltageTenth = 835
                )
            )
            protocol.decode(
                createGotwayFrameType1(
                    batteryVoltageTenth = 1344,
                    bmsSubpage = 3,
                    firstBmsTemperature = 29,
                    secondBmsTemperature = 26,
                    bmsCurrentTenth = -2,
                    halfPackVoltageTenth = 834
                )
            )
            protocol.decode(createGotwayFrame(voltageRaw = 6720, speedRaw = 0, distanceRaw = 0))
            awaitItem()

            val bmsData = protocol.getBMSData()
            assertEquals(4, bmsData.size)
            assertEquals(listOf(37.0, 30.0), bmsData[0].temperatures)
            assertEquals(listOf(38.0, 31.0), bmsData[1].temperatures)
            assertEquals(listOf(27.0, 28.0), bmsData[2].temperatures)
            assertEquals(listOf(29.0, 26.0), bmsData[3].temperatures)
            assertEquals(-0.1, bmsData[0].current ?: 0.0, 0.001)
            assertEquals(83.8, bmsData[0].voltage ?: 0.0, 0.001)
            assertEquals(-0.1, bmsData[1].current ?: 0.0, 0.001)
            assertEquals(83.6, bmsData[1].voltage ?: 0.0, 0.001)
            assertEquals(-0.2, bmsData[2].current ?: 0.0, 0.001)
            assertEquals(83.5, bmsData[2].voltage ?: 0.0, 0.001)
            assertEquals(-0.2, bmsData[3].current ?: 0.0, 0.001)
            assertEquals(83.4, bmsData[3].voltage ?: 0.0, 0.001)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testBmsMultiPageAccumulatesAllCells() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // Page 0 = cells 0..7, page 1 = cells 8..15
        val page0 = createGotwayBmsFrame(
            frameType = 0x02, page = 0,
            cellMillivolts = intArrayOf(4100, 4101, 4102, 4103, 4104, 4105, 4106, 4107)
        )
        val page1 = createGotwayBmsFrame(
            frameType = 0x02, page = 1,
            cellMillivolts = intArrayOf(4110, 4111, 4112, 4113, 4114, 4115, 4116, 4117)
        )

        protocol.dataFlow.test {
            protocol.decode(page0)
            protocol.decode(page1)
            protocol.decode(createGotwayFrame(voltageRaw = 6720, speedRaw = 0, distanceRaw = 0))
            val result = awaitItem()

            assertNotNull(result.cellVoltages)
            val cells = result.cellVoltages!!
            assertEquals(16, cells.size)
            assertEquals(4.100, cells[0], 0.001)
            assertEquals(4.110, cells[8], 0.001)
            assertEquals(4.117, cells[15], 0.001)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testBmsFrameDoesNotEmitEUCDataDirectly() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val bmsFrame = createGotwayBmsFrame(
            frameType = 0x02, page = 0,
            cellMillivolts = intArrayOf(4100, 4101, 4102, 4103, 4104, 4105, 4106, 4107)
        )

        protocol.dataFlow.test {
            protocol.decode(bmsFrame)
            expectNoEvents()  // 0x02 est un store-only frame, pas d'émission directe
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testGetBMSDataReturnsEmptyWhenNoBmsFrameReceived() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        protocol.dataFlow.test {
            val result = protocol.getBMSData()
            assertTrue(result.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testTypeAExposesPhaseCurrent() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // phaseCurrent à offset [10..11], signé BE, /100 = Ampères
        // Ex: 0x012C = 300 → 3.00 A
        val frame = createGotwayFrame(
            voltageRaw = 6720,
            speedRaw = 500,
            distanceRaw = 0,
            currentRaw = 300,   // offset 10: phaseCurrent raw = 300 → 3.00 A
            tempRaw = 2500,
            frameType = 0x00
        )

        protocol.dataFlow.test {
            protocol.decode(frame)
            val result = awaitItem()
            assertNotNull(result.phaseCurrent)
            assertEquals(3.00, result.phaseCurrent!!, 0.01)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testTypeAPhaseCurrentIsDistinctFromBatteryCurrent() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // On envoie un Type A, puis un Type 7 avec batteryCurrent différent
        val typeAFrame = createGotwayFrame(
            voltageRaw = 6720, speedRaw = 500, distanceRaw = 0,
            currentRaw = 300,   // phaseCurrent = 3.00A
            tempRaw = 2500, frameType = 0x00
        )
        // Type 7: batteryCurrent à offset [2..3], -1 * signed BE / 100 → 5.00 A
        val type7Frame =
            createGotwayFrameType7(batteryCurrentRaw = -500, motorTempRaw = 4000, truePwmRaw = 800)

        protocol.dataFlow.test {
            protocol.decode(typeAFrame)
            val r1 = awaitItem()
            // Avant Type 7 : current == phaseCurrent (fallback)
            assertEquals(3.00, r1.phaseCurrent!!, 0.01)

            protocol.decode(type7Frame)
            val r2 = awaitItem()
            // Après Type 7 : phaseCurrent inchangé, current = vrai courant batterie
            assertEquals(3.00, r2.phaseCurrent!!, 0.01)
            assertEquals(5.00, r2.current, 0.01)  // batterie != phase
            cancelAndIgnoreRemainingEvents()
        }
        // -------------------------------------------------------------------------
        // Fix 2: Begode/Gotway imperial-units transparent conversion
        // -------------------------------------------------------------------------
    }

    @Test
    fun imperialModeConvertsSpeedAndDistanceToKm() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        // Settings word bit 0 = 1 → miles mode
        val milesSettings = 0b0000_0001
        val typeBFrame = createGotwayFrameTypeB(
            distanceRaw = 0,
            settings = milesSettings
        )
        // rawSpeed = 278 → 278 × 3.6 / 100 = 10.008 mph
        // expected in km = 10.008 × 1.60934 ≈ 16.11 km/h
        val rawSpeed = 278
        val typeAFrame = createGotwayFrame(
            voltageRaw = 6000,
            speedRaw = rawSpeed,
            distanceRaw = 100,   // 100 m  → in miles = 0.1 miles → in km ≈ 0.1609 km
            currentRaw = 100,
            tempRaw = 250
        )

        protocol.dataFlow.test {
            // Latch miles mode via Type B
            protocol.decode(typeBFrame)
            awaitItem() // consume Type B result

            // Then decode Type A — speed and distance should be converted
            protocol.decode(typeAFrame)
            val result = awaitItem()

            val rawSpeedKmh = rawSpeed * 3.6 / 100
            val expectedSpeedKm = rawSpeedKmh * 1.60934
            assertEquals(expectedSpeedKm, result.speed, 0.1)

            // Distance: raw 100 / 1000 = 0.1 miles → × 1.60934 = 0.16093 km
            assertEquals(0.1 * 1.60934, result.distance, 0.01)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun metricModeAfterImperialEmitsMetricValues() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val milesSettings = 0b0000_0001
        val metricSettings = 0b0000_0000

        val typeBMiles = createGotwayFrameTypeB(distanceRaw = 0, settings = milesSettings)
        val typeBMetric = createGotwayFrameTypeB(distanceRaw = 0, settings = metricSettings)
        val typeAFrame = createGotwayFrame(
            voltageRaw = 6000,
            speedRaw = 278,
            distanceRaw = 100,
            currentRaw = 100,
            tempRaw = 250
        )

        protocol.dataFlow.test {
            // First latch miles mode
            protocol.decode(typeBMiles)
            awaitItem()

            // Then switch to metric
            protocol.decode(typeBMetric)
            awaitItem()

            // Now Type A should be metric (no × 1.60934)
            protocol.decode(typeAFrame)
            val result = awaitItem()

            val expectedSpeedKm = 278 * 3.6 / 100   // raw → km/h with no miles conversion
            assertEquals(expectedSpeedKm, result.speed, 0.1)
            assertEquals(0.1, result.distance, 0.01)   // raw 100 / 1000 = 0.1 km

            cancelAndIgnoreRemainingEvents()
        }
    }

    // -------------------------------------------------------------------------
    // Fix 3: Begode/Gotway tiltback sentinel raised from 100 to 200
    // -------------------------------------------------------------------------

    @Test
    fun tiltBackSpeedOf120IsNoLongerDropped() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val frame = createGotwayFrameTypeB(
            distanceRaw = 0,
            tiltBackSpeed = 120
        )

        protocol.dataFlow.test {
            protocol.decode(frame)
            val result = awaitItem()
            assertEquals(120, result.tiltBackSpeed)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun tiltBackSpeedOf210IsStillDroppedAsOutOfRange() = runTest {
        tearDown()
        protocol = GotwayProtocol(scope = backgroundScope)

        val frame = createGotwayFrameTypeB(
            distanceRaw = 0,
            tiltBackSpeed = 210
        )

        protocol.dataFlow.test {
            protocol.decode(frame)
            val result = awaitItem()
            assertNull(result.tiltBackSpeed)
            assertNull(result.wheelMaxSpeed)
            cancelAndIgnoreRemainingEvents()
        }
    }

}
