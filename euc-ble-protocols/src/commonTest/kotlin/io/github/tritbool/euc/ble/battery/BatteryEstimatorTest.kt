/*
 *
 *  Copyright (C) 2026 Gauthier Le Bartz Lyan (Tritbool)
 *  euc_ble_library — version 1.2.0 — licence GPL-3.0
 *  https://github.com/Tritbool/euc_ble_library
 *
 */

package io.github.tritbool.euc.ble.battery

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BatteryEstimatorTest {

    private val curve = BatteryEstimatorFactory.create(BatteryEstimationMode.LI_ION_CURVE)
    private val gauge = BatteryEstimatorFactory.create(BatteryEstimationMode.BMS_GAUGE)
    private val legacy = BatteryEstimatorFactory.create(BatteryEstimationMode.LEGACY_LINEAR)

    @Test
    fun liIonCurveIsNotLinearInTheMidRange() {
        // 106 V on a 30S pack: 3.533 V/cell -> 18 % on the NMC curve, ~41 % on the old line.
        assertEquals(18, curve.estimate(106.0, 30))
        assertEquals(100, curve.estimate(126.0, 30))
        assertEquals(0, curve.estimate(93.0, 30))
        assertEquals(46, curve.estimate(76.0, 20))
        assertEquals(0, curve.estimate(0.0, 30))
        assertEquals(0, curve.estimate(106.0, 0))
    }

    @Test
    fun bmsGaugeModePrefersTheGaugeSocAndFallsBackToTheCurve() {
        assertEquals(26, gauge.estimate(106.0, 30, bmsSoc = 26))
        assertEquals(18, gauge.estimate(106.0, 30, bmsSoc = null))
        assertEquals(150.coerceIn(0, 100), gauge.estimate(106.0, 30, bmsSoc = 150))
    }

    @Test
    fun curveModeIgnoresTheGaugeSoc() {
        assertEquals(18, curve.estimate(106.0, 30, bmsSoc = 26))
    }

    @Test
    fun legacyLinearModeReproducesTheOldPerCellLine() {
        // Old KingSong line: 3.10 V/cell = 0 %, 4.15 V/cell = 100 %.
        assertEquals(41, legacy.estimate(106.0, 30))
        assertEquals(100, legacy.estimate(84.0, 20))
        assertEquals(0, legacy.estimate(60.0, 20))
        // Brand-specific endpoints scale exactly like the pack-level legacy line.
        assertEquals(
            legacy.estimate(100.0, 24, linearMinPerCell = 72.0 / 24, linearMaxPerCell = 100.8 / 24),
            ((100.0 - 72.0) / (100.8 - 72.0) * 100.0).toInt()
        )
    }

    @Test
    fun bmsGaugeSocDerivesFromRemainingOverFactoryCapacity() {
        assertEquals(26, BatteryEstimator.bmsGaugeSoc(1560, 6000))
        assertEquals(100, BatteryEstimator.bmsGaugeSoc(6000, 6000))
        assertEquals(null, BatteryEstimator.bmsGaugeSoc(1560, 0))
        assertEquals(null, BatteryEstimator.bmsGaugeSoc(null, 6000))
    }

    @Test
    fun factoryDefaultsToBmsGauge() {
        assertEquals(BatteryEstimationMode.BMS_GAUGE, BatteryEstimatorFactory.create().mode)
    }
}
