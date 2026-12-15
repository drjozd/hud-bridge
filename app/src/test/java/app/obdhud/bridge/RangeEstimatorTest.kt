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

import app.obdhud.obd.ObdData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeEstimatorTest {
    /** Drive [seconds] at 10 updates a second. */
    private fun RangeEstimator.drive(seconds: Int, d: ObdData, fromMs: Long = 0): Long {
        for (i in 0..seconds * 10) update(d, fromMs + i * 100L)
        return fromMs + seconds * 1000L
    }

    @Test fun noFuelLevelMeansNoRange() {
        val e = RangeEstimator(40.0, 6.5)
        e.drive(10, ObdData(speedKmh = 100, fuelRateLh = 6.0))
        assertNull(e.rangeKm())
    }

    @Test fun usesTypicalFigureWhenTheCarReportsNoFuelFlow() {
        val e = RangeEstimator(40.0, 6.5)
        e.drive(3600, ObdData(speedKmh = 100, fuelPct = 50))
        assertEquals(310, e.rangeKm()) // 20 L / 6.5 = 307.7
    }

    @Test fun convergesToMeasuredFuelRate() {
        val e = RangeEstimator(40.0, 6.5)
        e.drive(3600, ObdData(speedKmh = 100, fuelPct = 50, fuelRateLh = 5.0)) // 5 L/100 km
        assertEquals(5.0, e.lPer100, 0.3)
        assertTrue(e.rangeKm()!! in 380..410)
    }

    @Test fun airFlowIsUsedWhenThereIsNoFuelRate() {
        val e = RangeEstimator(40.0, 6.5)
        e.drive(3600, ObdData(speedKmh = 100, fuelPct = 50, mafGs = 24.0)) // 7.98 L/h
        assertEquals(7.98, e.lPer100, 0.3)
    }

    @Test fun manifoldPressureGivesPlausibleConsumption() {
        // 1.0 L turbo: idle about 0.5-0.9 L/h, gentle 100 km/h cruise about 4-7 L/100 km
        val idle = app.obdhud.obd.FuelMath.litersPerHour(app.obdhud.obd.FuelMath.airFlowGs(32, 820, 32, 1.0))
        assertTrue("$idle", idle in 0.5..0.9)
        val e = RangeEstimator(40.0, 6.5, 1.0)
        e.drive(3600, ObdData(speedKmh = 100, rpm = 2300, fuelPct = 35, intakeC = 32, mapKpa = 90))
        assertTrue("${e.lPer100}", e.lPer100 in 4.0..7.0)
    }

    @Test fun longIdleStaysSane() {
        val e = RangeEstimator(40.0, 6.5)
        e.drive(1800, ObdData(speedKmh = 0, rpm = 800, fuelPct = 50, fuelRateLh = 0.8))
        assertTrue("${e.lPer100}", e.lPer100 in 6.5..25.0)
    }

    @Test fun gapsAreIgnoredAndSloshIsSmoothed() {
        val e = RangeEstimator(40.0, 6.5)
        var t = e.drive(10, ObdData(speedKmh = 100, fuelPct = 50, fuelRateLh = 6.5))
        val km = e.km
        t += 600_000 // reconnect ten minutes later
        e.update(ObdData(speedKmh = 100, fuelPct = 50, fuelRateLh = 6.5), t)
        assertEquals(km, e.km, 1e-9)
        val before = e.rangeKm()!!
        e.drive(3, ObdData(speedKmh = 100, fuelPct = 40, fuelRateLh = 6.5), t)
        assertTrue(before - e.rangeKm()!! <= 10)
    }

    @Test fun averageCarriesOverBetweenDrives() {
        val a = RangeEstimator(40.0, 6.5)
        a.drive(3600, ObdData(speedKmh = 100, fuelPct = 50, fuelRateLh = 5.0))
        val b = RangeEstimator(40.0, 6.5, km = a.km, litres = a.litres)
        assertEquals(a.lPer100, b.lPer100, 1e-9)
    }

    @Test fun dieselIgnoresAirFlow() {
        val e = RangeEstimator(40.0, 6.5)
        e.use(CarProfile(FuelType.DIESEL, 2.0, 50.0, 5.0))
        e.drive(3600, ObdData(speedKmh = 100, rpm = 2000, fuelPct = 50, mafGs = 60.0, mapKpa = 150))
        assertEquals(5.0, e.lPer100, 1e-9); assertEquals(500, e.rangeKm())
    }

    @Test fun onlyNewFiguresRestartTheAverage() {
        val typed = CarProfile(FuelType.PETROL, 1.0, 40.0, 6.5)
        val hud = typed.copy(name = "VW", rev = "r1")
        assertTrue(hud.keepsAverageOf(typed))
        assertTrue(!hud.copy(rev = "r2").keepsAverageOf(hud))
        assertTrue(!hud.copy(tankL = 50.0).keepsAverageOf(typed))
        val e = RangeEstimator(40.0, 6.5)
        e.drive(3600, ObdData(speedKmh = 100, fuelPct = 50, fuelRateLh = 5.0))
        e.restart(hud.copy(typL100 = 8.0))
        assertEquals(8.0, e.lPer100, 1e-9)
    }
}
