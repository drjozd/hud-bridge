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

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * A plausible petrol car on a mixed drive: idle, accelerate through the gears, cruise, brake,
 * repeat. Lets the HUD be demoed and tested without an adapter.
 */
class SimulatedObdSource(
    /** Samples per second. Default mimics a decent ELM327 clone so the smoothing is exercised. */
    private val sampleHz: Double = 6.0,
    private val random: Random = Random.Default,
) : ObdSource {

    override fun readings(): Flow<ObdSnapshot> = flow {
        val car = SimCar(random)
        val tickMs = (1000.0 / sampleHz).toLong()
        val link = LinkStats(sampleHz, mapOf("SPD" to sampleHz, "RPM" to sampleHz), "sim", 0)
        while (true) {
            car.step(tickMs / 1000.0)
            emit(ObdSnapshot(ConnState.Simulated, car.data(), link))
            delay(tickMs)
        }
    }
}

/** The drive-cycle model, separate from timing so it can be stepped in tests. */
class SimCar(private val random: Random) {
    private enum class Phase { IDLE, ACCEL, CRUISE, BRAKE }

    private val gearRatios = doubleArrayOf(0.0, 120.0, 68.0, 46.0, 35.0, 28.5, 24.0) // rpm per km/h
    private var phase = Phase.IDLE
    private var phaseLeft = 4.0
    private var target = 0.0

    var speed = 0.0; private set
    var rpm = 800.0; private set
    private var gear = 1
    private var throttle = 0.0
    private var coolant = 45.0
    private var intake = 24.0
    private var fuel = 62.0

    fun step(dt: Double) {
        phaseLeft -= dt
        when (phase) {
            Phase.IDLE -> {
                throttle = 0.0
                speed = 0.0
                if (phaseLeft <= 0) startAccel()
            }
            Phase.ACCEL -> {
                throttle = 45.0 + random.nextDouble(-5.0, 15.0)
                val accel = when (gear) { 1 -> 3.2; 2 -> 2.6; 3 -> 1.9; 4 -> 1.4; else -> 1.0 } // m/s²
                speed = min(target, speed + accel * 3.6 * dt)
                if (speed >= target) enter(Phase.CRUISE, random.nextDouble(8.0, 18.0))
            }
            Phase.CRUISE -> {
                throttle = 16.0 + random.nextDouble(-3.0, 6.0)
                speed = (speed + random.nextDouble(-0.4, 0.4)).coerceIn(target - 3, target + 3)
                if (phaseLeft <= 0) {
                    target = if (random.nextDouble() < 0.4) 0.0 else max(30.0, target - random.nextDouble(20.0, 40.0))
                    enter(Phase.BRAKE, 30.0)
                }
            }
            Phase.BRAKE -> {
                throttle = 0.0
                speed = max(target, speed - 3.0 * 3.6 * dt)
                if (speed <= target) {
                    if (target == 0.0) enter(Phase.IDLE, random.nextDouble(4.0, 9.0)) else startAccel()
                }
            }
        }
        updateGearAndRpm(dt)
        coolant = min(90.0 + random.nextDouble(-0.5, 0.5), coolant + 0.6 * dt)
        intake = (intake + random.nextDouble(-0.05, 0.05) + if (speed < 10) 0.01 else -0.01).coerceIn(20.0, 38.0)
        fuel = max(5.0, fuel - (0.0004 + throttle / 100.0 * 0.0015) * dt)
    }

    private fun startAccel() {
        target = listOf(50.0, 70.0, 90.0, 110.0, 130.0).random(random)
        if (target <= speed) target = speed + 30
        enter(Phase.ACCEL, 60.0)
    }

    private fun enter(p: Phase, seconds: Double) { phase = p; phaseLeft = seconds }

    private fun updateGearAndRpm(dt: Double) {
        if (speed < 1) {
            gear = 1
            rpm += ((800.0 + random.nextDouble(-20.0, 20.0)) - rpm) * min(1.0, dt * 4)
            return
        }
        val upshiftAt = if (phase == Phase.ACCEL) 3000.0 else 2100.0
        while (gear < 6 && speed * gearRatios[gear] > upshiftAt) gear++
        while (gear > 1 && speed * gearRatios[gear] < 1250.0) gear--
        val wanted = max(850.0, speed * gearRatios[gear])
        rpm += (wanted - rpm) * min(1.0, dt * 6)
    }

    fun data(): ObdData {
        val load = (throttle * 0.9 + 18 + rpm / 400).coerceIn(10.0, 100.0)
        // MAF ≈ rev/s × ½ × 1.6 L × 1.18 g/L × volumetric efficiency (≈ load)
        val maf = rpm / 60.0 * 0.8 * 1.18 * (load / 100.0)
        return ObdData(
            speedKmh = speed.roundToInt(),
            rpm = rpm.roundToInt(),
            coolantC = coolant.roundToInt(),
            intakeC = intake.roundToInt(),
            throttlePct = throttle.roundToInt(),
            loadPct = load.roundToInt(),
            fuelPct = fuel.roundToInt(),
            mafGs = (maf * 100).roundToInt() / 100.0,
            ambientC = 24,
            oilC = (coolant + 4).roundToInt(),
            voltage = ((14.1 + random.nextDouble(-0.08, 0.08)) * 10).roundToInt() / 10.0,
        )
    }
}
