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

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Engine start-stop at a traffic light: the engine is off from [OFF] for [stopMs] with the ignition on, then the starter pulls the
 * voltage down and the adapter restarts ([bootMs]). It comes back with echo and spaces on and has to find the bus again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ElmStartStopTest {
    private class Done : RuntimeException()

    private class Car(val stopMs: Long, val ecuSleeps: Boolean, val restarts: Boolean, val linkDrops: Boolean, val bootMs: Long = 800) {
        val startMs get() = OFF + stopMs
        fun booting(t: Long) = restarts && t in startMs until startMs + bootMs
        fun engineOff(t: Long) = t in OFF until startMs
        var echo = true; var spaces = true; var searched = false
    }

    private class Clone(val scope: TestScope, val car: Car) : ElmTransport() {
        override val label = "clone"
        private val openedAt = scope.currentTime
        private fun gone() = car.linkDrops && openedAt < car.startMs && scope.currentTime >= car.startMs
        override suspend fun open() {
            delay(1_700) // as in the logs
            if (car.booting(scope.currentTime)) throw IOException("read failed, socket might closed")
        }
        override fun close() = Unit
        fun say(s: String) { try { incoming.trySend(s.toByteArray()) } catch (_: ClosedSendChannelException) {} }
        fun cut() { incoming.close(IOException("Adapter closed the connection")) }
        override suspend fun write(bytes: ByteArray) {
            if (gone()) throw IOException("Broken pipe")
            val cmd = String(bytes).trim(); val t = scope.currentTime
            if (car.booting(t)) return
            if (cmd.isEmpty()) { delay(20); say(">"); return }
            val off = car.ecuSleeps && car.engineOff(t)
            val echo = if (car.echo) "$cmd\r" else ""
            when {
                cmd.startsWith("AT") -> delay(60)
                off && !car.searched -> delay(5_800)
                off -> delay(120)
                else -> delay(if (car.searched) 230 else 700)
            }
            if (car.booting(scope.currentTime) || gone()) return // the restart ate the answer
            val rpm = if (car.engineOff(t)) "0000" else "1AF8"; val spd = if (car.engineOff(t)) "00" else "32"
            val body = when {
                cmd == "ATZ" || cmd == "ATWS" -> { car.searched = false; car.echo = true; car.spaces = true; "ELM327 v2.1" }
                cmd == "ATE0" -> { car.echo = false; "OK" }
                cmd == "ATS0" -> { car.spaces = false; "OK" }
                cmd.startsWith("ATTP") -> { car.searched = true; "OK" }
                cmd == "ATRV" -> "12.1V"
                cmd == "ATDPN" -> "A6"
                cmd.startsWith("AT") -> "OK"
                off -> if (car.searched) "NO DATA" else "SEARCHING...\rUNABLE TO CONNECT"
                else -> {
                    val search = if (car.searched) "" else "SEARCHING...\r"; car.searched = true
                    val hex = when {
                        cmd == "0100" -> "410098180001"; cmd == "0120" -> "412000020000"
                        cmd.startsWith("010D0C") -> "410D${spd}0C$rpm"; cmd.startsWith("010D") -> "410D$spd"; cmd.startsWith("010C") -> "410C$rpm"
                        cmd == "012F" -> "412F80"; cmd == "0105" -> "410582"; else -> "NO DATA"
                    }
                    search + if (car.spaces && hex != "NO DATA") hex.chunked(2).joinToString(" ") else hex
                }
            }
            say("$echo$body\r\r>")
        }
    }

    /** [missing]: longest time without car data overall; [after]: from the engine starting again to the first answer after it. */
    private class Outcome(val missing: Long, val after: Long, val links: Int)

    /** The loop of [Elm327Source], which itself needs a phone. */
    private suspend fun TestScope.drive(car: Car): Outcome {
        var memory = ElmMemory(); var last: Long? = null; var longest = 0L; var after = -1L; var links = 0; var attempt = 0; var backoff = 1
        fun justWorked() = last?.let { currentTime - it < 120_000 } ?: false
        val t0 = currentTime
        check(t0 == 0L)
        var live: Clone? = null
        if (car.restarts) launch {
            delay(car.startMs)
            car.echo = true; car.spaces = true; car.searched = false
            if (car.linkDrops) live?.cut()
            delay(car.bootMs); if (!car.linkDrops) live?.say("\r\rELM327 v2.1\r\r>")
        }
        while (true) {
            if (!justWorked()) memory = ElmMemory()
            links++
            val elm = Clone(this, car)
            try {
                elm.open(); live = elm
                val p = ElmProtocol(elm, nanoTime = { currentTime * 1_000_000 }, slowIntervals = ElmProtocol.BRIDGE_SLOW, memory = memory)
                if (!p.resume()) p.initialise()
                attempt = 0; backoff = 1
                p.poll { d, _ ->
                    if (d.answeredAt != null) {
                        last?.let { longest = maxOf(longest, currentTime - it) }; last = currentTime
                        if (after < 0 && currentTime >= car.startMs) after = currentTime - car.startMs
                    }
                    if (currentTime > car.startMs + 60_000) throw Done()
                }
            } catch (_: Done) { return Outcome(longest, after, links) } catch (_: IOException) {
                live = null; attempt++
                if (justWorked()) backoff = minOf(backoff, 2)
                delay(if (attempt == 1 && justWorked()) 300L else backoff * 1000L); backoff = minOf(backoff * 2, 30)
            }
        }
    }

    @Test fun startStop() {
        for (sleeps in listOf(false, true)) for ((restarts, drops) in listOf(false to false, true to false, true to true)) {
            var worstAfter = 0L; var worstExtra = 0L
            for (stop in listOf(5_000L, 8_000L, 12_000L, 15_000L, 20_000L, 30_000L, 45_000L, 60_000L)) runTest {
                val o = drive(Car(stop, sleeps, restarts, drops))
                println("REPRO car ${if (sleeps) "NO DATA" else "RPM 0  "} adapter ${if (drops) "restarts, link lost" else if (restarts) "restarts, link kept" else "stays on"}; engine off ${stop / 1000} s: longest gap ${o.missing} ms, ${o.after} ms after the engine starts, ${o.links} connections")
                worstAfter = maxOf(worstAfter, o.after); worstExtra = maxOf(worstExtra, o.missing - stop)
            }
            if (!sleeps) assertTrue("$worstAfter", worstAfter < 4_500)
            else assertTrue("$worstAfter", worstAfter < 14_000)
        }
    }

    private companion object { const val OFF = 30_000L }
}
