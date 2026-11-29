/*
 *
 *  Copyright (C) 2026 Gauthier Le Bartz Lyan (Tritbool)
 *  euc_ble_library — version 1.2.0 — licence GPL-3.0
 *  https://github.com/Tritbool/euc_ble_library
 * /
 */

package io.github.tritbool.euc.ble.protocols

import io.github.tritbool.euc.ble.core.EucClock
import kotlin.math.abs
import kotlin.math.roundToInt

class NosfetSyncProtocol(clock: EucClock) :
    LeaperkimSyncProtocol(clock) {

    companion object {
        /** Vendor frame magic "LdAp" — the settings carrier NOSFET firmware reads. */
        private val LDAP = byteArrayOf(0x4C, 0x64, 0x41, 0x70)

        /**
         * Models whose alarm-speed mapping is independently verified: 43 Aero and 44 Aeon.
         *
         * Aeon was captured on a bench (35 -> 34 -> 35 km/h, both the common-header alarm word and
         * the page-8 setting followed); Aero is confirmed the same way in the official 502.0.06
         * firmware image, whose dispatcher loads this byte and calls the alarm setter. Apex and
         * Xeno have no capture, so they keep the inherited LeaperKim frame rather than guess.
         */
        private val BANK2_ALARM_MODELS = setOf(43, 44)
    }

    override val manufacturer: String = "Nosfet"
    override val protocolId: String = "NosfetProtocol"
    override val parentProtocolId: String = "LeaperkimProtocol"

    override fun decodeSpeed(speedRaw: Short): Double = abs(speedRaw / 10.0)

    /**
     * NOSFET keeps the alarm speed in settings bank 2 at wire byte 14, not where LeaperKim puts it.
     *
     * The inherited 17-byte `LkAp` frame reaches the wheel with a valid CRC and changes nothing: on
     * that magic the same slot is the tiltback, so sending it to a NOSFET risks moving the wrong
     * setting. The 19-byte `LdAp` form below is what the wheel actually answers — reproduced
     * byte-for-byte, CRC included, by two independent sources: the Aeon bench capture and loeuc's
     * generic `speed_alarm` writer (command id 19, value index 14).
     *
     * Only the models with that evidence switch over; an unidentified NOSFET keeps the old frame.
     */
    override fun alarmSpeedFrame(kmh: Int): ByteArray =
        if (reportedMajorVersion in BANK2_ALARM_MODELS) {
            buildVendorFrame(
                LDAP, 19,
                byteArrayOf(0x01, 0x02) + ByteArray(7) { 0x80.toByte() },
                kmh.toByte()
            )
        } else {
            super.alarmSpeedFrame(kmh)
        }

    override fun matchesDeviceName(deviceName: String): Boolean {
        val lower = deviceName.lowercase()
        return lower.contains("nosfet") || lower.contains("apex") ||
               lower.contains("aero") || lower.contains("aeon") || lower.contains("xeno")
    }

    override fun modelByMajorVersion(version: Int): String {
        return when (version) {
            42 -> "Nosfet Apex"
            43 -> "Nosfet Aero"
            44 -> "Nosfet Aeon"
            else -> "Nosfet"
        }
    }

    override fun estimateBatteryPercent(voltageRaw: Int, majorVersion: Int): Int {
        val battery = when (majorVersion) {
            43 -> ((voltageRaw - 9600) / (12525.0 - 9600.0) * 100.0)
            42, 44 -> ((voltageRaw - 11520) / (15030.0 - 11520.0) * 100.0)
            else -> ((voltageRaw - 9600) / (12525.0 - 9600.0) * 100.0)
        }
        return battery.roundToInt().coerceIn(0, 100)
    }

    override fun bmsCellCount(majorVersion: Int?): Int = when (majorVersion) {
        42, 44 -> 36
        43 -> 30
        else -> super.bmsCellCount(majorVersion)
    }
}
