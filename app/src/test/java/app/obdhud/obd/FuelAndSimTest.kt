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

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FuelAndSimTest {

    @Test fun litersPerHourFromMaf() {
        // 10 g/s air → 10*3600/(14.7*737) ≈ 3.32 L/h
        assertEquals(3.32, FuelMath.litersPerHour(10.0), 0.01)
    }

    @Test fun litersPer100KmNullWhenStopped() {
        assertNull(FuelMath.litersPer100Km(3.0, 0))
        assertEquals(3.32 / 100 * 100, FuelMath.litersPer100Km(10.0, 100)!!, 0.01)
    }

    @Test fun tripIntegratesDistanceAndSkipsGaps() {
        val t = TripComputer()
        val d = ObdData(speedKmh = 72, mafGs = 10.0)
        t.update(d, 0)
        repeat(10) { t.update(d, (it + 1) * 1_000L) } // 10 s at 72 km/h = 200 m
        assertEquals(0.2, t.stats.distanceKm, 1e-6)
        t.update(d, 60_000) // 50 s gap (reconnect) ignored
        assertEquals(0.2, t.stats.distanceKm, 1e-6)
    }

    @Test fun simulatorStaysPlausibleOverTenMinutes() {
        val car = SimCar(Random(7))
        var maxSpeed = 0
        var sawIdle = false
        repeat(6_000) {
            car.step(0.1)
            val d = car.data()
            assertTrue(d.speedKmh!! in 0..140)
            assertTrue(d.rpm!! in 600..6000)
            assertTrue(d.throttlePct!! in 0..100)
            maxSpeed = maxOf(maxSpeed, d.speedKmh)
            if (d.speedKmh == 0 && it > 100) sawIdle = true
        }
        assertTrue("never accelerated", maxSpeed >= 50)
        assertTrue("never stopped", sawIdle)
    }

    @Test fun simulatedSourceEmits() = runTest {
        val s = SimulatedObdSource(sampleHz = 1000.0).readings().first()
        assertEquals(ConnState.Simulated, s.state)
    }
}
