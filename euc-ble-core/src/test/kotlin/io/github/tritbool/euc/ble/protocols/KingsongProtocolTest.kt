/*
 *
 *  * Copyright (C) ${YEAR} Gauthier Le Bartz Lyan (Tritbool)
 *  * euc_ble_library — version 1.3.0 — licence GPL-3.0
 *  * https://github.com/Tritbool/euc_ble_library
 *
 */

package io.github.tritbool.euc.ble.protocols

import app.cash.turbine.test
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertEquals
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertArrayEquals
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertFalse
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertNull
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertNotNull
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.milliseconds

class KingsongProtocolTest {

    private lateinit var protocol: KingsongProtocol

    @BeforeEach
    fun setUp() {
        protocol = KingsongProtocol()
    }


    @AfterEach
    fun tearDown() {
        if (this::protocol.isInitialized) {
            protocol.close()
        }
    }

    @Test
    fun decodeA9TelemetryWithoutF5HasNoPwm() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertEquals("KingSong", data.manufacturer)
            assertNull(data.pwm)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeF5ThenA9PublishesPwm() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createF5Frame(outputPercentByte = 63))
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertEquals(63.0, data.pwm ?: -1.0, 0.0001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun createCommandUsesLegacyFrameFormatForCoreActions() {
        assertArrayEquals(
            createLegacyCommand(command = 0x73, payload2 = 0x12, payload3 = 0x01),
            protocol.createCommand(CommandType.LIGHT_ON, Unit)
        )
        assertArrayEquals(
            createLegacyCommand(command = 0x73, payload2 = 0x13, payload3 = 0x01),
            protocol.createCommand(CommandType.LIGHT_OFF, Unit)
        )
        assertArrayEquals(
            createLegacyCommand(command = 0x88),
            protocol.createCommand(CommandType.BEEP, Unit)
        )
        assertArrayEquals(
            createLegacyCommand(command = 0x40),
            protocol.createCommand(CommandType.POWER_OFF, Unit)
        )
    }

    @Test
    fun createCommandSupportsLegacySettingsControls() {
        assertArrayEquals(
            createLegacyCommand(command = 0x87, payload2 = 0x02, payload3 = 0xE0, payload17 = 0x15),
            protocol.createCommand(CommandType.SET_PEDALS_MODE, 2)
        )
        assertArrayEquals(
            createLegacyCommand(command = 0x6C, payload2 = 0x05),
            protocol.createCommand(CommandType.SET_LED_MODE, 5)
        )
        assertArrayEquals(
            createLegacyCommand(command = 0x73, payload2 = 0x14, payload3 = 0x01),
            protocol.createCommand(CommandType.SET_LIGHT_MODE, 2)
        )
        assertArrayEquals(
            createLegacyCommand(command = 0x73, payload2 = 0x13, payload3 = 0x01),
            protocol.createCommand(CommandType.SET_LIGHT_MODE, 0)
        )
        assertArrayEquals(
            createLegacyCommand(command = 0x73, payload2 = 0x12, payload3 = 0x01),
            protocol.createCommand(CommandType.SET_LIGHT_MODE, 1)
        )
    }

    @Test
    fun createCommandSetLedStrobe() {
        // Opcode 0x53, mode at offset 2, standard trailer.
        val expected = createLegacyCommand(command = 0x53, payload2 = 3)
        assertArrayEquals(expected, protocol.createCommand(CommandType.SET_LED_STROBE, 3))
    }

    @Test
    fun createCommandRequestBmsSerialHasZeroedTrailer() {
        val cmd = protocol.createCommand(CommandType.REQUEST_BMS_SERIAL, Unit)
        // AA 55 header
        assertEquals(0xAA.toByte(), cmd[0])
        assertEquals(0x55.toByte(), cmd[1])
        // Opcode 0xE1 at offset 16
        assertEquals(0xE1.toByte(), cmd[16])
        // Trailer bytes 17..19 must be 0x00 (BMS query protocol)
        assertEquals(0x00.toByte(), cmd[17])
        assertEquals(0x00.toByte(), cmd[18])
        assertEquals(0x00.toByte(), cmd[19])
    }

    @Test
    fun createCommandSetChargeLimitBytesMatchSpec() {
        // Opcode 0x8A, sub 0x09 at offset 2, value u16 LE at offsets 4..5.
        val cmd = protocol.createCommand(CommandType.SET_CHARGE_LIMIT, 80)
        assertEquals(0x8A.toByte(), cmd[16])
        assertEquals(0x09.toByte(), cmd[2])
        assertEquals(80.toByte(), cmd[4])   // value_lo
        assertEquals(0x00.toByte(), cmd[5]) // value_hi
        assertArrayEquals(
            byteArrayOf(
                0xaa.toByte(), 0x55, 0x09, 0x00, 0x50, 0x00,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x8a.toByte(), 0x14, 0x5a, 0x5a
            ),
            cmd
        )
    }

    @Test
    fun createCommandSetStandbyDelayBytesMatchSpec() {
        // Opcode 0x3F, sub 0x01 at offset 2, value 3600 u16 LE at offsets 4..5.
        val cmd = protocol.createCommand(CommandType.SET_STANDBY_DELAY, 3600)
        assertEquals(0x3F.toByte(), cmd[16])
        assertEquals(0x01.toByte(), cmd[2])
        // 3600 = 0x0E10, LE → 0x10 0x0E
        assertEquals(0x10.toByte(), cmd[4])
        assertEquals(0x0E.toByte(), cmd[5])
        assertArrayEquals(
            byteArrayOf(
                0xaa.toByte(), 0x55, 0x01, 0x00, 0x10, 0x0e,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x3f, 0x14, 0x5a, 0x5a
            ),
            cmd
        )
    }

    @Test
    fun createCommandSetPedalCutoffAngleBytesMatchSpec() {
        // Opcode 0x8A, sub 0x03, value 450 tenths (45.0°) u16 LE.
        val cmd = protocol.createCommand(CommandType.SET_PEDAL_CUTOFF_ANGLE, 450)
        assertEquals(0x8A.toByte(), cmd[16])
        assertEquals(0x03.toByte(), cmd[2])
        // 450 = 0x01C2, LE → 0xC2 0x01
        assertEquals(0xC2.toByte(), cmd[4])
        assertEquals(0x01.toByte(), cmd[5])
        assertArrayEquals(
            byteArrayOf(
                0xaa.toByte(), 0x55, 0x03, 0x00, 0xc2.toByte(), 0x01,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x8a.toByte(), 0x14, 0x5a, 0x5a
            ),
            cmd
        )
    }

    @Test
    fun createCommandSetPedalPitchTrimBytesMatchSpec() {
        // Opcode 0x8A, sub 0x01, value -32 tenths (-3.2°) signed u16 LE (two's complement).
        // -32 → 0xFFE0, LE → 0xE0 0xFF
        val cmd = protocol.createCommand(CommandType.SET_PEDAL_PITCH_TRIM, -32)
        assertEquals(0x8A.toByte(), cmd[16])
        assertEquals(0x01.toByte(), cmd[2])
        assertEquals(0xE0.toByte(), cmd[4])
        assertEquals(0xFF.toByte(), cmd[5])
        assertArrayEquals(
            byteArrayOf(
                0xaa.toByte(), 0x55, 0x01, 0x00, 0xe0.toByte(), 0xff.toByte(),
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                0x8a.toByte(), 0x14, 0x5a, 0x5a
            ),
            cmd
        )
    }

    private fun createA9Frame(
        voltageRaw: Int = 8400,
        speedRaw: Int = 1250,
        distanceRaw: Long = 12345,
        distanceBytes: ByteArray? = null,
        currentRaw: Int = 150,
        temperatureRaw: Int = 2500,
        statusByte: Int = 0,
        batteryByte: Int = 80
    ): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        frame[2] = (voltageRaw and 0xFF).toByte()
        frame[3] = ((voltageRaw shr 8) and 0xFF).toByte()
        frame[4] = (speedRaw and 0xFF).toByte()
        frame[5] = ((speedRaw shr 8) and 0xFF).toByte()
        if (distanceBytes != null) {
            frame[6] = distanceBytes[0]
            frame[7] = distanceBytes[1]
            frame[8] = distanceBytes[2]
            frame[9] = distanceBytes[3]
        } else {
            // A9 sends the high 16-bit word first, with each word little-endian.
            frame[6] = ((distanceRaw shr 16) and 0xFF).toByte()
            frame[7] = ((distanceRaw shr 24) and 0xFF).toByte()
            frame[8] = (distanceRaw and 0xFF).toByte()
            frame[9] = ((distanceRaw shr 8) and 0xFF).toByte()
        }
        frame[10] = (currentRaw and 0xFF).toByte()
        frame[11] = ((currentRaw shr 8) and 0xFF).toByte()
        frame[12] = (temperatureRaw and 0xFF).toByte()
        frame[13] = ((temperatureRaw shr 8) and 0xFF).toByte()
        frame[14] = (statusByte and 0xFF).toByte()
        frame[15] = (batteryByte and 0xFF).toByte()
        frame[16] = 0xA9.toByte()
        frame[17] = 0x00
        frame[18] = 0x00
        frame[19] = 0x00
        return frame
    }

    private fun createF5Frame(outputPercentByte: Int, cpuLoadByte: Int = 0): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        frame[14] = (cpuLoadByte and 0xFF).toByte()
        frame[15] = (outputPercentByte and 0xFF).toByte()
        frame[16] = 0xF5.toByte()
        return frame
    }

    private fun createLegacyCommand(
        command: Int,
        payload2: Int = 0x00,
        payload3: Int = 0x00,
        payload17: Int = 0x14
    ): ByteArray {
        val data = byteArrayOf(
            0xAA.toByte(), 0x55.toByte(), 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0x00, 0x14, 0x5A, 0x5A
        )
        data[2] = payload2.toByte()
        data[3] = payload3.toByte()
        data[16] = command.toByte()
        data[17] = payload17.toByte()
        return data
    }

    // --- Tests for frame 0xB9 (distance/fan/motorTemperature) ---

    @Test
    fun decodeB9ThenA9IncludesTopSpeedAndFan() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)

        protocol.dataFlow.test {
            protocol.decode(
                createB9Frame(
                    wheelDistanceRaw = 5000L,
                    topSpeedRaw = 3500,
                    fanStatus = 1,
                    chargingStatus = 0,
                    motorTemperatureRaw = 4200
                )
            )
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertEquals(35.0, data.topSpeed ?: -1.0, 0.01)
            assertEquals(1, data.fanStatus)
            assertEquals(0, data.chargingStatus)
            assertEquals(42.0, data.motorTemperature ?: -1.0, 0.01)
            assertEquals(5.0, data.distance, 0.01)
            assertEquals(5.0, data.wheelDistance ?: -1.0, 0.01)
            assertEquals(12.345, data.totalDistance ?: -1.0, 0.001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeA9WithoutB9KeepsTripDistanceUnavailable() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertEquals(0.0, data.distance, 0.0)
            assertNull(data.wheelDistance)
            assertEquals(12.345, data.totalDistance ?: -1.0, 0.001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeA9OdometerUsesWordSwappedMeters() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            for (meters in listOf(0L, 12345L, 65535L, 65536L, 123456L)) {
                protocol.decode(createA9Frame(distanceRaw = meters))
                val data = awaitItem()
                assertEquals(meters / 1000.0, data.totalDistance ?: -1.0, 0.000001)
                assertEquals(0.0, data.distance, 0.0)
                assertNull(data.wheelDistance)
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeA9PlainLEOdometerFallsBackWhenSwappedImplausible() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            // 1,000,000 m sent as plain little-endian: the word-swapped reading
            // (0x4240000F / 1000 km) is implausible, so the LE reading wins.
            protocol.decode(
                createA9Frame(distanceBytes = byteArrayOf(0x40, 0x42, 0x0F, 0x00))
            )
            val data = awaitItem()
            assertEquals(1000.0, data.totalDistance ?: -1.0, 0.001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeA9ImplausibleOdometerKeepsLastKnownDistance() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA9Frame(distanceRaw = 12345L))
            awaitItem()
            protocol.decode(
                createA9Frame(
                    distanceBytes = byteArrayOf(
                        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
                    )
                )
            )
            val data = awaitItem()
            assertEquals(12.345, data.totalDistance ?: -1.0, 0.001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeA9GarbageOdometerOnFirstFrameKeepsZeroDistance() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(
                createA9Frame(
                    distanceBytes = byteArrayOf(
                        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
                    )
                )
            )
            val data = awaitItem()
            assertEquals(0.0, data.totalDistance ?: -1.0, 0.001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeA9WordSwappedOdometerCrossing64kBoundaryStaysSwapped() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA9Frame(distanceRaw = 65535L))
            awaitItem()
            protocol.decode(createA9Frame(distanceRaw = 65536L))
            val data = awaitItem()
            assertEquals(65.536, data.totalDistance ?: -1.0, 0.001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Tests for frame 0xBB (name/model/version) ---

    @Test
    fun decodeBBThenA9IncludesModelAndVersion() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createBBFrame("KS-16X-234"))
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertEquals("KS-16X", data.model)
            assertTrue(data.firmwareVersion in arrayOf("2.34", "2,34"))
            cancelAndIgnoreRemainingEvents()
        }

    }

    // --- Battery percentage (derived from voltage, never from A9 byte 15) ---

    @Test
    fun batteryIsDerivedFromVoltageForS18ModelIgnoringModeMarker() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createBBFrame("KS-S18-1234"))
            // 76.00 V on a 20S (84 V) pack = 3.80 V/cell -> 46 % on the Li-ion curve;
            // byte 15 = 0xE0 mode marker must not read as 100 %.
            protocol.decode(createA9Frame(voltageRaw = 7600, statusByte = 0x01, batteryByte = 0xE0))
            val data = awaitItem()
            assertEquals(46, data.batteryLevel)
            assertFalse(data.isCharging)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun batteryInfersPackClassFromVoltageWhenModelUnknown() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA9Frame(voltageRaw = 7600, batteryByte = 100))
            assertEquals(46, awaitItem().batteryLevel)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun batteryFallsBackToLiIonCurveForF16WhenNoBmsSummary() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createBBFrame("KS-F16-105"))
            // 106.00 V on a 30S (126 V) pack: 3.533 V/cell -> 18 % on the Li-ion curve
            // (the old linear line read ~41 %, the wheel's gauge shows ~26 %).
            protocol.decode(createA9Frame(voltageRaw = 10600))
            assertEquals(18, awaitItem().batteryLevel)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun batteryPrefersBmsGaugeSocOverLinearVoltageWhenSummaryArrives() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createBBFrame("KS-F16-105"))
            // Smart BMS page 0x00: 1560/6000 mAh = 26 % SoC, the value the wheel itself shows.
            protocol.decode(
                createBmsPage00Frame(
                    messageType = 0xF1,
                    bmsVoltageRaw = 10600,
                    bmsCurrentRaw = 0,
                    remainingCapacity = 1560,
                    factoryCapacity = 6000,
                    cycles = 10
                )
            )
            protocol.decode(createA9Frame(voltageRaw = 10600))
            assertEquals(26, awaitItem().batteryLevel)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Pedal hardness (A9 byte 14, only meaningful when byte 15 is the 0xE0 marker) ---

    @Test
    fun pedalsModeComesFromTelemetryWhenTheModeMarkerIsValid() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA9Frame(statusByte = 2, batteryByte = 0xE0))
            assertEquals(2, awaitItem().pedalsMode)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun pedalsModeStaysUnknownUntilMarkedAndSurvivesFramesThatSayNothing() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA9Frame(statusByte = 2, batteryByte = 0x00))
            assertNull(awaitItem().pedalsMode)
            protocol.decode(createA9Frame(statusByte = 1, batteryByte = 0xE0))
            assertEquals(1, awaitItem().pedalsMode)
            protocol.decode(createA9Frame(statusByte = 0, batteryByte = 0x00))
            assertEquals(1, awaitItem().pedalsMode)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun pedalsModeDecodesFromAKingSongTelemetryCapture() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        // First 0xA9 frame of RAW_2023_08_19_18_34_07.csv: byte 14 = 0x00, byte 15 = 0xE0.
        val capture = byteArrayOf(
            0xAA.toByte(), 0x55, 0xEC.toByte(), 0x2A, 0x00, 0x00, 0x0C, 0x00,
            0x35, 0x02, 0x00, 0x00, 0xD0.toByte(), 0x07, 0x00, 0xE0.toByte(),
            0xA9.toByte(), 0x14, 0x5A.toByte(), 0x5A.toByte()
        )
        protocol.dataFlow.test {
            protocol.decode(capture)
            assertEquals(0, awaitItem().pedalsMode)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun pedalsModeReadBackUsesTheSameCodeTheWriteCommandSends() {
        val command = protocol.createCommand(CommandType.SET_PEDALS_MODE, 1)
        assertEquals(1, command[2].toInt() and 0xFF)
    }

    @Test
    fun batteryPercentHelpersCoverKnownPackClasses() {
        assertEquals(20, KingsongProtocol.seriesCellsForModel("KS-S18"))
        assertEquals(20, KingsongProtocol.seriesCellsForModel("KS-16X"))
        assertEquals(16, KingsongProtocol.seriesCellsForModel("KS-16"))
        assertEquals(30, KingsongProtocol.seriesCellsForModel("KS-S22"))
        assertEquals(30, KingsongProtocol.seriesCellsForModel("KS-F16"))
        assertNull(KingsongProtocol.seriesCellsForModel("unknown"))
        assertEquals(16, KingsongProtocol.seriesCellsForVoltage(60.0))
        assertEquals(20, KingsongProtocol.seriesCellsForVoltage(76.0))
        assertEquals(24, KingsongProtocol.seriesCellsForVoltage(95.0))
        assertEquals(30, KingsongProtocol.seriesCellsForVoltage(122.61))
        assertEquals(100, KingsongProtocol.batteryPercentFromVoltage(84.0, 20))
        assertEquals(0, KingsongProtocol.batteryPercentFromVoltage(60.0, 20))
        // Li-ion curve mid-range: 3.533 V/cell sits between 3.55 V (20 %) and 3.50 V (15 %).
        assertEquals(18, KingsongProtocol.batteryPercentFromVoltage(106.0, 30))
        assertEquals(46, KingsongProtocol.batteryPercentFromVoltage(76.0, 20))
    }

    @Test
    fun chargingStateComesFromB9Frame() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(
                createB9Frame(
                    wheelDistanceRaw = 0L,
                    topSpeedRaw = 0,
                    fanStatus = 0,
                    chargingStatus = 1,
                    motorTemperatureRaw = 2500
                )
            )
            protocol.decode(createA9Frame())
            assertTrue(awaitItem().isCharging)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Polling plan queries must actually produce bytes ---

    @Test
    fun pollingPlanCustomQueriesAreSupportedAndNonEmpty() {
        val plan = protocol.getPollingPlan()
        val queries = plan.startupQueries + plan.periodicQueries
        val keepAlive = queries.first { it.id == "ks.keep-alive" }
        val startStream = queries.first { it.id == "ks.start-stream" }
        val alarms = queries.first { it.id == "ks.request-alarms" }

        queries.forEach { query ->
            assertEquals(CommandSupport.SUPPORTED, protocol.getCommandSupport(query.commandType))
            assertTrue(protocol.createCommand(query.commandType, query.value).isNotEmpty())
        }
        assertArrayEquals(createLegacyCommand(command = 0x00), protocol.createCommand(keepAlive.commandType, keepAlive.value))
        assertArrayEquals(createLegacyCommand(command = 0x5E), protocol.createCommand(startStream.commandType, startStream.value))
        assertArrayEquals(createLegacyCommand(command = 0x98), protocol.createCommand(alarms.commandType, alarms.value))
        assertTrue(protocol.matchesQueryResponse(keepAlive, createA9Frame()))
        assertFalse(protocol.matchesQueryResponse(alarms, createA9Frame()))
    }

    // --- Tests for frame 0xB3 (serial number) ---

    @Test
    fun decodeB3ThenA9IncludesSerial() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createB3Frame("KS16X12345678901"))
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertNotNull(data.serialNumber)
            assertTrue(data.serialNumber!!.startsWith("KS16X"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Tests for frame 0xF6 (speed limit) ---

    @Test
    fun decodeF6ThenA9IncludesOnlyDynamicSpeedLimit() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createF6Frame(speedLimitRaw = 3000))
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertEquals(30.0, data.dynamicSpeedLimit ?: -1.0, 0.01)
            assertNull(data.speedLimit)
            assertNull(data.wheelMaxSpeed)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Tests for frame 0xA4 (alarm speeds) ---

    @Test
    fun decodeA4ThenA9IncludesAlarmSpeeds() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA4Frame(alarm1 = 20, alarm2 = 30, alarm3 = 40, maxSpeed = 50))
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertEquals(20, data.alarm1Speed)
            assertEquals(30, data.alarm2Speed)
            assertEquals(40, data.alarm3Speed)
            assertEquals(50, data.wheelMaxSpeed)
            assertEquals(50.0, data.speedLimit)
            assertNull(data.dynamicSpeedLimit)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun capturedB5SettingsAndF6RuntimeLimitRemainIndependent() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        // Exact wheel notifications from the supplied S18 ksbtsnoop.hex capture.
        val f6 = io.github.tritbool.euc.ble.core.ByteUtils.hexToBytes(
            "AA55D0070000000000000000BF00E800F6145A5A"
        )
        val b5 = io.github.tritbool.euc.ble.core.ByteUtils.hexToBytes(
            "AA550000000000002800280000000000B5145A5A"
        )
        protocol.dataFlow.test {
            protocol.decode(f6 + b5 + createA9Frame())
            val data = awaitItem()
            assertEquals(20.0, data.dynamicSpeedLimit)
            assertEquals(40.0, data.speedLimit)
            assertEquals(40, data.wheelMaxSpeed)
            assertEquals(0, data.alarm1Speed)
            assertEquals(0, data.alarm2Speed)
            assertEquals(40, data.alarm3Speed)
            assertTrue(protocol.matchesQueryResponse(
                protocol.getPollingPlan().startupQueries.first { it.id == "ks.request-alarms" }, b5
            ))
            protocol.decode(f6 + createA9Frame())
            val updated = awaitItem()
            assertEquals(40.0, updated.speedLimit)
            assertEquals(20.0, updated.dynamicSpeedLimit)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun configured50AndRuntime25AreNotScaledOrOptimisticallyUpdated() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(
                createA4Frame(alarm1 = 15, alarm2 = 20, alarm3 = 35, maxSpeed = 50) +
                    createF6Frame(speedLimitRaw = 2500) + createA9Frame()
            )
            val data = awaitItem()
            assertEquals(50.0, data.speedLimit)
            assertEquals(50, data.wheelMaxSpeed)
            assertEquals(25.0, data.dynamicSpeedLimit)
            val alarms = protocol.createCommand(CommandType.SET_ALARM_SPEED, intArrayOf(10, 20, 30))
            assertEquals(50.toByte(), alarms[8])
            val maximum = protocol.createCommand(CommandType.SET_SPEED_LIMIT, 60)
            assertEquals(0x85.toByte(), maximum[16])
            assertEquals(15.toByte(), maximum[2])
            assertEquals(20.toByte(), maximum[4])
            assertEquals(35.toByte(), maximum[6])
            assertEquals(60.toByte(), maximum[8])
            protocol.decode(createF6Frame(speedLimitRaw = 1735) + createA9Frame())
            val unchanged = awaitItem()
            assertEquals(50.0, unchanged.speedLimit)
            assertEquals(17.35, unchanged.dynamicSpeedLimit ?: -1.0, 0.001)
            protocol.decode(createA4Frame(15, 20, 35, 60) + createA9Frame())
            assertEquals(60.0, awaitItem().speedLimit)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun resetSessionDiscardsSpeedSettingsAndDynamicLimit() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA4Frame(15, 20, 35, 50) + createF6Frame(2500) + createA9Frame())
            assertEquals(50.0, awaitItem().speedLimit)
            protocol.resetSession()
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertNull(data.speedLimit)
            assertNull(data.wheelMaxSpeed)
            assertNull(data.dynamicSpeedLimit)
            assertNull(data.alarm1Speed)
            assertNull(data.alarm2Speed)
            assertNull(data.alarm3Speed)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeA4TriggersAutoReply() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.writeFlow.test {
            protocol.decode(createA4Frame(alarm1 = 20, alarm2 = 30, alarm3 = 40, maxSpeed = 50))
            val reply = awaitItem()
            assertEquals(0x98.toByte(), reply[16])
            assertEquals(0x01.toByte(), reply[2])
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Tests for new commands ---

    @Test
    fun createCommandCalibrate() {
        val cmd = protocol.createCommand(CommandType.CALIBRATE, Unit)
        assertEquals(0x89.toByte(), cmd[16])
    }

    @Test
    fun createCommandRequestSerial() {
        val cmd = protocol.createCommand(CommandType.REQUEST_SERIAL, Unit)
        assertEquals(0x63.toByte(), cmd[16])
    }

    @Test
    fun createCommandRequestFirmware() {
        val cmd = protocol.createCommand(CommandType.REQUEST_FIRMWARE, Unit)
        assertEquals(0x9B.toByte(), cmd[16])
    }

    @Test
    fun createCommandSetAlarmSpeed() {
        val cmd = protocol.createCommand(CommandType.SET_ALARM_SPEED, intArrayOf(20, 30, 40))
        assertEquals(0x85.toByte(), cmd[16])
        assertEquals(20.toByte(), cmd[2])
        assertEquals(30.toByte(), cmd[4])
        assertEquals(40.toByte(), cmd[6])
    }

    @Test
    fun getPollingPlanIsEnabled() {
        val plan = protocol.getPollingPlan()
        assertTrue(plan.enabled)
        assertTrue(plan.startupQueries.isNotEmpty())
    }

    // --- Tests for frame 0xF5 (cpuLoad) ---

    @Test
    fun decodeF5ThenA9IncludesCpuLoad() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)

        protocol.dataFlow.test {
            protocol.decode(createF5Frame(outputPercentByte = 63, cpuLoadByte = 42))
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertEquals(42, data.cpuLoad)
            assertEquals(63.0, data.pwm ?: -1.0, 0.0001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Tests for BMS frames (0xF1/0xF2) ---
    private suspend fun waitForBmsCycles(expected: Int) {
        withTimeout(5_000L.milliseconds) {
            while (true) {
                val cycles = protocol.getBMSData().firstOrNull()?.cycles ?: 0
                if (cycles == expected) return@withTimeout
                kotlinx.coroutines.delay(10.milliseconds)
            }
        }
    }

    private suspend fun waitForBmsCellCount(expected: Int) {
        withTimeout(5_000L.milliseconds) {
            while (true) {
                val count = protocol.getBMSData().firstOrNull()?.cellVoltages?.size ?: 0
                if (count >= expected) return@withTimeout
                kotlinx.coroutines.delay(10.milliseconds)
            }
        }
    }

    private suspend fun waitForBmsTempsCount(expected: Int) {
        withTimeout(5_000L.milliseconds) {
            while (true) {
                val count = protocol.getBMSData().firstOrNull()?.temperatures?.size ?: 0
                if (count >= expected) return@withTimeout
                kotlinx.coroutines.delay(10.milliseconds)
            }
        }
    }

    @Test
    fun decodeBmsPage00SummaryIsStoredInGetBMSData() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        // Page 0x00: voltage=84.00V, current=-2.50A, remaining=5000mAh, factory=6000mAh, cycles=42
        protocol.dataFlow.test {
            protocol.decode(createF5Frame(outputPercentByte = 63, cpuLoadByte = 42))
            protocol.decode(
                createBmsPage00Frame(
                    messageType = 0xF1,
                    bmsVoltageRaw = 8400,
                    bmsCurrentRaw = -250,
                    remainingCapacity = 5000,
                    factoryCapacity = 6000,
                    cycles = 42
                )
            )
            waitForBmsCycles(42)
            val bmsDataList = protocol.getBMSData()
            assertTrue(bmsDataList.isNotEmpty())
            val bms = bmsDataList.first()
            assertEquals(1, bms.bmsIndex)
            assertEquals(84.0, bms.voltage ?: -1.0, 0.01)
            assertEquals(-2.5, bms.current ?: -1.0, 0.01)
            assertEquals(5000, bms.remainingCapacity)
            assertEquals(6000, bms.factoryCapacity)
            assertEquals(42, bms.cycles)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun bmsChargingStatusIsDerivedFromNegativeBmsCurrent() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(
                createBmsPage00Frame(
                    messageType = 0xF1,
                    bmsVoltageRaw = 8400,
                    bmsCurrentRaw = -250,
                    remainingCapacity = 5000,
                    factoryCapacity = 6000,
                    cycles = 42
                )
            )
            waitForBmsCycles(42)
            assertTrue(protocol.getBMSData()[0].isCharging == true)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun bmsIsNotChargingWhenBmsCurrentIsPositive() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(
                createBmsPage00Frame(
                    messageType = 0xF1,
                    bmsVoltageRaw = 8400,
                    bmsCurrentRaw = 250,
                    remainingCapacity = 5000,
                    factoryCapacity = 6000,
                    cycles = 43
                )
            )
            waitForBmsCycles(43)
            assertFalse(protocol.getBMSData()[0].isCharging == true)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeBmsPage01TemperaturesIsStoredInGetBMSData() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            // Page 0x01: 7 temperature probes at 0.1°C units
            protocol.decode(
                createBmsPage01Frame(
                    messageType = 0xF1,
                    temperatures = intArrayOf(250, 260, 270, 280, 290, 300, 310)
                )
            )
            waitForBmsTempsCount(7)
            val bmsDataList = protocol.getBMSData()
            assertTrue(bmsDataList.isNotEmpty())
            val bms = bmsDataList.first()
            assertNotNull(bms.temperatures)
            assertEquals(7, bms.temperatures!!.size)
            assertEquals(25.0, bms.temperatures!![0], 0.01)
            assertEquals(31.0, bms.temperatures!![6], 0.01)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun getBMSDataCombinesSummaryTempsAndCells() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            // Send summary, temperatures, and cell voltages for BMS 1
            protocol.decode(
                createBmsPage00Frame(
                    messageType = 0xF1,
                    bmsVoltageRaw = 8400,
                    bmsCurrentRaw = 100,
                    remainingCapacity = 4000,
                    factoryCapacity = 5000,
                    cycles = 10
                )
            )
            protocol.decode(
                createBmsPage01Frame(
                    messageType = 0xF1,
                    temperatures = intArrayOf(250, 260, 270, 280, 290, 300, 310)
                )
            )
            protocol.decode(
                createBmsFrame(
                    messageType = 0xF1,
                    pageNum = 0x02,
                    cellVoltages = intArrayOf(4200, 4150, 4100, 4050, 4000, 3950, 3900)
                )
            )
            waitForBmsCycles(10)
            waitForBmsTempsCount(7)
            waitForBmsCellCount(7)

            val bmsDataList = protocol.getBMSData()
            assertEquals(1, bmsDataList.size)
            val bms = bmsDataList[0]
            assertEquals(1, bms.bmsIndex)
            assertNotNull(bms.voltage)
            assertNotNull(bms.temperatures)
            assertNotNull(bms.cellVoltages)
            assertEquals(7, bms.cellVoltages!!.size)
            assertEquals(4.2, bms.cellVoltages!![0], 0.001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeBmsCellVoltagesPage02() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            // Page 0x02: first 7 cell voltages for BMS 1 (0xF1)
            protocol.decode(
                createBmsFrame(
                    messageType = 0xF1,
                    pageNum = 0x02,
                    cellVoltages = intArrayOf(4200, 4150, 4100, 4050, 4000, 3950, 3900)
                )
            )
            waitForBmsCellCount(7)
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertNotNull(data.cellVoltages)
            val cells = data.cellVoltages!!
            assertTrue(cells.isNotEmpty())
            assertEquals(4.2, cells[0], 0.001)
            assertEquals(4.15, cells[1], 0.001)
            assertEquals(3.9, cells[6], 0.001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeBmsMultiplePagesAccumulatesCells() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            // Page 0x02: cells 0-6, Page 0x03: cells 7-13
            protocol.decode(
                createBmsFrame(
                    messageType = 0xF1,
                    pageNum = 0x02,
                    cellVoltages = intArrayOf(4200, 4150, 4100, 4050, 4000, 3950, 3900)
                )
            )
            protocol.decode(
                createBmsFrame(
                    messageType = 0xF1,
                    pageNum = 0x03,
                    cellVoltages = intArrayOf(4180, 4130, 4080, 4030, 3980, 3930, 3880)
                )
            )
            waitForBmsCellCount(14)
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertNotNull(data.cellVoltages)
            val cells = data.cellVoltages!!
            assertTrue(cells.size >= 14)
            assertEquals(4.2, cells[0], 0.001)
            assertEquals(4.18, cells[7], 0.001)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun decodeBmsF2SeparateFromF1() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            // BMS 1 and BMS 2 contribute separate cells
            protocol.decode(
                createBmsFrame(
                    messageType = 0xF1,
                    pageNum = 0x02,
                    cellVoltages = intArrayOf(4200, 4150, 4100, 4050, 4000, 3950, 3900)
                )
            )
            protocol.decode(
                createBmsFrame(
                    messageType = 0xF2,
                    pageNum = 0x02,
                    cellVoltages = intArrayOf(4100, 4050, 4000, 3950, 3900, 3850, 3800)
                )
            )
            waitForBmsCellCount(7)
            protocol.decode(createA9Frame())
            val data = awaitItem()
            assertNotNull(data.cellVoltages)
            val cells = data.cellVoltages!!
            // Should have cells from both BMS packs
            assertTrue(cells.size >= 14)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Tests for SET_SPEED_LIMIT command ---
    @Test
    fun createCommandSetSpeedLimit() = runTest {
        // First feed an A4 frame to set known alarm values
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(createA4Frame(alarm1 = 25, alarm2 = 35, alarm3 = 45, maxSpeed = 50))
            protocol.decode(createA9Frame())
            val data = awaitItem()
            val cmd = protocol.createCommand(CommandType.SET_SPEED_LIMIT, 60)
            assertEquals(0x85.toByte(), cmd[16])
            // max speed at offset 8
            assertEquals(60.toByte(), cmd[8])
            // alarm values should be preserved
            assertEquals(25.toByte(), cmd[2])
            assertEquals(35.toByte(), cmd[4])
            assertEquals(45.toByte(), cmd[6])
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun createCommandSetSpeedLimitClampsToRange() {
        val cmd = protocol.createCommand(CommandType.SET_SPEED_LIMIT, 150)
        assertEquals(0x85.toByte(), cmd[16])
        // Should be clamped to 100
        assertEquals(100.toByte(), cmd[8])
    }

    @Test
    fun createCommandSetSpeedLimitReturnsEmptyForNonInt() {
        val cmd = protocol.createCommand(CommandType.SET_SPEED_LIMIT, "invalid")
        assertEquals(0, cmd.size)
    }

    // --- Tests for matchesQueryResponse ---

    @Test
    fun matchesQueryResponseForFirmware() {
        val query = ProtocolQuerySpec(
            "ks.request-name-version",
            CommandType.REQUEST_FIRMWARE,
            maxRetries = 3
        )
        val bbFrame = createBBFrame("KS-16X-234")
        assertTrue(protocol.matchesQueryResponse(query, bbFrame))
    }

    @Test
    fun matchesQueryResponseForSerial() {
        val query =
            ProtocolQuerySpec("ks.request-serial", CommandType.REQUEST_SERIAL, maxRetries = 3)
        val b3Frame = createB3Frame("KS16X12345678901")
        assertTrue(protocol.matchesQueryResponse(query, b3Frame))
    }

    @Test
    fun matchesQueryResponseForCustomAlarms() {
        val query = ProtocolQuerySpec("ks.request-alarms", CommandType.CUSTOM, maxRetries = 2)
        val a4Frame = createA4Frame(alarm1 = 20, alarm2 = 30, alarm3 = 40, maxSpeed = 50)
        assertTrue(protocol.matchesQueryResponse(query, a4Frame))
    }

    @Test
    fun matchesQueryResponseReturnsFalseForWrongType() {
        val query =
            ProtocolQuerySpec("ks.request-serial", CommandType.REQUEST_SERIAL, maxRetries = 3)
        val bbFrame = createBBFrame("KS-16X-234") // 0xBB != 0xB3
        assertFalse(protocol.matchesQueryResponse(query, bbFrame))
    }

    @Test
    fun matchesQueryResponseReturnsFalseForShortFrame() {
        val query =
            ProtocolQuerySpec("ks.request-serial", CommandType.REQUEST_SERIAL, maxRetries = 3)
        val shortFrame = ByteArray(5)
        assertFalse(protocol.matchesQueryResponse(query, shortFrame))
    }

    // --- Tests for isDeviceReady ---

    @Test
    fun isDeviceReadyReturnsTrueForNormalConditions() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            protocol.decode(
                createA9Frame(
                    voltageRaw = 8400,
                    temperatureRaw = 3500,
                    batteryByte = 80
                )
            )
            val data = awaitItem()
            assertTrue(protocol.isDeviceReady(data))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun isDeviceReadyReturnsFalseForLowBattery() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            // Battery % is derived from voltage: 63.00 V on a 20S KS-S18 pack -> 4 %.
            protocol.decode(createBBFrame("KS-S18-1234"))
            protocol.decode(
                createA9Frame(
                    voltageRaw = 6300,
                    temperatureRaw = 3500,
                    batteryByte = 3
                )
            )
            val data = awaitItem()
            assertFalse(protocol.isDeviceReady(data))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun isDeviceReadyReturnsFalseForHighTemp() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            // temperature = raw / 100, so 8000 = 80°C > 75°C
            protocol.decode(
                createA9Frame(
                    voltageRaw = 8400,
                    temperatureRaw = 8000,
                    batteryByte = 80
                )
            )
            val data = awaitItem()
            assertFalse(protocol.isDeviceReady(data))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun isDeviceReadyReturnsFalseForLowVoltage() = runTest {
        tearDown()
        protocol = KingsongProtocol(scope = backgroundScope)
        protocol.dataFlow.test {
            // voltage = raw / 100, so 2500 = 25V < 30V
            protocol.decode(
                createA9Frame(
                    voltageRaw = 4000,
                    temperatureRaw = 3500,
                    batteryByte = 80
                )
            )
            val data = awaitItem()
            assertFalse(protocol.isDeviceReady(data))
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Frame builders ---

    private fun createBmsFrame(messageType: Int, pageNum: Int, cellVoltages: IntArray): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        // Cell voltages: 7 cells, each uint16 LE at offset 2 + i*2
        for (i in cellVoltages.indices) {
            if (i >= 7) break
            val offset = 2 + i * 2
            frame[offset] = (cellVoltages[i] and 0xFF).toByte()
            frame[offset + 1] = ((cellVoltages[i] shr 8) and 0xFF).toByte()
        }
        frame[16] = messageType.toByte()
        frame[17] = pageNum.toByte()
        return frame
    }

    private fun createB9Frame(
        wheelDistanceRaw: Long = 1000L,
        topSpeedRaw: Int = 2000,
        fanStatus: Int = 0,
        chargingStatus: Int = 0,
        motorTemperatureRaw: Int = 3000
    ): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        frame[2] = (wheelDistanceRaw and 0xFF).toByte()
        frame[3] = ((wheelDistanceRaw shr 8) and 0xFF).toByte()
        frame[4] = ((wheelDistanceRaw shr 16) and 0xFF).toByte()
        frame[5] = ((wheelDistanceRaw shr 24) and 0xFF).toByte()
        frame[8] = (topSpeedRaw and 0xFF).toByte()
        frame[9] = ((topSpeedRaw shr 8) and 0xFF).toByte()
        frame[12] = fanStatus.toByte()
        frame[13] = chargingStatus.toByte()
        frame[14] = (motorTemperatureRaw and 0xFF).toByte()
        frame[15] = ((motorTemperatureRaw shr 8) and 0xFF).toByte()
        frame[16] = 0xB9.toByte()
        return frame
    }

    private fun createBBFrame(name: String): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        val nameBytes = name.toByteArray(Charsets.US_ASCII)
        for (i in nameBytes.indices) {
            if (i >= 14) break
            frame[2 + i] = nameBytes[i]
        }
        frame[16] = 0xBB.toByte()
        return frame
    }

    private fun createB3Frame(serial: String): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        val snBytes = serial.toByteArray(Charsets.US_ASCII)
        // First 14 bytes at offset 2, last 3 bytes at offset 17
        for (i in 0 until minOf(14, snBytes.size)) {
            frame[2 + i] = snBytes[i]
        }
        for (i in 0 until minOf(3, maxOf(0, snBytes.size - 14))) {
            frame[17 + i] = snBytes[14 + i]
        }
        frame[16] = 0xB3.toByte()
        return frame
    }

    private fun createF6Frame(speedLimitRaw: Int): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        frame[2] = (speedLimitRaw and 0xFF).toByte()
        frame[3] = ((speedLimitRaw shr 8) and 0xFF).toByte()
        frame[16] = 0xF6.toByte()
        return frame
    }

    private fun createA4Frame(alarm1: Int, alarm2: Int, alarm3: Int, maxSpeed: Int): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        frame[4] = alarm1.toByte()
        frame[6] = alarm2.toByte()
        frame[8] = alarm3.toByte()
        frame[10] = maxSpeed.toByte()
        frame[16] = 0xA4.toByte()
        return frame
    }

    private fun createBmsPage00Frame(
        messageType: Int,
        bmsVoltageRaw: Int = 0,
        bmsCurrentRaw: Int = 0,
        remainingCapacity: Int = 0,
        factoryCapacity: Int = 0,
        cycles: Int = 0
    ): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        // Voltage LE at offset 2
        frame[2] = (bmsVoltageRaw and 0xFF).toByte()
        frame[3] = ((bmsVoltageRaw shr 8) and 0xFF).toByte()
        // Current LE at offset 4
        frame[4] = (bmsCurrentRaw and 0xFF).toByte()
        frame[5] = ((bmsCurrentRaw shr 8) and 0xFF).toByte()
        // Remaining capacity LE at offset 6
        frame[6] = (remainingCapacity and 0xFF).toByte()
        frame[7] = ((remainingCapacity shr 8) and 0xFF).toByte()
        // Factory capacity LE at offset 8
        frame[8] = (factoryCapacity and 0xFF).toByte()
        frame[9] = ((factoryCapacity shr 8) and 0xFF).toByte()
        // Cycles LE at offset 10
        frame[10] = (cycles and 0xFF).toByte()
        frame[11] = ((cycles shr 8) and 0xFF).toByte()
        frame[16] = messageType.toByte()
        frame[17] = 0x00.toByte() // page 0x00
        return frame
    }

    private fun createBmsPage01Frame(
        messageType: Int,
        temperatures: IntArray
    ): ByteArray {
        val frame = ByteArray(20)
        frame[0] = 0xAA.toByte()
        frame[1] = 0x55.toByte()
        for (i in temperatures.indices) {
            if (i >= 7) break
            val offset = 2 + i * 2
            frame[offset] = (temperatures[i] and 0xFF).toByte()
            frame[offset + 1] = ((temperatures[i] shr 8) and 0xFF).toByte()
        }
        frame[16] = messageType.toByte()
        frame[17] = 0x01.toByte() // page 0x01
        return frame
    }
}
