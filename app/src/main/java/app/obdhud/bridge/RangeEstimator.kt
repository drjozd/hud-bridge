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

package app.obdhud.bridge

import app.obdhud.obd.FuelMath
import app.obdhud.obd.ObdData
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Remaining range from fuel level and recent consumption.
 *
 * Consumption is a distance-weighted average of the last ~[WINDOW_KM] km, using the car's own fuel
 * rate (PID 5E) or, failing that, air flow, or manifold pressure with RPM and engine size (petrol). It starts from [typicalLPer100] and moves to the
 * measured figure as kilometres build up, so a cold start or a traffic jam can't produce silly numbers.
 * Air flow only says something about fuel in a petrol engine, so a diesel needs the car's own fuel rate.
 * If the car reports none of these, [typicalLPer100] is used throughout.
 */
class RangeEstimator(
    var tankL: Double,
    var typicalLPer100: Double,
    var engineL: Double = 1.0,
    /** Measured totals carried over from an earlier drive. */
    km: Double = 0.0,
    litres: Double = 0.0,
    var airFlowCounts: Boolean = true,
) {
    var km = km; private set
    var litres = litres; private set

    private var lastMs: Long? = null
    private var fuelPct: Double? = null

    val lPer100: Double
        get() = ((litres + typicalLPer100 / 100 * PRIOR_KM) / (km + PRIOR_KM) * 100).coerceIn(3.0, 25.0)

    /** True once the figure is mostly measured rather than the typical setting. */
    val measured: Boolean get() = km >= PRIOR_KM

    fun update(d: ObdData, nowMs: Long) {
        val dtMs = lastMs?.let { nowMs - it }
        lastMs = nowMs
        val usable = dtMs != null && dtMs in 1..5_000

        d.fuelPct?.let { raw ->
            // The level sloshes in corners and on hills: follow it with a one-minute time constant.
            val prev = fuelPct
            fuelPct = if (prev == null) raw.toDouble()
            else if (usable) prev + (raw - prev) * (1 - exp(-dtMs!! / 60_000.0)) else prev
        }

        val rate = d.fuelRateLh ?: rateFromAir(d) ?: return
        val speed = d.speedKmh ?: return
        if (!usable) return
        val h = dtMs!! / 3_600_000.0
        val dist = speed * h
        val keep = exp(-dist / WINDOW_KM)
        km = km * keep + dist
        litres = litres * keep + rate * h
    }

    private fun rateFromAir(d: ObdData): Double? {
        if (!airFlowCounts) return null
        d.mafGs?.let { return FuelMath.litersPerHour(it) }
        val map = d.mapKpa ?: return null
        val rpm = d.rpm ?: return null
        return FuelMath.litersPerHour(FuelMath.airFlowGs(map, rpm, d.intakeC ?: 30, engineL))
    }

    /** Rounded to 10 km: anything finer would only flicker. */
    fun rangeKm(): Int? = fuelPct?.let { (it / 100 * tankL / lPer100 * 100 / 10).roundToInt() * 10 }

    /** New car details: the learned consumption belonged to the old ones. */
    fun restart(car: CarProfile) {
        use(car)
        km = 0.0; litres = 0.0
    }

    fun use(car: CarProfile) {
        car.tankL?.let { tankL = it }
        car.typL100?.let { typicalLPer100 = it }
        car.engineL?.let { engineL = it }
        airFlowCounts = car.fuelType != FuelType.DIESEL
    }

    companion object {
        const val WINDOW_KM = 30.0
        const val PRIOR_KM = 5.0
    }
}
