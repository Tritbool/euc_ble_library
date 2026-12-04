/*
 *
 *  * Copyright (C) ${YEAR} Gauthier Le Bartz Lyan (Tritbool)
 *  * euc_ble_library — version 1.3.0 — licence GPL-3.0
 *  * https://github.com/Tritbool/euc_ble_library
 *
 */

package io.github.tritbool.euc.ble.protocols

import io.github.tritbool.euc.ble.core.ByteUtils
import io.github.tritbool.euc.ble.core.EucClock
import io.github.tritbool.euc.ble.core.EucDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LeaperkimSyncProtocolTest {
    private val clock = object : EucClock {
        override fun currentTimeMillis() = 50_000L
        override fun localDateTime() = EucDateTime(2026, 1, 17, 15, 10, 9)
    }

    private fun frame(version: Int, speed: Int): ByteArray = ByteArray(40).apply {
        this[0] = 0xDC.toByte()
        this[1] = 0x5A
        this[2] = 0x5C
        this[3] = 36
        this[4] = 0x30
        this[5] = 0xED.toByte()
        this[6] = (speed shr 8).toByte()
        this[7] = speed.toByte()
        this[28] = (version shr 8).toByte()
        this[29] = version.toByte()
    }

    @Test
    fun `fragmented notifications and coalesced frames retain order`() {
        for (engine in listOf(LeaperkimSyncProtocol(clock), NosfetSyncProtocol(clock))) {
            val first = frame(43001, 390)
            val second = frame(43001, 100)
            engine.onNotification(first.copyOfRange(0, 5))
            assertNull(engine.pollOutput())
            engine.onNotification(first.copyOfRange(5, first.size) + second)
            val a = (engine.pollOutput() as ProtocolOutput.Telemetry).data
            val b = (engine.pollOutput() as ProtocolOutput.Telemetry).data
            assertEquals(39.0, a.speed)
            assertEquals(10.0, b.speed)
            assertEquals(50_000L, a.timestamp)
            assertNull(engine.pollOutput())
            engine.onNotification(first)
            engine.resetSession()
            assertNull(engine.pollOutput())
        }
    }

    @Test
    fun `reverse rolling decodes as a positive speed magnitude`() {
        // Leaperkim and Nosfet transmit speed as a signed 16-bit value: negative in reverse.
        for (engine in listOf(LeaperkimSyncProtocol(clock), NosfetSyncProtocol(clock))) {
            engine.onNotification(frame(43001, -25))
            val data = (engine.pollOutput() as ProtocolOutput.Telemetry).data
            assertEquals(2.5, data.speed)
            assertNull(engine.pollOutput())
        }
    }

    @Test
    fun `lock command uses injected local time`() {
        val engine = LeaperkimSyncProtocol(clock)
        val command = engine.createCommand(CommandType.LOCK)
        assertArrayEquals(byteArrayOf(17, 15, 10, 9), command.copyOfRange(9, 13))
    }

    private fun nosfetWithVersion(versionRaw: Int): NosfetSyncProtocol =
        NosfetSyncProtocol(clock).apply {
            onNotification(frame(versionRaw, 390))
            pollOutput()
        }

    @Test
    fun `nosfet aeon alarm speed writes the captured settings bank frame`() {
        // Bench capture: the Aeon acknowledged 35 km/h with this frame, CRC included.
        val engine = nosfetWithVersion(44001)
        assertArrayEquals(
            ByteUtils.hexToBytes("4c 64 41 70 13 01 02 80 80 80 80 80 80 80 23 9e 2e 76 04"),
            engine.createCommand(CommandType.SET_ALARM_SPEED, CommandValue.Integer(35))
        )
    }

    @Test
    fun `nosfet aero alarm speed writes the settings bank frame`() {
        // Second point of the same capture, on the Aero firmware mapping.
        val engine = nosfetWithVersion(43001)
        assertArrayEquals(
            ByteUtils.hexToBytes("4c 64 41 70 13 01 02 80 80 80 80 80 80 80 22 e9 29 46 92"),
            engine.createCommand(CommandType.SET_ALARM_SPEED, CommandValue.Integer(34))
        )
    }

    @Test
    fun `nosfet tiltback speed keeps the shared LeaperKim frame`() {
        // Tiltback lives in the same bank as the alarm but at a different slot, so the alarm
        // remap must not move it. The frame was decoded from a captured LeaperKim-app session
        // against a LeaperKim Lynx S (mVer 9), which shares this wire protocol - eucplanet
        // applies it to NOSFET unchanged - so this pins the 17-byte length against the
        // 19-byte alarm frame rather than claiming a NOSFET capture.
        val engine = nosfetWithVersion(44001)
        assertArrayEquals(
            ByteUtils.hexToBytes("4c 64 41 70 11 01 02 80 80 80 80 80 23 38 c8 dd 5f"),
            engine.createCommand(CommandType.SET_SPEED_LIMIT, CommandValue.Integer(35))
        )
    }

    @Test
    fun `alarm speed keeps the leaperkim frame until the model is identified`() {
        val engine = NosfetSyncProtocol(clock)
        assertArrayEquals(
            LeaperkimSyncProtocol(clock).createCommand(CommandType.SET_ALARM_SPEED, CommandValue.Integer(35)),
            engine.createCommand(CommandType.SET_ALARM_SPEED, CommandValue.Integer(35))
        )
    }

    @Test
    fun `alarm speed keeps the leaperkim frame on models without a verified mapping`() {
        // Apex (42) and Xeno (45) have no capture: sending the bank-2 frame there would be a guess.
        for (versionRaw in listOf(42001, 45001)) {
            val engine = nosfetWithVersion(versionRaw)
            assertArrayEquals(
                LeaperkimSyncProtocol(clock).createCommand(CommandType.SET_ALARM_SPEED, CommandValue.Integer(35)),
                engine.createCommand(CommandType.SET_ALARM_SPEED, CommandValue.Integer(35))
            )
        }
    }

    @Test
    fun `leaperkim alarm speed is untouched by the nosfet remap`() {
        val engine = LeaperkimSyncProtocol(clock).apply {
            onNotification(frame(9001, 390))
            pollOutput()
        }
        val command = engine.createCommand(CommandType.SET_ALARM_SPEED, CommandValue.Integer(35))
        assertEquals(17, command.size)
        assertArrayEquals("LkAp".encodeToByteArray(), command.copyOfRange(0, 4))
        assertEquals(17, command[4].toInt())
        assertEquals(35, command[12].toInt())
    }

    @Test
    fun `alarm speed clamps to the supported range`() {
        val engine = nosfetWithVersion(44001)
        assertArrayEquals(
            engine.createCommand(CommandType.SET_ALARM_SPEED, CommandValue.Integer(99)),
            engine.createCommand(CommandType.SET_ALARM_SPEED, CommandValue.Integer(500))
        )
    }

    @Test
    fun `closing facade does not cancel caller scope`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            LeaperkimProtocol(scope).close()
            NosfetProtocol(scope).close()
            assertTrue(scope.isActive)
        } finally {
            scope.cancel()
        }

        @Test
        fun `legacy subclass hooks still affect telemetry`() = runTest {
            val protocol = object : LeaperkimProtocol(backgroundScope, clock) {
                override val manufacturer = "Custom"
                override fun decodeSpeed(speedRaw: Short) = 12.0
                override fun modelByMajorVersion(version: Int) = "Custom model"
            }
            try {
                protocol.decode(frame(43001, 390))
                val data = protocol.dataFlow.first()
                assertEquals("Custom", data.manufacturer)
                assertEquals("Custom model", data.model)
                assertEquals(12.0, data.speed)
            } finally {
                protocol.close()
            }
        }
    }
}
