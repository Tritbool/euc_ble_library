/*
 *
 *  * Copyright (C) ${YEAR} Gauthier Le Bartz Lyan (Tritbool)
 *  * euc_ble_library — version 1.3.0 — licence GPL-3.0
 *  * https://github.com/Tritbool/euc_ble_library
 *
 */

package io.github.tritbool.euc.ble.protocols

import io.github.tritbool.euc.ble.core.ByteUtils
import io.github.tritbool.euc.ble.models.AuthenticationState
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertEquals
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertArrayEquals
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertFalse
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertNotNull
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertNull
import io.github.tritbool.euc.ble.test.JUnit4AssertionsCompat.assertTrue
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.InputStreamReader

class InMotionProtocolTest {
    companion object {
        // Thresholds are intentionally different to match fixture sizes:
        // V5F capture has ~877 rows, V8S capture has ~2816 rows.
        private const val MAX_TEST_FRAMES = 100000
        private const val MINIMUM_V5F_FRAME_COUNT = 200
        private const val MINIMUM_V8S_FRAME_COUNT = 500
        private const val MAX_MALFORMED_ROW_RATIO = 0.2
    }

    private lateinit var protocol: InMotionProtocol

    @BeforeEach
    fun setUp() {
        protocol = InMotionProtocol()
    }

    @AfterEach
    fun tearDown() {
        protocol.close()
    }

    @Test
    fun decodeV9LegacyVectorMatchesExpectedValues() {

        val packets = listOf(
            "aaaa11088201020c0101010095",
            "aaaa11178202413134323139353041303030343635460000000000fd",
            "aaaa11388206222800040719000802212600080101000902230a0004010a0002012401000102010001012501000102010001012f0500050101000000b8",
            "aaaa142ca0202a000000071900089411a00f9511000058020064641a020a28646428d0071e32010001012501053015009c",
            "aaaa142b900001162617000000c59d4980520367003100cdc9c9c9060000005d0000000000000044000000ca010000cf",
            "aaaa14199191620000c1a216008bc301006ffe000037890200ffffd5fe55",
            "aaaa1457843e1e0c000000000000000000afffc30000000000ffffd7fe000000000600000000009a17191670178510a00f401f401fa00fa00f983a00000000cdc900ceb0cec8ceb03a6400000000004900000000000000000000003f"
        )

        val decoded = packets
            .mapNotNull { protocol.decode(ByteUtils.hexToBytes(it)) }
        //.lastOrNull { it != null }
        //?: fail("Expected realtime telemetry frame to decode")

        assertEquals("InMotion", decoded.first().manufacturer)
        assertEquals("InMotion V9", decoded.first().model)
        assertEquals("A1421950A000465F", decoded.first().serialNumber)
        assertEquals("Main:1.8.38 Drv:7.4.40 BLE:1.4.10", decoded.first().firmwareVersion)

        assertEquals(0.0, decoded.first().speed, 0.01)
        assertEquals(77.42, decoded.first().voltage, 0.01)
        assertEquals(0.12, decoded.first().current, 0.01)
        assertEquals(1.95, decoded.first().pwm ?: -1.0, 0.01)
        assertEquals(29.0, decoded.first().temperature, 0.01)
        assertEquals(25.0, decoded.first().motorTemperature ?: -1.0, 0.01)
        assertEquals(30.0, decoded.first().imuTemperature ?: -1.0, 0.01)
        assertEquals(60, decoded.first().batteryLevel)
        assertEquals(0.06, decoded.first().distance, 0.01)
        assertEquals(252.33, decoded.first().totalDistance ?: -1.0, 0.01)
    }

    @Test
    fun decodeSkipsBadChecksumAndResyncsOnNextValidFrame() {

        val valid = ByteUtils.hexToBytes("aaaa11088201020c0101010095")
        val invalid = valid.copyOf().also { bytes ->
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0x01).toByte()
        }

        // bad checksum should be ignored
        val first = protocol.decode(invalid)
        assertEquals(null, first)

        // then valid packet should be accepted
        val second = protocol.decode(valid)
        assertEquals(null, second) // main-info packet only updates state
    }

    @Test
    fun decodeCanExtractMultipleFramesFromSingleChunk() {

        val chunk = ByteUtils.hexToBytes(
            "aaaa11088201020c0101010095aaaa11178202413134323139353041303030343635460000000000fd"
        )

        protocol.decode(chunk)

        // Send versions + realtime to verify previous state was retained from concatenated chunk
        protocol.decode(
            ByteUtils.hexToBytes("aaaa11388206222800040719000802212600080101000902230a0004010a0002012401000102010001012501000102010001012f0500050101000000b8")
        )
        val data = protocol.decode(
            ByteUtils.hexToBytes("aaaa1457843e1e0c000000000000000000afffc30000000000ffffd7fe000000000600000000009a17191670178510a00f401f401fa00fa00f983a00000000cdc900ceb0cec8ceb03a6400000000004900000000000000000000003f")
        )

        assertNotNull(data)
        assertEquals("A1421950A000465F", data?.serialNumber)
        assertTrue((data?.firmwareVersion ?: "").contains("Main:1.8.38"))
    }

    @Test
    fun decodeLegacyV5FCsvFramesProducesTelemetryAndModel() {
        val frames = loadWheelLogFrames(
            "/ble_frames/inmotion/RAW_WHEELLOG/RAW_inmotion_V5F.csv",
            maxFrames = MAX_TEST_FRAMES
        )
        assertTrue("Expected legacy V5F frames", frames.isNotEmpty())
        assertTrue("Expected substantial V5F frame sample", frames.size > MINIMUM_V5F_FRAME_COUNT)

        val decoded = frames.mapNotNull { protocol.decode(it) }
        assertTrue("Expected decoded telemetry from V5F legacy frames", decoded.isNotEmpty())
        assertTrue(decoded.any { it.model.contains("InMotion", ignoreCase = true) })
        assertTrue(decoded.all { it.manufacturer.equals("InMotion", ignoreCase = true) })
        assertTrue(decoded.all { it.batteryLevel in 0..100 })
    }

    @Test
    fun decodeLegacyV8SCsvFramesProducesTelemetryAndModel() {
        val frames = loadWheelLogFrames(
            "/ble_frames/inmotion/RAW_WHEELLOG/RAW_inmotion_V8S.csv",
            maxFrames = MAX_TEST_FRAMES
        )
        assertTrue("Expected legacy V8S frames", frames.isNotEmpty())
        assertTrue("Expected substantial V8S frame sample", frames.size > MINIMUM_V8S_FRAME_COUNT)

        val decoded = frames.mapNotNull { protocol.decode(it) }
        assertTrue("Expected decoded telemetry from V8S legacy frames", decoded.isNotEmpty())
        assertTrue(decoded.any { it.model.contains("V8S", ignoreCase = true) })
        assertTrue(decoded.all { it.manufacturer.equals("InMotion", ignoreCase = true) })
        assertTrue(decoded.all { it.batteryLevel in 0..100 })
    }

    @Test
    fun createCommandSupportsV2LightBrightness() {
        // Trigger V2 dialect detection so the dialect guard doesn't block the command.
        protocol.decode(ByteUtils.hexToBytes("aaaa11088201020c0101010095"))
        val cmd = protocol.createCommand(CommandType.LIGHT_BRIGHTNESS, 70)
        assertArrayEquals(
            ByteUtils.hexToBytes("AAAA1403602B461A"),
            cmd
        )
    }

    @Test
    fun getPollingPlanHasStartupAndPeriodicQueries() {
        protocol.decode(buildCarTypeFrame(series = 9, type = 2)) // V14 50S

        val plan = protocol.getPollingPlan()

        assertTrue(plan.enabled)

        // The car-type decode above resolved the dialect to V2, so the V1
        // handshake chain is skipped: startup is the extended identification.
        assertEquals(1, plan.startupQueries.size)
        assertEquals("inmotion.extended-identification", plan.startupQueries[0].id)
        // realtime + extended realtime + 4 V14 pack-cell queries.
        assertEquals(6, plan.periodicQueries.size)

        // 4 V14 pack-cell queries + the extended realtime poll.
        assertEquals(5, plan.periodicQueries.count { it.commandType == CommandType.CUSTOM })
    }

    @Test
    fun createCommandOnlyAllowsProbeUntilV2Detected() {
        val blocked = protocol.createCommand(CommandType.REQUEST_BATTERY_INFO, Unit)
        assertTrue(blocked.isEmpty())

        // V2 MAIN_INFO response frame (AA AA 11 08 82 ... checksum) used to lock
        // the protocol dialect to V2 before issuing realtime polling commands.
        protocol.decode(ByteUtils.hexToBytes("aaaa11088201020c0101010095"))
        val realtime = protocol.createCommand(CommandType.REQUEST_BATTERY_INFO, Unit)
        assertTrue(realtime.isNotEmpty())
    }

    @Test
    fun unidentifiedV2KeepsRequestingModelUntilCarTypeArrives() {
        protocol.setDialect(2)
        val query = protocol.getPollingPlan().periodicQueries
            .single { it.id == "inmotion.identification" }
        assertEquals(CommandType.REQUEST_FIRMWARE, query.commandType)
        assertTrue(query.intervalMs > 0L)
        assertArrayEquals(ByteUtils.hexToBytes("aaaa11010212"),
            protocol.createCommand(query.commandType, query.value))

        // A serial-only MAIN_INFO page must not stop retries for the model page.
        protocol.decode(buildV2ResponseFrame(flag = 0x11, command = 0x02,
            payload = byteArrayOf(0x02) + ByteArray(16) { '0'.code.toByte() }))
        assertTrue(protocol.getPollingPlan().periodicQueries.any { it.id == query.id })

        protocol.decode(buildCarTypeFrame(series = 13, type = 1))
        assertFalse(protocol.getPollingPlan().periodicQueries.any { it.id == query.id })
        assertEquals(6, protocol.getPollingPlan().periodicQueries
            .count { it.id.startsWith("inmotion.p6-pack-") })

        protocol.resetSession()
        assertTrue(protocol.getPollingPlan().periodicQueries.any { it.id == query.id })
    }

    @Test
    fun matchesQueryResponseAcceptsLegacyV11Identification() {
        // Captured from a real V11: AA AA 11 15 80 ... "\u0000Form V11 HMIC(0x21)" ... 29 A1
        val frame = ByteUtils.hexToBytes(
            "AAAA11158000466F726D2056313120484D4943283078323129A1"
        )
        val query = protocol.getPollingPlan().startupQueries.first {
            it.commandType == CommandType.REQUEST_FIRMWARE
        }
        assertTrue(protocol.matchesQueryResponse(query, frame))
        protocol.decode(frame)
        assertEquals("InMotion", protocol.lastDecodedModel())
    }

    @Test
    fun getPollingPlanDoesNotProbeV14BmsAddressesOnV9() {
        protocol.decode(buildCarTypeFrame(series = 12, type = 1)) // V9

        val plan = protocol.getPollingPlan()

        // No V14 pack probing: the V9 uses the P6-style pack queries instead.
        assertTrue(plan.periodicQueries.none { it.id.startsWith("inmotion.v14-pack-") })
        assertEquals(
            listOf(
                "inmotion.realtime",
                "inmotion.extended-realtime",
                "inmotion.control-auth",
                "inmotion.extended-status"
            ),
            plan.periodicQueries.map { it.id }.filter { !it.startsWith("inmotion.p6-pack-") }
        )
        assertEquals(6, plan.periodicQueries.count { it.id.startsWith("inmotion.p6-pack-") })
    }

    @Test
    fun getPollingPlanUsesTwoP6PacksInsteadOfFourV14Packs() {
        protocol.decode(buildCarTypeFrame(series = 13, type = 1)) // P6

        val plan = protocol.getPollingPlan()

        // realtime + extended realtime + control-auth + status page + 6 pack queries.
        assertEquals(10, plan.periodicQueries.size)
        assertEquals(6, plan.periodicQueries.count { it.id.startsWith("inmotion.p6-pack-") })
        assertFalse(plan.periodicQueries.any { it.id.startsWith("inmotion.v14-pack-") })
    }

    @Test
    fun createCommandSupportsCustomV14PackQueriesAfterV2Detected() {
        protocol.decode(buildCarTypeFrame(series = 9, type = 2)) // V14 50S

        val query = protocol.getPollingPlan()
            .periodicQueries
            .first { it.id == "inmotion.v14-pack-1-cells" }

        assertEquals(CommandType.CUSTOM, query.commandType)

        assertArrayEquals(
            (query.value as CommandValue.Bytes).copyBytes(),
            protocol.createCommand(query.commandType, query.value)
        )
    }

    @Test
    fun createCommandRemainsBlockedAfterLegacyDialectDetected() {
        val legacyInfoFrame = byteArrayOf(
            0xAA.toByte(), 0xAA.toByte(), 0x14.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x55.toByte(), 0xAA.toByte()
        )
        protocol.decode(legacyInfoFrame)

        val blocked = protocol.createCommand(CommandType.REQUEST_BATTERY_INFO, Unit)
        assertTrue(blocked.isEmpty())
    }

    @Test
    fun decodeV13AndV14CarTypeFramesMapsCorrectModelNames() {
        fun createCarTypeFrame(series: Int, type: Int): ByteArray {
            val payload = byteArrayOf(
                0x01.toByte(),
                0x02.toByte(),
                series.toByte(),
                type.toByte(),
                0x01.toByte(),
                0x01.toByte(),
                0x00.toByte()
            )
            val flag = 0x11
            val command = 0x82
            val len = payload.size + 1
            val body = ByteArray(3 + payload.size)
            body[0] = flag.toByte()
            body[1] = len.toByte()
            body[2] = command.toByte()
            payload.copyInto(body, destinationOffset = 3)
            var xor = 0
            for (b in body) xor = xor xor (b.toInt() and 0xFF)
            val checksum = xor.toByte()
            return byteArrayOf(0xAA.toByte(), 0xAA.toByte()) + body + byteArrayOf(checksum)
        }

        // Test V13
        protocol.decode(createCarTypeFrame(series = 8, type = 1))
        val realtimeFrame =
            ByteUtils.hexToBytes("aaaa1457847b57f4ff00000000000000000000000000000000bbe97300bbe9000000003d010000e21d991d983a7c159c18401f401f7017701750c300000000c6c800cbb0ccc4cdb0e6000200000000000000000000100000000000fc")
        val decodedV13 = protocol.decode(realtimeFrame)
        assertNotNull(decodedV13)
        assertEquals("InMotion V13", decodedV13!!.model)

        // Test V14 50S
        protocol.decode(createCarTypeFrame(series = 9, type = 2))
        val decodedV14 = protocol.decode(realtimeFrame)
        assertNotNull(decodedV14)
        assertEquals("InMotion V14 50S", decodedV14!!.model)
    }

    @Test
    fun decodeV9RealTimeFrameExposesAngleAndMode() {
        // Envoie d'abord les frames de setup (model + serial + version)
        val setupPackets = listOf(
            "aaaa11088201020c0101010095",
            "aaaa11178202413134323139353041303030343635460000000000fd",
            "aaaa11388206222800040719000802212600080101000902230a0004010a0002012401000102010001012501000102010001012f0500050101000000b8"
        )
        for (p in setupPackets) protocol.decode(ByteUtils.hexToBytes(p))

        val realtimeFrame = ByteUtils.hexToBytes(
            "aaaa1457843e1e0c000000000000000000afffc30000000000ffffd7fe000000000600000000009a17191670178510a00f401f401fa00fa00f983a00000000cdc900ceb0cec8ceb03a6400000000004900000000000000000000003f"
        )
        val result = protocol.decode(realtimeFrame)

        assertNotNull(result)
        // angle (pitch) doit être peuplé
        assertNotNull(result!!.angle)
        // mode doit être non-null
        assertNotNull(result.mode)
        // vitesse = 0 → idle ou charging
        assertTrue(result.mode == "idle" || result.mode == "active" || result.mode == "charging")
    }

    @Test
    fun decodeLegacyV5FFramesExposeMode() {
        val frames = loadWheelLogFrames(
            "/ble_frames/inmotion/RAW_WHEELLOG/RAW_inmotion_V5F.csv",
            maxFrames = 500
        )
        val decoded = frames.mapNotNull { protocol.decode(it) }
        assertTrue("Expected decoded legacy frames", decoded.isNotEmpty())

        // Au moins un frame doit avoir mode = "active" (capture pendant la conduite)
        val activeModes = decoded.filter { it.mode == "active" }
        assertTrue(
            "Expected at least one 'active' mode frame in V5F capture",
            activeModes.isNotEmpty()
        )

        // Tous les modes doivent être des valeurs connues
        val validModes = setOf("active", "idle", "charging", "calibration")
        decoded.forEach { data ->
            assertTrue(
                "Unexpected mode value: ${data.mode}",
                data.mode == null || data.mode in validModes
            )
        }
    }

    private fun buildP6ExtendedRealtimePayload(tirePressureKpa: Int): ByteArray {
        require(tirePressureKpa in 0..0xFFFF)

        // Préfixe de routage étendu `02 87` + enregistrement `01 00`
        // (voir parseExtendedRoutingResponse), puis le corps de 80 octets.
        return byteArrayOf(0x02, 0x87.toByte(), 0x01, 0x00) + ByteArray(80).apply {
            this[0] = 0xF0.toByte()
            this[1] = 0x55.toByte()

            // body[20..21] et [22..23] du flux étendu: deux SOC à 80.00 %.
            this[20] = 0x40.toByte()
            this[21] = 0x1F.toByte()
            this[22] = 0x40.toByte()
            this[23] = 0x1F.toByte()

            // body[30..32] du flux étendu: 20 °C (MOS, moteur, carte), encodage offset-80.
            this[30] = 0xC4.toByte()
            this[31] = 0xC9.toByte()
            this[32] = 0xC4.toByte()

            // body[78..79] du flux étendu: uint16 little-endian, en kPa.
            this[78] = (tirePressureKpa and 0xFF).toByte()
            this[79] = ((tirePressureKpa ushr 8) and 0xFF).toByte()
        }
    }

    @Test
    fun p6RealtimeDecodesRelayedTpmsPressureInKpa() {
        protocol.decode(buildCarTypeFrame(series = 13, type = 1)) // P6

        val payload = buildP6ExtendedRealtimePayload(tirePressureKpa = 201)
        val frame = buildV2ResponseFrame(flag = 0x16, command = 0x21, payload = payload)

        val data = protocol.decode(frame)

        assertNotNull(data)
        assertEquals("InMotion P6", data!!.model)
        assertEquals(80, data.batteryLevel)
        assertEquals(201.0, data.tirePressureKpa ?: -1.0, 0.001)
    }

    @Test
    fun nonP6RealtimeDoesNotExposeTpmsPressure() {
        protocol.decode(buildCarTypeFrame(series = 12, type = 1)) // V9

        val payload = buildP6ExtendedRealtimePayload(tirePressureKpa = 201)
        val frame = buildV2ResponseFrame(flag = 0x16, command = 0x21, payload = payload)

        val data = protocol.decode(frame)

        assertNotNull(data)
        assertEquals("InMotion V9", data!!.model)
        assertNull(data.tirePressureKpa)
    }

    @Test
    fun p6PhaseCurrentDerivedFromTorque() {
        // P6 car-type frame: series=13 (0x0D), type=1 → "InMotion P6"
        // Built from the V9 car-type vector by changing series byte 0x0C→0x0D and
        // recomputing the XOR checksum.
        val carTypeFrame = ByteUtils.hexToBytes("aaaa11088201020d0101010094")

        // Realtime frame derived from the V9 vector with torque set to 970 raw
        // (= 9.70 N·m). Expected phase current: 9.70 / 0.586 ≈ 16.55 A.
        // Torque is at payload[12..13] (frame bytes 17-18); checksum recomputed.
        val realtimeFrame = ByteUtils.hexToBytes(
            "aaaa1457843e1e0c000000000000000000ca03c30000000000ffffd7fe000000" +
                    "000600000000009a17191670178510a00f401f401fa00fa00f983a00000000cd" +
                    "c900ceb0cec8ceb03a640000000000490000000000000000000000a6"
        )

        protocol.decode(carTypeFrame)
        val data = protocol.decode(realtimeFrame)

        assertNotNull(data)
        assertEquals("InMotion P6", data!!.model)
        assertNotNull(data.phaseCurrent)
        assertEquals(9.70 / 0.586, data.phaseCurrent!!, 0.05)
        assertEquals(58, data.batteryLevel)
        assertEquals(29.0, data.temperature, 0.01)
        assertEquals(25.0, data.motorTemperature ?: -1.0, 0.01)
        assertEquals(30.0, data.imuTemperature ?: -1.0, 0.01)
    }

    @Test
    fun nonP6ModelHasNullPhaseCurrent() {
        // V9 car-type frame (series=12, type=1); realtime frame with non-zero torque.
        // phaseCurrent must remain null for non-P6 InMotion V2 wheels.
        val carTypeFrame = ByteUtils.hexToBytes("aaaa11088201020c0101010095")
        val realtimeFrame = ByteUtils.hexToBytes(
            "aaaa1457843e1e0c000000000000000000ca03c30000000000ffffd7fe000000" +
                    "000600000000009a17191670178510a00f401f401fa00fa00f983a00000000cd" +
                    "c900ceb0cec8ceb03a640000000000490000000000000000000000a6"
        )

        protocol.decode(carTypeFrame)
        val data = protocol.decode(realtimeFrame)

        assertNotNull(data)
        assertEquals("InMotion V9", data!!.model)
        assertEquals(null, data.phaseCurrent)
    }

    @Test
    fun p6ModelDetectionEnqueuesExtendedRealtimeQueryOnWriteFlow() = runTest {
        protocol.decode(ByteUtils.hexToBytes("aaaa11088201020d0101010094"))
        val emitted = withTimeout(500) { protocol.writeFlow.first() }
        assertArrayEquals(ByteUtils.hexToBytes("aaaa16010413"), emitted)
    }

    @Test
    fun nonP6ModelDoesNotEnqueueExtendedRealtimeQuery() = runTest {
        // A V9 identification enqueues only the control-auth request (the
        // extended realtime query is P6-only on this path).
        protocol.decode(ByteUtils.hexToBytes("aaaa11088201020c0101010095"))
        val emitted = withTimeout(500) { protocol.writeFlow.first() }
        assertArrayEquals(ByteUtils.hexToBytes("aaaa13040200000217"), emitted)
    }

    @Test
    fun getBMSDataReturnsPartialInMotionDataWhenTelemetryWasDecoded() {
        val packets = listOf(
            "aaaa11088201020c0101010095",
            "aaaa11178202413134323139353041303030343635460000000000fd",
            "aaaa11388206222800040719000802212600080101000902230a0004010a0002012401000102010001012501000102010001012f0500050101000000b8",
            "aaaa1457843e1e0c000000000000000000afffc30000000000ffffd7fe000000000600000000009a17191670178510a00f401f401fa00fa00f983a00000000cdc900ceb0cec8ceb03a6400000000004900000000000000000000003f"
        )
        packets.forEach { protocol.decode(ByteUtils.hexToBytes(it)) }

        val bms = protocol.getBMSData()
        assertNotNull(bms)
        assertEquals(1, bms!!.size)
        assertNotNull(bms.first().voltage)
        assertNotNull(bms.first().current)
        assertNotNull(bms.first().temperatures)
        assertTrue((bms.first().temperatures ?: emptyList()).size >= 3)
    }

    @Test
    fun decodeV14PackCellResponsesExposeOneBmsEntryPerPack() {
        protocol.decode(buildCarTypeFrame(series = 9, type = 2))

        val pack1Query =
            protocol.getPollingPlan().periodicQueries.first { it.id == "inmotion.v14-pack-1-cells" }
        val pack2Query =
            protocol.getPollingPlan().periodicQueries.first { it.id == "inmotion.v14-pack-2-cells" }
        val pack1Response = buildV2ResponseFrame(
            flag = 0x16,
            command = 0x24,
            payload = buildV14PackCellsPayload(4100)
        )
        val pack2Response = buildV2ResponseFrame(
            flag = 0x16,
            command = 0x25,
            payload = buildV14PackCellsPayload(4200)
        )

        assertTrue(protocol.matchesQueryResponse(pack1Query, pack1Response))
        assertEquals(false, protocol.matchesQueryResponse(pack1Query, pack2Response))
        assertTrue(protocol.matchesQueryResponse(pack2Query, pack2Response))

        protocol.decode(pack1Response)
        protocol.decode(pack2Response)

        val bms = protocol.getBMSData()
        assertNotNull(bms)
        assertEquals(2, bms!!.size)
        assertEquals(1, bms[0].bmsIndex)
        assertEquals(2, bms[1].bmsIndex)
        assertEquals(32, bms[0].cellVoltages?.size)
        assertEquals(32, bms[1].cellVoltages?.size)
        assertEquals(4.100, bms[0].cellVoltages?.first() ?: 0.0, 0.001)
        assertEquals(4.200, bms[1].cellVoltages?.first() ?: 0.0, 0.001)
    }

    // -------------------------------------------------------------------------
    // Fix 1: InMotion V12 telemetry routing
    // -------------------------------------------------------------------------

    /**
     * Wraps [payload] in a valid InMotion V2 response envelope (AA AA FLAG LEN CMD ... CS).
     * [command] is the protocol command id (e.g. 0x04 = realtime); the response bit 0x80 is
     * added here. Bytes in [payload] must not contain 0xAA or 0xA5 to avoid escape handling
     * in test data.
     */
    private fun buildV2ResponseFrame(flag: Int, command: Int, payload: ByteArray): ByteArray {
        val cmdByte = (command or 0x80)
        val len = payload.size + 1
        // Checksum is XOR over all unescaped bytes: flag, len, cmdByte, payload...
        var xor = flag xor len xor cmdByte
        for (b in payload) xor = xor xor (b.toInt() and 0xFF)
        val checksum = (xor and 0xFF).toByte()
        // Build the wire frame: header (not escaped), FLAG + LEN (not escaped), then
        // escaped CMD + payload bytes (0xA5→{0xA5,0xA5}, 0xAA→{0xA5,0xAA}), then checksum.
        val result = mutableListOf<Byte>(0xAA.toByte(), 0xAA.toByte(), flag.toByte(), len.toByte())
        val escapable = byteArrayOf(cmdByte.toByte()) + payload
        for (b in escapable) {
            val v = b.toInt() and 0xFF
            if (v == 0xA5 || v == 0xAA) result.add(0xA5.toByte())
            result.add(b)
        }
        result.add(checksum)
        return result.toByteArray()
    }

    /** Build a model-identify (MAIN_INFO) frame for the given series/type. */
    private fun buildCarTypeFrame(series: Int, type: Int): ByteArray {
        val payload = byteArrayOf(
            0x01.toByte(), 0x02.toByte(),
            series.toByte(), type.toByte(),
            0x01.toByte(), 0x01.toByte(), 0x00.toByte()
        )
        return buildV2ResponseFrame(flag = 0x11, command = 0x02, payload = payload)
    }

    private fun buildV14PackCellsPayload(startCellMillivolts: Int): ByteArray {
        val payload = ByteArray(2 + 64)
        payload[0] = 0x02
        payload[1] = 0x82.toByte()
        repeat(32) { index ->
            val value = startCellMillivolts + index
            val offset = 2 + index * 2
            payload[offset] = (value and 0xFF).toByte()
            payload[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return payload
    }

    @Test
    fun decodeV12HSRealTimeFrameProducesTelemetryFromV12Layout() {
        // Identify the model as V12 HS (series=7, type=1) before sending realtime.
        protocol.decode(buildCarTypeFrame(series = 7, type = 1))

        // Build a 56-byte V12 realtime payload with known values.
        //   voltage @0..1  uint16 LE: 8100 → 81.00 V
        //   current @2..3  int16  LE: 200  → 2.00 A
        //   speed   @4..5  int16  LE: 1500 → 15.00 km/h
        //   batLevel @24..25 uint16 LE: 8000 → 80.00 %
        //   dynSpeedLimit @30..31 uint16 LE: 4500 → 45.00 km/h
        //   mosTemp @40: offset80 for 25°C = 25+256-80 = 201 = 0xC9
        //   motTemp @41: 0xC9 (25°C)
        //   boardTemp @43: 0xC9 (25°C)
        //   stateByte @54: 0x01 (active)
        val v12Payload = ByteArray(56)
        fun putLE16(buf: ByteArray, offset: Int, v: Int) {
            buf[offset] = (v and 0xFF).toByte()
            buf[offset + 1] = ((v shr 8) and 0xFF).toByte()
        }
        putLE16(v12Payload, 0, 8100)   // voltage
        putLE16(v12Payload, 2, 200)    // current
        putLE16(v12Payload, 4, 1500)   // speed
        putLE16(v12Payload, 24, 8000)  // batLevel
        putLE16(v12Payload, 30, 4500)  // dynSpeedLimit
        val temp25 = (25 + 256 - 80).toByte()  // 0xC9
        v12Payload[40] = temp25   // MOS
        v12Payload[41] = temp25   // MOT
        v12Payload[43] = temp25   // BOARD
        v12Payload[54] = 0x01     // stateByte = active

        val realtimeFrame = buildV2ResponseFrame(flag = 0x14, command = 0x04, payload = v12Payload)
        val data = protocol.decode(realtimeFrame)

        assertNotNull(data)
        assertEquals("InMotion V12 HS", data!!.model)
        assertEquals(81.00, data.voltage, 0.01)
        assertEquals(2.00, data.current, 0.01)
        assertEquals(15.00, data.speed, 0.01)
        assertEquals(80, data.batteryLevel)
        assertEquals(25.0, data.temperature, 0.5)
        assertEquals(45.00, data.speedLimit ?: -1.0, 0.01)
        assertEquals("active", data.mode)
    }

    @Test
    fun v12ModelsAllRoutedToV12Parser() {
        val v12Variants = listOf(
            7 to 1 to "InMotion V12 HS",
            7 to 2 to "InMotion V12 HT",
            7 to 3 to "InMotion V12 PRO",
            11 to 1 to "InMotion V12S"
        )
        for ((seriesType, expectedName) in v12Variants) {
            val (series, type) = seriesType
            protocol = InMotionProtocol()
            protocol.decode(buildCarTypeFrame(series = series, type = type))

            val v12Payload = ByteArray(56)

            // Minimal valid payload: voltage=8100, batLevel=8000
            fun putLE16(buf: ByteArray, offset: Int, v: Int) {
                buf[offset] = (v and 0xFF).toByte()
                buf[offset + 1] = ((v shr 8) and 0xFF).toByte()
            }
            putLE16(v12Payload, 0, 8100)
            putLE16(v12Payload, 24, 8000)
            val realtimeFrame =
                buildV2ResponseFrame(flag = 0x14, command = 0x04, payload = v12Payload)
            val data = protocol.decode(realtimeFrame)

            assertNotNull("Expected non-null EUCData for $expectedName", data)
            assertEquals(expectedName, data!!.model)
        }
    }

    // -------------------------------------------------------------------------
    // Fix 4: InMotion TotalStats ride-time and power-on-time fields
    // -------------------------------------------------------------------------

    @Test
    fun decodeTotalStatsPopulatesRideTimeAndPowerOnTime() {
        // First identify model to allow V2 active polling
        protocol.decode(buildCarTypeFrame(series = 9, type = 2)) // V14 50S

        // Build a 20-byte TotalStats payload:
        //   bytes  0..3 : total distance int32 LE in 10m units = 5000 → 50 km
        //   bytes  4..11: padding zeros
        //   bytes 12..15: ride time uint32 LE = 7200 s (2 h)
        //   bytes 16..19: power-on time uint32 LE = 14400 s (4 h)
        val totalStatsPayload = ByteArray(20)
        fun putLE32(buf: ByteArray, offset: Int, v: Int) {
            buf[offset] = (v and 0xFF).toByte()
            buf[offset + 1] = ((v shr 8) and 0xFF).toByte()
            buf[offset + 2] = ((v shr 16) and 0xFF).toByte()
            buf[offset + 3] = ((v shr 24) and 0xFF).toByte()
        }
        putLE32(totalStatsPayload, 0, 5000)   // 5000 × 10 m = 50 km
        putLE32(totalStatsPayload, 12, 7200)  // ride-time seconds
        putLE32(totalStatsPayload, 16, 14400) // power-on-time seconds

        val totalStatsFrame =
            buildV2ResponseFrame(flag = 0x14, command = 0x11, payload = totalStatsPayload)
        protocol.decode(totalStatsFrame)

        // Now emit a realtime frame so the state is included in EUCData
        val realtimeHex =
            "aaaa1457843e1e0c000000000000000000afffc30000000000ffffd7fe000000000600000000009a17191670178510a00f401f401fa00fa00f983a00000000cdc900ceb0cec8ceb03a6400000000004900000000000000000000003f"
        val data = protocol.decode(ByteUtils.hexToBytes(realtimeHex))

        assertNotNull(data)
        assertEquals(7200L, data!!.totalRideTimeSeconds)
        assertEquals(14400L, data.totalPowerOnTimeSeconds)
    }

    // -------------------------------------------------------------------------
    // Fix 5: InMotion V14 per-cell voltage parsing
    // -------------------------------------------------------------------------

    @Test
    fun parseBatteryInfoDecodeV14PerCellVoltages() {
        // Build a 66-byte BATTERY_INFO payload with 02 82 prefix + 32 × uint16 LE millivolts.
        // All cells = 4100 mV = 4.100 V.
        val cellMv = 4100
        val payload = ByteArray(2 + 32 * 2)
        payload[0] = 0x02
        payload[1] = 0x82.toByte()
        var off = 2
        repeat(32) {
            payload[off] = (cellMv and 0xFF).toByte()
            payload[off + 1] = ((cellMv shr 8) and 0xFF).toByte()
            off += 2
        }
        val batteryInfoFrame = buildV2ResponseFrame(flag = 0x14, command = 0x05, payload = payload)
        // Must set dialect to V2 first (via a MAIN_INFO response) to allow polling
        protocol.decode(buildCarTypeFrame(series = 9, type = 2)) // V14 50S
        protocol.decode(batteryInfoFrame)

        val bms = protocol.getBMSData()
        assertNotNull(bms)
        val cells = bms!!.first().cellVoltages
        assertNotNull(cells)
        assertEquals(32, cells!!.size)
        cells.forEach { v ->
            assertEquals(4.100, v, 0.001)
        }
    }

    @Test
    fun parseBatteryInfoFallsBackToPackVoltagesWhenNotV14CellFormat() {
        // A 32-byte pack-summary payload (no 02 82 prefix) should populate packVoltages,
        // not cellVoltages.
        val packPayload = ByteArray(32)
        // Pack 1 @ offset 0: 8200 centivolts = 82.00 V
        packPayload[0] = (8200 and 0xFF).toByte()
        packPayload[1] = ((8200 shr 8) and 0xFF).toByte()
        // Remaining 3 packs are zero and should be filtered out.

        val batteryInfoFrame =
            buildV2ResponseFrame(flag = 0x14, command = 0x05, payload = packPayload)
        protocol.decode(buildCarTypeFrame(series = 9, type = 2))
        protocol.decode(batteryInfoFrame)

        val bms = protocol.getBMSData()
        assertNotNull(bms)
        // cellVoltages must be null (not a per-cell response)
        assertTrue(bms!!.all { it.cellVoltages == null })
        // Pack voltage must be populated from the summary path
        assertEquals(82.00, bms.first().voltage ?: -1.0, 0.01)
    }

    private fun loadWheelLogFrames(
        resourcePath: String,
        maxFrames: Int = Int.MAX_VALUE
    ): List<ByteArray> {
        val inputStream = javaClass.getResourceAsStream(resourcePath)
            ?: throw IllegalArgumentException("Resource not found: $resourcePath")

        val frames = mutableListOf<ByteArray>()
        var malformedRows = 0
        var invalidFormatRows = 0
        BufferedReader(InputStreamReader(inputStream)).use { reader ->
            reader.lineSequence().forEach { rawLine ->
                if (frames.size >= maxFrames) return@forEach
                val line = rawLine.trim()
                if (line.isEmpty()) return@forEach

                // WheelLog raw CSV rows are expected as: timestamp,hex_data
                val splitIndex = line.indexOf(',')
                if (splitIndex <= 0 || splitIndex >= line.length - 1) {
                    invalidFormatRows++
                    return@forEach
                }

                val hex = line.substring(splitIndex + 1).trim().removeSurrounding("\"")
                try {
                    frames.add(ByteUtils.hexToBytes(hex))
                } catch (_: IllegalArgumentException) {
                    // Keep malformed data visible via assertion diagnostics below.
                    malformedRows++
                }
            }
        }
        val totalRows = frames.size + malformedRows + invalidFormatRows
        assertTrue("No parsable rows found in $resourcePath", totalRows > 0)
        val maxMalformedRows = (totalRows * MAX_MALFORMED_ROW_RATIO).toInt()
        assertTrue(
            "Too many malformed rows in $resourcePath: $malformedRows out of $totalRows (max: $maxMalformedRows)",
            malformedRows <= maxMalformedRows
        )
        return frames
    }

    // --- Extended-routing dialect (official InMotion app; verified against a real V9) ---

    /**
     * Real V9 identity bundle (sub 0x06), captured from the InMotion app
     * session 2026-10-26: serial `A1421911600183A4`, car type series 12/type 1,
     * component versions Main 1.8.50 / Drv 7.4.38 / BLE 1.4.16 (the wheel was
     * firmware-updated since the March WheelLog capture: Main 1.8.38 / Drv 7.4.40).
     */
    private val v9ExtendedIdentityFrame =
        "aaaa1662210286010001413134323139313136303031383341340000000000" +
                "020c010121320008010100090222260004071900080223100004010a00" +
                "0201240e00000001000101250e000000010001012f06000601010000" +
                "0045bd57a9210100220000230000ea"

    /**
     * Real V9 extended realtime frame (sub 0x07) from the same capture,
     * correlated with the InMotion app screenshot at 09:25:11:
     * V 76.25, I 5.47 A, |torque| 33.32 N·m, PWM 14.12 %,
     * MOS 28 °C / motor 35 °C / board 24 °C.
     */
    private val v9ExtendedRealtimeFrame =
        "aaaa165f2102870100c91d23020000000018000000fcf28405000000" +
                "00de189c177017ac0dc210ccd3c800c0022803b90006007604000006" +
                "00000015000000b700000078d90100b1338e00506f0800b8bc020065ba1e00" +
                "490030000000000000000000a5a5"

    /** Real V9 BMS pack-1 responses (address 0x24) from the same capture. */
    private val v9Pack1Summary =
        "aaaa1639240281010000000000081e00000d005f127b0b32000a0ffd0e3c00" +
                "c4c2c5cec2c2c2c2cececece1e3effff000041080000000000000000000033"
    private val v9Pack1Cells =
        "aaaa162b240282070f070f090f070f090f0a0f090f0a0f090f090fff0efd0e" +
                "000f000f010f020f000f000f040f010f93"
    private val v9Pack1Identity =
        "aaaa163f240284010024130000046e0e0000000100" +
                "010101010000425732363859303037323053313033" +
                "4136323400ffffffffffffffffffffffffffffffffffffff0072"

    @Test
    fun extendedIdentificationLatchesModelSerialAndVersions() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        assertEquals("InMotion V9", protocol.lastDecodedModel())
        // Decode a realtime frame so the latched fields surface in EUCData.
        val data = protocol.decode(ByteUtils.hexToBytes(v9ExtendedRealtimeFrame))
        assertNotNull(data)
        assertEquals("A1421911600183A4", data!!.serialNumber)
        assertEquals(
            "Main:1.8.50 Drv:7.4.38 BLE:1.4.16",
            data.firmwareVersion
        )
    }

    @Test
    fun extendedRealtimeDecodesTorquePwmAndMotorTemperature() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        val data = protocol.decode(ByteUtils.hexToBytes(v9ExtendedRealtimeFrame))

        assertNotNull(data)
        assertEquals(76.25, data!!.voltage, 0.01)
        assertEquals(5.47, data.current, 0.01)
        assertEquals(-33.32, data.torque ?: 0.0, 0.01)
        assertEquals(14.12, data.pwm ?: 0.0, 0.01)
        assertEquals(28.0, data.mosfetTemperature ?: -1.0, 0.01)
        assertEquals(35.0, data.motorTemperature ?: -1.0, 0.01)
        assertEquals(24.0, data.boardTemperature ?: -1.0, 0.01)
        assertEquals(62.0, data.batteryLevel.toDouble(), 1.0) // (63.66+60.44)/2
    }

    @Test
    fun extendedRealtimeAndIdentificationQueriesMatchCapturedResponses() {
        val plan = protocol.getPollingPlan()
        val identification = plan.startupQueries.single {
            it.id == "inmotion.extended-identification"
        }
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160302210630"),
            protocol.createCommand(identification.commandType, identification.value)
        )
        val realtime = plan.periodicQueries.single {
            it.id == "inmotion.extended-realtime"
        }
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160302210731"),
            protocol.createCommand(realtime.commandType, realtime.value)
        )

        assertTrue(
            protocol.matchesQueryResponse(
                identification, ByteUtils.hexToBytes(v9ExtendedIdentityFrame)
            )
        )
        assertTrue(
            protocol.matchesQueryResponse(
                realtime, ByteUtils.hexToBytes(v9ExtendedRealtimeFrame)
            )
        )
    }

    @Test
    fun v2DialectSkipsV1HandshakeForFastStartup() {
        // With the dialect pre-resolved to V2 (GATT fingerprint), the V1
        // password/PIN/slow-info chain must not run: a V2-fingerprint wheel
        // never answers those frames, and the serialized retries cost ~6 s.
        protocol.setDialect(2)
        val plan = protocol.getPollingPlan()
        assertTrue(plan.startupQueries.none { it.id.startsWith("inmotion.v1-") })
        assertTrue(plan.startupQueries.none { it.id == "inmotion.dialect-probe" })
        assertTrue(plan.startupQueries.any { it.id == "inmotion.extended-identification" })
    }

    @Test
    fun unknownDialectStillRunsV1HandshakeForLegacyWheels() {
        val plan = protocol.getPollingPlan()
        assertTrue(plan.startupQueries.any { it.id == "inmotion.v1-factory-password" })
        assertTrue(plan.startupQueries.any { it.id == "inmotion.v1-pin" })
        assertTrue(plan.startupQueries.any { it.id == "inmotion.dialect-probe" })
        assertTrue(plan.startupQueries.any { it.id == "inmotion.v1-slow-info" })
    }

    @Test
    fun v9ExposesTwoTwentyCellBmsPacks() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        // Pack queries must be scheduled for the V9 just like the P6.
        val plan = protocol.getPollingPlan()
        assertEquals(6, plan.periodicQueries.count { it.id.startsWith("inmotion.p6-pack-") })

        protocol.decode(ByteUtils.hexToBytes(v9Pack1Summary))
        protocol.decode(ByteUtils.hexToBytes(v9Pack1Cells))
        protocol.decode(ByteUtils.hexToBytes(v9Pack1Identity))

        val packs = protocol.getBMSData()!!
        assertEquals(1, packs.size)
        val pack = packs.single()
        val cells = requireNotNull(pack.cellVoltages)
        assertEquals(20, cells.size)
        assertEquals(3.847, cells.first(), 0.001)
        assertEquals(3.841, cells.last(), 0.001)
        assertEquals(76.88, pack.voltage!!, 0.01)
        assertEquals("BW268Y00720S103A624", pack.serialNumber)
        assertEquals("0.0.14", pack.firmwareVersion)
    }

    @Test
    fun versionEntriesParseByComponentIdAcrossDifferentEntryOrders() {
        // March WheelLog versions page (drv-first ordering).
        protocol.decode(
            ByteUtils.hexToBytes(
                "aaaa11388206222800040719000802212600080101" +
                    "000902230a0004010a000201240100010201000101" +
                    "2501000102010001012f0500050101000000b8"
            )
        )
        assertEquals("Main:1.8.38 Drv:7.4.40 BLE:1.4.10", protocol.lastDecodedFirmware())

        protocol.resetSession()
        // October identity bundle (main-first ordering).
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        assertEquals("Main:1.8.50 Drv:7.4.38 BLE:1.4.16", protocol.lastDecodedFirmware())
    }

    @Test
    fun legacyFormStringNeverOverwritesRealFirmwareVersion() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        val before = protocol.lastDecodedFirmware()
        assertTrue(before!!.contains("Main:1.8.50"))

        // The board form-factor string answers the V2 identification probe;
        // it must not replace the latched component versions.
        protocol.decode(
            ByteUtils.hexToBytes("AAAA11158000466F726D2056313120484D4943283078323129A1")
        )
        assertEquals(before, protocol.lastDecodedFirmware())
    }

    /**
     * Real V9 lock/unlock/max-speed writes captured from the InMotion app
     * (session 2026-10-26, lock/unlock twice then speed limit 25 → 35 km/h).
     */
    @Test
    fun v9LockUnlockAndSpeedLimitCommandsMatchCapturedWrites() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame)) // identify V9
        protocol.decode(ByteUtils.hexToBytes("aaaa1213028002ef8764a42b432de0f2e999991445637bde"))
        protocol.decode(ByteUtils.hexToBytes("aaaa12040280820117"))

        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160310160"),
            protocol.createCommand(CommandType.LOCK, Unit)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160310061"),
            protocol.createCommand(CommandType.UNLOCK, Unit)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160602216021c409bf"),
            protocol.createCommand(CommandType.SET_SPEED_LIMIT, 25)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160602216021ac0dd3"),
            protocol.createCommand(CommandType.SET_SPEED_LIMIT, 35)
        )
    }

    /**
     * V9 speed-limit alarm (0x3E): u16 LE × 100 alarm threshold followed by
     * the current tiltback plus one centi, exactly as the official InMotion app
     * writes it (btsnoop 2026-11-25: tiltback 45 → `60 21 94 11`, then alarm 35 →
     * `60 3E ac 0d 95 11`, alarm 40 → `60 3E a0 0f 95 11`).
     */
    @Test
    fun v9AlarmSpeedCommandCommitsAlarmAndCurrentTiltback() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1606022160219411f7"),
            protocol.createCommand(CommandType.SET_SPEED_LIMIT, 45)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa16080221603eac0d951146"),
            protocol.createCommand(CommandType.SET_ALARM_SPEED, 35)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa16080221603ea00f951148"),
            protocol.createCommand(CommandType.SET_ALARM_SPEED, 40)
        )
    }

    /**
     * The V9 realtime status page (0x20) reports the committed tiltback at body[9]
     * (`94 11` = 45.00 km/h); decoding the captured page seeds the alarm's tiltback
     * word without any speed-limit write (`60 3E a0 0f 95 11`, official-app capture).
     */
    @Test
    fun v9AlarmSpeedUsesTheTiltbackReportedByTheStatusPage() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        protocol.decode(
            ByteUtils.hexToBytes(
                "aaaa162e2102a02000000000000000009411ac0d95116400600901646419010a28" +
                    "646428d0076464c4c3c30200000530150014"
            )
        )

        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa16080221603ea00f951148"),
            protocol.createCommand(CommandType.SET_ALARM_SPEED, 40)
        )
    }

    @Test
    fun v9AlarmSpeedRefusesToEncodeWhileTheTiltbackIsUnknown() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        assertEquals(0, protocol.createCommand(CommandType.SET_ALARM_SPEED, 35).size)
        assertNotNull(protocol.commandStateError(CommandType.SET_ALARM_SPEED.name))
    }

    /**
     * Regression: the polling plan asks the plain 0x04 realtime frame every 200 ms while
     * the extended 0x07 frame runs every second, and a real V9 answers both (the plain
     * WheelLog-dialect realtime below is a captured frame, echo byte `84`, shared with
     * loeuc-core). The plain parser carries no settings fields, so every alternate realtime
     * EUCData had them null and the settings screen flickered between the reported value
     * and "not reported". The status-page caches now merge into EVERY realtime frame.
     */
    @Test
    fun v9PlainRealtimeFrameCarriesTheStatusPageReadback() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        protocol.decode(
            ByteUtils.hexToBytes(
                "aaaa162e2102a02000000000820000009411a00f951164006009012d2319010a28" +
                    "646428d00764640000000000000730150052"
            )
        )
        val data = protocol.decode(
            ByteUtils.hexToBytes(
                "aaaa1457843e1e0c000000000000000000afffc30000000000ffffd7fe000000000600000000009a17191670178510a00f" +
                    "401f401fa00fa00f983a00000000cdc900ceb0cec8ceb03a6400000000004900000000000000000000003f"
            )
        )

        assertNotNull(data)
        assertEquals(45, data!!.tiltBackSpeed ?: -1)
        assertEquals(40, data.alarm1Speed ?: -1)
        assertEquals(10, data.pedalMountingAngleTenths ?: -1)
        assertEquals(25, data.speakerVolumePercent ?: -1)
        assertEquals(true, data.daytimeRunningLight)
    }

    /**
     * Real V9 status page (btsnoop 2026-11-25): tiltback 45.00 km/h at body[9], speed-limit
     * alarm 40.00 at body[11], pedal mounting angle 1.0 deg at body[15], offroad ride-mode bit
     * at body[19], pedal sensitivities comfort 45 / classic 35 at body[20]/[21], voice volume
     * 25% at body[22], and the flag tail at body[39..41]: sound on, AVAS off, DRL on, metric
     * units. Every realtime frame merges the last known page into its EUCData, which is the
     * readback the settings UI shows for every V9 command.
     */
    @Test
    fun v9StatusPageSurfacesEveryReportedSettingInRealtimeData() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        protocol.decode(
            ByteUtils.hexToBytes(
                "aaaa162e2102a02000000000820000009411a00f951164006009012d2319010a28" +
                    "646428d00764640000000000000730150052"
            )
        )
        val data = protocol.decode(ByteUtils.hexToBytes(v9ExtendedRealtimeFrame))

        assertNotNull(data)
        assertEquals(45.0, data!!.speedLimit ?: -1.0, 0.01)
        assertEquals(45, data.tiltBackSpeed ?: -1)
        assertEquals(45, data.wheelMaxSpeed ?: -1)
        assertEquals(40, data.alarm1Speed ?: -1)
        assertEquals(10, data.pedalMountingAngleTenths ?: -1)
        assertEquals(true, data.rideModeOffroad)
        assertEquals(35, data.pedalSensitivityPercent ?: -1)
        assertEquals(25, data.speakerVolumePercent ?: -1)
        assertEquals(false, data.speakerMuted)
        assertEquals(false, data.avasEnabled)
        assertEquals(true, data.daytimeRunningLight)
        assertEquals(false, data.usesMiles)
    }

    /**
     * Field report: TuxWheel pushed 55 km/h to a V9 set to 40 km/h (above its factory ceiling);
     * the wheel refused it, but the readback showed 55 because the write seeded it. The max
     * speed readback now only follows what the wheel reports on its status page, while the
     * alarm command keeps re-committing the tiltback the app just wrote.
     */
    @Test
    fun v9MaxSpeedReadbackFollowsTheWheelNotTheWrite() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        val statusPage45 = ByteUtils.hexToBytes(
            "aaaa162e2102a02000000000820000009411a00f951164006009012d2319010a28" +
                "646428d00764640000000000000730150052"
        )
        protocol.decode(statusPage45)

        protocol.createCommand(CommandType.SET_SPEED_LIMIT, 55)
        val afterWrite = protocol.decode(ByteUtils.hexToBytes(v9ExtendedRealtimeFrame))
        assertEquals(45, afterWrite!!.wheelMaxSpeed ?: -1)
        assertEquals(45, afterWrite.tiltBackSpeed ?: -1)

        // The alarm still re-commits the tiltback just written (55.01 km/h = 0x157D).
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa16080221603ea00f7d15"),
            protocol.createCommand(CommandType.SET_ALARM_SPEED, 40).copyOfRange(0, 12)
        )

        // The wheel refused: its next status page still reports 45 km/h.
        protocol.decode(statusPage45)
        val afterReport = protocol.decode(ByteUtils.hexToBytes(v9ExtendedRealtimeFrame))
        assertEquals(45, afterReport!!.wheelMaxSpeed ?: -1)
    }

    @Test
    fun v9MaxSpeedIsUnknownUntilTheStatusPageAnswers() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        protocol.createCommand(CommandType.SET_SPEED_LIMIT, 40)
        val data = protocol.decode(ByteUtils.hexToBytes(v9ExtendedRealtimeFrame))
        assertNull(data!!.wheelMaxSpeed)
        assertNull(data.tiltBackSpeed)
    }

    /**
     * V9 write commands update their own readback cache, so the reported value follows a
     * write even before the next status page poll arrives (all cached values are captured-
     * verified echo offsets; see the status-page test above).
     */
    @Test
    fun v9WritesUpdateTheirReportedValueCaches() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        protocol.createCommand(CommandType.SET_RIDE_MODE, CommandValue.Toggle(true))
        protocol.createCommand(CommandType.SET_PEDAL_ANGLE, 50)
        protocol.createCommand(CommandType.SPEAKER_VOLUME, 60)
        protocol.createCommand(CommandType.SET_MUTE, CommandValue.Toggle(true))
        protocol.createCommand(CommandType.SET_AVAS, CommandValue.Toggle(true))
        protocol.createCommand(CommandType.SET_DRL, CommandValue.Toggle(false))
        protocol.createCommand(CommandType.SET_IMPERIAL_UNITS, CommandValue.Toggle(true))
        val data = protocol.decode(ByteUtils.hexToBytes(v9ExtendedRealtimeFrame))

        assertNotNull(data)
        assertEquals(true, data!!.rideModeOffroad)
        assertEquals(50, data.pedalMountingAngleTenths ?: -1)
        assertEquals(60, data.speakerVolumePercent ?: -1)
        assertEquals(true, data.speakerMuted)
        assertEquals(true, data.avasEnabled)
        assertEquals(false, data.daytimeRunningLight)
        assertEquals(true, data.usesMiles)
    }

    /**
     * V9 ride-mode switch (0x23): a single bool byte — `60 23 00` selects the comfort
     * mode, `60 23 01` switches back to the offroad/classic mode (official-app btsnoop
     * 2026-11-25). The status page echoes the mode in bit 0 of body[19].
     */
    @Test
    fun v9RideModeSelectsComfortOrOffroad() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160230073"),
            protocol.createCommand(CommandType.SET_RIDE_MODE, CommandValue.Toggle(false))
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160230172"),
            protocol.createCommand(CommandType.SET_RIDE_MODE, CommandValue.Toggle(true))
        )
    }

    /**
     * V9 pedal sensitivity (0x25) commits both percents `[comfort][classic]`, replacing
     * only the byte of the ride mode being ridden (official-app btsnoop 2026-11-25:
     * comfort ride — `25 00 23`, `25 64 23`, `25 2d 23`; captured page comfort=45,
     * classic=35). After switching to the offroad mode the second byte changes and
     * the comfort percent (45) is preserved: 60 % -> `25 2d 3c`.
     */
    @Test
    fun v9PedalSensitivityCommitsTheActiveModeSlot() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        protocol.decode(
            ByteUtils.hexToBytes(
                "aaaa162e2102a0200000000000ff3e039411a00f951164006009002d2319010a28" +
                    "646428d0076464c9c5cd02350107301500e4"
            )
        )

        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160602216025002355"),
            protocol.createCommand(CommandType.SET_PEDAL_SENSITIVITY, 0)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160602216025642331"),
            protocol.createCommand(CommandType.SET_PEDAL_SENSITIVITY, 100)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1606022160252d2378"),
            protocol.createCommand(CommandType.SET_PEDAL_SENSITIVITY, 45)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160230172"),
            protocol.createCommand(CommandType.SET_RIDE_MODE, CommandValue.Toggle(true))
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1606022160252d3c67"),
            protocol.createCommand(CommandType.SET_PEDAL_SENSITIVITY, 60)
        )
    }

    /**
     * V9 audio commands, official-app btsnoop 2026-11-25: speaker volume 0x26 as a raw
     * percent byte (100 -> `60 26 64`, 0 -> `60 26 00`, 20 -> `60 26 14`; echo at body[22]),
     * speaker disable/enable 0x2c (`60 2c 00` off / `60 2c 01` on; bit 0 of body[39]), and
     * AVAS wave sound 0x39 (`60 39 01` on / `60 39 00` off; bit 0x04 of body[39]).
     */
    @Test
    fun v9AudioCommandsCommitVolumeMuteAndAvas() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160266412"),
            protocol.createCommand(CommandType.SPEAKER_VOLUME, 100)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160260076"),
            protocol.createCommand(CommandType.SPEAKER_VOLUME, 0)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160261462"),
            protocol.createCommand(CommandType.SPEAKER_VOLUME, 20)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa16050221602c007c"),
            protocol.createCommand(CommandType.SET_MUTE, CommandValue.Toggle(true))
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa16050221602c017d"),
            protocol.createCommand(CommandType.SET_MUTE, CommandValue.Toggle(false))
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160390168"),
            protocol.createCommand(CommandType.SET_AVAS, CommandValue.Toggle(true))
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160390069"),
            protocol.createCommand(CommandType.SET_AVAS, CommandValue.Toggle(false))
        )
    }

    /**
     * V9 daytime running light (0x44) and speed units (0x46): single bool bytes, official-app
     * btsnoop 2026-11-25 — `60 44 00`/`60 44 01` for DRL off/on (status page bit 0x04),
     * `60 46 01`/`60 46 00` for imperial/metric (status page bit 0x02).
     */
    @Test
    fun v9DrlAndImperialUnitsCommitSingleBoolBytes() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160440014"),
            protocol.createCommand(CommandType.SET_DRL, CommandValue.Toggle(false))
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160440115"),
            protocol.createCommand(CommandType.SET_DRL, CommandValue.Toggle(true))
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160460117"),
            protocol.createCommand(CommandType.SET_IMPERIAL_UNITS, CommandValue.Toggle(true))
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa1605022160460016"),
            protocol.createCommand(CommandType.SET_IMPERIAL_UNITS, CommandValue.Toggle(false))
        )
    }

    /**
     * V9 pedal mounting angle (0x22): i16 LE in 0.01 deg, official-app btsnoop 2026-11-25 —
     * 10.0 deg -> `60 22 e8 03`, -10.0 deg -> `60 22 18 fc`, 1.0 deg -> `60 22 64 00`
     * (statuses echo the committed word at page body[15]). Values are tenths of a degree.
     */
    @Test
    fun v9PedalAngleCommitsTenthsOfADegreeAsCentiWords() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160602216022e8039a"),
            protocol.createCommand(CommandType.SET_PEDAL_ANGLE, 100)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa16060221602218fc95"),
            protocol.createCommand(CommandType.SET_PEDAL_ANGLE, -100)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160602216022640015"),
            protocol.createCommand(CommandType.SET_PEDAL_ANGLE, 10)
        )
    }

    @Test
    fun v9PedalSensitivityRefusesToEncodeWithoutAStatusReport() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        assertEquals(0, protocol.createCommand(CommandType.SET_PEDAL_SENSITIVITY, 50).size)
        assertNotNull(protocol.commandStateError(CommandType.SET_PEDAL_SENSITIVITY.name))
    }

    @Test
    fun alarmSpeedHasNoEncoderWithoutTheExtendedRoutingProfile() {
        assertEquals(0, protocol.createCommand(CommandType.SET_ALARM_SPEED, 25).size)
    }

    @Test
    fun v9HeadlightCommandsUseExtendedRouting() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))

        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160602216050010103"),
            protocol.createCommand(CommandType.LIGHT_ON, Unit)
        )
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa160602216050000003"),
            protocol.createCommand(CommandType.LIGHT_OFF, Unit)
        )
    }

    @Test
    fun nonExtendedRoutingModelsKeepLegacyControlForms() {
        // A V9 must not receive the legacy form before identification.
        protocol.setDialect(2)
        assertTrue(protocol.createCommand(CommandType.LOCK, Unit).isEmpty())
        assertTrue(protocol.createCommand(CommandType.UNLOCK, Unit).isEmpty())
        // A V14-family model: legacy form too.
        protocol.decode(buildCarTypeFrame(series = 9, type = 2))
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa140360310147"),
            protocol.createCommand(CommandType.LOCK, Unit)
        )
    }

    @Test
    fun v9ControlAcksAreAccepted() {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        // Lock ack captured after the lock write: `21 02 e0 31 00`.
        val ack = ByteUtils.hexToBytes("aaaa16052102e03100e1")
        val decoded = protocol.decode(ack)
        // Control acks carry no telemetry; they must not disturb latched state.
        assertNull(decoded)
        assertEquals("InMotion V9", protocol.lastDecodedModel())
    }

    /**
     * Control-endpoint auth handshake, captured from the InMotion app against a
     * real V9: request `13 04 02 00 00 02`, token reply `12 13 02 80 02 <16B>`,
     * echo `13 14 02 00 00 82 <16B>`, verify ack `12 04 02 80 82 01`.
     * The token is fetched from the wheel at runtime — nothing is hardcoded.
     */
    @Test
    fun v9IdentificationRequestsControlAuthTokenFromWheel() = runTest {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        val emitted = withTimeout(500) { protocol.writeFlow.first() }
        assertArrayEquals(ByteUtils.hexToBytes("aaaa13040200000217"), emitted)
    }

    @Test
    fun v14IdentificationDoesNotRequestControlAuth() = runTest {
        protocol.decode(buildCarTypeFrame(series = 9, type = 2)) // V14 50S
        var emitted = false
        try {
            withTimeout(200) { protocol.writeFlow.first() }
            emitted = true
        } catch (_: TimeoutCancellationException) {
            // expected
        }
        assertFalse(emitted)
    }

    @Test
    fun controlAuthTokenIsEchoedBackVerbatimAfterWheelIssuesIt() = runTest {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        // Consume the auth request the identification enqueued.
        withTimeout(500) { protocol.writeFlow.first() }

        // Real token reply from the capture (flag 0x12, `80 02 <16B token>`).
        val tokenReply = "aaaa1213028002ef8764a42b432de0f2e999991445637bde"
        protocol.decode(ByteUtils.hexToBytes(tokenReply))

        // The wheel-issued token must be echoed back verbatim — never any
        // hardcoded value.
        val echo = withTimeout(500) { protocol.writeFlow.first() }
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa131402000082ef8764a42b432de0f2e999991445637bd8"),
            echo
        )
    }

    @Test
    fun controlAuthVerifiedAckIsAccepted() = runTest {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        withTimeout(500) { protocol.writeFlow.first() } // auth request
        protocol.decode(
            ByteUtils.hexToBytes("aaaa1213028002ef8764a42b432de0f2e999991445637bde")
        )
        withTimeout(500) { protocol.writeFlow.first() } // token echo

        // Verify ack `80 82 01`: no further writes, no telemetry, state intact.
        val decoded = protocol.decode(ByteUtils.hexToBytes("aaaa12040280820117"))
        assertNull(decoded)
        var extraWrite = false
        try {
            withTimeout(200) { protocol.writeFlow.first() }
            extraWrite = true
        } catch (_: TimeoutCancellationException) {
            // expected
        }
        assertFalse(extraWrite)
    }

    @Test
    fun controlAuthProgressIsReportedThroughSecurityState() = runTest {
        assertEquals(
            AuthenticationState.UNKNOWN,
            protocol.getSecurityState()!!.authentication
        )

        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        withTimeout(500) { protocol.writeFlow.first() } // auth request

        // Token issued -> REQUIRED (the handshake is in flight).
        protocol.decode(
            ByteUtils.hexToBytes("aaaa1213028002ef8764a42b432de0f2e999991445637bde")
        )
        assertEquals(
            AuthenticationState.REQUIRED,
            protocol.getSecurityState()!!.authentication
        )
        withTimeout(500) { protocol.writeFlow.first() } // token echo

        // Verify ack `80 82 01` -> AUTHENTICATED, as reported by the wheel.
        protocol.decode(ByteUtils.hexToBytes("aaaa12040280820117"))
        assertEquals(
            AuthenticationState.AUTHENTICATED,
            protocol.getSecurityState()!!.authentication
        )

        protocol.resetSession()
        assertEquals(
            AuthenticationState.UNKNOWN,
            protocol.getSecurityState()!!.authentication
        )
    }

    @Test
    fun v9PlanIncludesPeriodicControlAuthRefresh() = runTest {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        withTimeout(500) { protocol.writeFlow.first() } // initial auth request

        val authQuery = protocol.getPollingPlan().periodicQueries
            .single { it.id == "inmotion.control-auth" }
        assertEquals(6_000L, authQuery.intervalMs)
        assertArrayEquals(
            ByteUtils.hexToBytes("aaaa13040200000217"),
            protocol.createCommand(authQuery.commandType, authQuery.value)
        )
        // The wheel's token reply must match the periodic query so the round
        // completes (echo + ack follow through handleControlAuth).
        assertTrue(
            protocol.matchesQueryResponse(
                authQuery,
                ByteUtils.hexToBytes("aaaa1213028002ef8764a42b432de0f2e999991445637bde")
            )
        )
    }

    @Test
    fun sessionResetClearsControlAuthState() = runTest {
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        withTimeout(500) { protocol.writeFlow.first() } // auth request
        protocol.decode(
            ByteUtils.hexToBytes("aaaa1213028002ef8764a42b432de0f2e999991445637bde")
        )
        withTimeout(500) { protocol.writeFlow.first() } // token echo

        protocol.resetSession()
        // After reset the wheel must be re-authenticated: re-identifying issues
        // a fresh auth request rather than reusing any prior token.
        protocol.decode(ByteUtils.hexToBytes(v9ExtendedIdentityFrame))
        val emitted = withTimeout(500) { protocol.writeFlow.first() }
        assertArrayEquals(ByteUtils.hexToBytes("aaaa13040200000217"), emitted)
    }

}
