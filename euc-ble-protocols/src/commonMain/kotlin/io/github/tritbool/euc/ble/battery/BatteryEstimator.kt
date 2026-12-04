/*
 *
 *  * Copyright (C) ${YEAR} Gauthier Le Bartz Lyan (Tritbool)
 *  * euc_ble_library — version 1.3.0 — licence GPL-3.0
 *  * https://github.com/Tritbool/euc_ble_library
 *
 */

package io.github.tritbool.euc.ble.battery

import kotlin.math.roundToInt

/**
 * How a wheel's battery percentage is derived when the wheel does not report one itself.
 */
enum class BatteryEstimationMode {
    /** Prefer the smart-BMS gauge SoC (remaining/factory capacity); fall back to the Li-ion curve. */
    BMS_GAUGE,

    /** Always estimate from pack voltage on the Li-ion (NMC) discharge curve. */
    LI_ION_CURVE,

    /** Legacy behaviour: one straight line between [BatteryEstimator.estimate] per-cell endpoints. */
    LEGACY_LINEAR
}

/**
 * Shared voltage/BMS-to-SoC estimator for every wheel brand. All EUC packs are Li-ion (NMC),
 * so a single per-cell discharge curve replaces the per-brand linear guesses; the curve is a
 * fallback because the linear line overestimated the mid-range (106 V on a 30S pack read
 * ~41 % linearly while the wheel's own gauge showed ~26 %).
 */
class BatteryEstimator(val mode: BatteryEstimationMode = BatteryEstimationMode.BMS_GAUGE) {

    /**
     * Estimate the pack SoC.
     * @param voltage pack voltage in volts
     * @param seriesCells cells in series (pack class); unknown/<= 0 yields 0
     * @param bmsSoc gauge SoC reported by the smart BMS, when available
     * @param linearMinPerCell per-cell voltage mapped to 0 % in [BatteryEstimationMode.LEGACY_LINEAR]
     * @param linearMaxPerCell per-cell voltage mapped to 100 % in [BatteryEstimationMode.LEGACY_LINEAR]
     */
    fun estimate(
        voltage: Double,
        seriesCells: Int,
        bmsSoc: Int? = null,
        linearMinPerCell: Double = DEFAULT_LINEAR_MIN_PER_CELL,
        linearMaxPerCell: Double = DEFAULT_LINEAR_MAX_PER_CELL
    ): Int {
        if (voltage <= 0.0 || seriesCells <= 0) return 0
        if (mode == BatteryEstimationMode.BMS_GAUGE && bmsSoc != null) {
            return bmsSoc.coerceIn(0, 100)
        }
        val vPerCell = voltage / seriesCells
        val raw = when (mode) {
            BatteryEstimationMode.LEGACY_LINEAR ->
                ((vPerCell - linearMinPerCell) * 100.0 / (linearMaxPerCell - linearMinPerCell)).roundToInt()
            else -> liIonSocPerCell(vPerCell).toInt()
        }
        return raw.coerceIn(0, 100)
    }

    companion object {
        const val DEFAULT_LINEAR_MIN_PER_CELL = 3.10
        const val DEFAULT_LINEAR_MAX_PER_CELL = 4.15

        private val LI_ION_V_PER_CELL = doubleArrayOf(
            4.20, 4.15, 4.10, 4.05, 4.00, 3.95, 3.90, 3.85, 3.80, 3.75,
            3.70, 3.65, 3.60, 3.55, 3.50, 3.45, 3.40, 3.35, 3.30, 3.20, 3.10
        )
        private val LI_ION_SOC = doubleArrayOf(
            100.0, 96.0, 91.0, 85.0, 78.0, 70.0, 62.0, 54.0, 46.0, 39.0,
            33.0, 28.0, 24.0, 20.0, 15.0, 11.0, 7.0, 4.0, 2.0, 0.5, 0.0
        )

        /** Piecewise-linear SoC for one NMC cell at [vPerCell] volts. */
        fun liIonSocPerCell(vPerCell: Double): Double {
            if (vPerCell >= LI_ION_V_PER_CELL.first()) return 100.0
            if (vPerCell <= LI_ION_V_PER_CELL.last()) return 0.0
            for (i in 1 until LI_ION_V_PER_CELL.size) {
                val vLow = LI_ION_V_PER_CELL[i]
                val vHigh = LI_ION_V_PER_CELL[i - 1]
                if (vPerCell in vLow..vHigh) {
                    val pLow = LI_ION_SOC[i]
                    val pHigh = LI_ION_SOC[i - 1]
                    return pLow + (vPerCell - vLow) * (pHigh - pLow) / (vHigh - vLow)
                }
            }
            return 0.0
        }

        /** SoC from remaining/factory capacity reported by a smart BMS, or null when unknown. */
        fun bmsGaugeSoc(remainingCapacity: Int?, factoryCapacity: Int?): Int? {
            if (remainingCapacity == null || factoryCapacity == null || factoryCapacity <= 0) return null
            return (remainingCapacity * 100.0 / factoryCapacity).roundToInt().coerceIn(0, 100)
        }
    }
}

/** Creates [BatteryEstimator] instances so callers can pick the estimation methodology once. */
object BatteryEstimatorFactory {
    fun create(mode: BatteryEstimationMode = BatteryEstimationMode.BMS_GAUGE): BatteryEstimator =
        BatteryEstimator(mode)
}
