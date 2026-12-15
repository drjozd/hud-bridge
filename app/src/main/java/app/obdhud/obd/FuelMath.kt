/*
 * Copyright 2026 UsuCap.io
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.obdhud.obd

/**
 * MAF-based fuel estimates for a petrol engine at stoichiometric mixture.
 * Diesel runs lean, so these numbers read high on a diesel; treat them as indicative.
 */
object FuelMath {
    private const val AFR_PETROL = 14.7
    private const val PETROL_DENSITY_G_PER_L = 737.0

    /** Litres per hour from mass air flow in g/s. */
    fun litersPerHour(mafGs: Double): Double = mafGs * 3600.0 / (AFR_PETROL * PETROL_DENSITY_G_PER_L)

    /**
     * Air flow in g/s from manifold pressure (speed-density), for cars without an air flow sensor.
     * Good to roughly ±15 %: volumetric efficiency is assumed, and fuel cut-off when coasting isn't seen.
     */
    fun airFlowGs(mapKpa: Int, rpm: Int, intakeC: Int, engineL: Double): Double =
        mapKpa * engineL / (0.287 * (intakeC + 273.15)) * rpm / 120.0 * 0.85

    /** L/100 km, or null when (nearly) stopped, where the figure is meaningless. */
    fun litersPer100Km(mafGs: Double, speedKmh: Int): Double? =
        if (speedKmh < 5) null else litersPerHour(mafGs) / speedKmh * 100.0
}

data class TripStats(val distanceKm: Double = 0.0, val fuelL: Double = 0.0) {
    /** Trip average L/100 km once there is enough distance to be meaningful. */
    val avgLPer100Km: Double? get() = if (distanceKm < 0.2) null else fuelL / distanceKm * 100.0
}

/** Integrates speed and fuel rate over time. Gaps longer than 5 s (reconnects) are skipped. */
class TripComputer {
    private var lastMs: Long? = null
    var stats = TripStats()
        private set

    fun update(data: ObdData, nowMs: Long): TripStats {
        val prev = lastMs
        lastMs = nowMs
        if (prev == null) return stats
        val dtMs = nowMs - prev
        if (dtMs <= 0 || dtMs > 5_000) return stats
        val dtH = dtMs / 3_600_000.0
        val dist = (data.speedKmh ?: 0) * dtH
        val fuel = data.mafGs?.let { FuelMath.litersPerHour(it) * dtH } ?: 0.0
        stats = TripStats(stats.distanceKm + dist, stats.fuelL + fuel)
        return stats
    }

    fun reset() { stats = TripStats(); lastMs = null }
}
