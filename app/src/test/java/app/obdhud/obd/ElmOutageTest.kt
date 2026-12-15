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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

/** The car's clone in virtual time: about 230 ms per answer, "SEARCHING..." after a reset, and whatever [fault] says. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SlowClone(private val scope: TestScope, private val fault: (Long, String) -> String?) : ElmTransport() {
    override val label = "clone"
    val sent = mutableListOf<Pair<Long, String>>()
    private var searched = false
    override suspend fun open() = Unit
    override fun close() = Unit
    override suspend fun write(bytes: ByteArray) {
        val cmd = String(bytes).trim()
        if (cmd.isEmpty()) { delay(20); incoming.trySend(">".toByteArray()); return }
        val now = scope.currentTime
        sent += now to cmd
        val f = fault(now, cmd)
        if (f == SILENT) return
        if (f != null && !cmd.startsWith("AT")) {
            if (!searched && cmd == "0100") { delay(5_800); incoming.trySend("SEARCHING...\rUNABLE TO CONNECT\r\r>".toByteArray()); return }
            delay(120); incoming.trySend("$f\r\r>".toByteArray()); return
        }
        delay(if (cmd.startsWith("AT")) 60 else 230)
        val r = when {
            cmd == "ATZ" || cmd == "ATWS" -> { searched = false; "ELM327 v2.1" }
            cmd == "ATRV" -> "14.1V"
            cmd == "ATDPN" -> "A6"
            cmd.startsWith("AT") -> "OK"
            cmd == "0100" -> { searched = true; "SEARCHING...\r410098180001\r4100BE3EA013" }
            cmd == "0120" -> "412000020000"
            cmd.startsWith("010D0C") -> "410D320C1AF8\r410D320C1AF8"
            cmd.startsWith("010D") -> "410D32"
            cmd.startsWith("010C") -> "410C1AF8"
            cmd == "012F" -> "412F80"
            cmd == "0105" -> "410582"
            else -> "NO DATA"
        }
        incoming.trySend("$r\r\r>".toByteArray(Charsets.ISO_8859_1))
    }
    companion object { const val SILENT = "(silent)" }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ElmOutageTest {
    private class Done : RuntimeException()
    /** Longest time without a speed answer, and how the poll ended (null: still running at [untilMs]). */
    private class Result(val longestMs: Long, val end: Throwable?, val proto: ElmProtocol, val sent: List<Pair<Long, String>>, val readings: Int)

    private suspend fun TestScope.drive(untilMs: Long, fault: (Long, String) -> String?): Result {
        val t0 = currentTime
        val elm = SlowClone(this) { t, cmd -> fault(t - t0, cmd) }
        val p = ElmProtocol(elm, nanoTime = { currentTime * 1_000_000 }, slowIntervals = ElmProtocol.BRIDGE_SLOW)
        p.initialise()
        var last = currentTime; var longest = 0L; var n = 0
        val end = try {
            p.poll { d, _ ->
                if (d.answeredAt != null) { longest = maxOf(longest, currentTime - last); last = currentTime; n++ }
                if (currentTime - t0 > untilMs) throw Done()
            }
            null
        } catch (_: Done) { null } catch (e: IOException) { e }
        return Result(maxOf(longest, currentTime - last), end, p, elm.sent, n)
    }

    /** The car says NO DATA for [ms], then answers again. */
    private fun quiet(ms: Long, text: String = "NO DATA") = { t: Long, _: String -> if (t in 30_000 until 30_000 + ms) text else null }

    /** Up to version 1.0.3 nine NO DATA, about 1.2 s, led to a reset: 3 s without the car became 10 s without a speed. */
    @Test fun shortSilenceCostsNoMoreThanItself() = runTest {
        for (text in listOf("NO DATA", "STOPPED", "BUS BUSY", "CAN ERROR", "?", "7F 01 12", "\u0000\u00ff")) for (ms in listOf(300L, 1_300L, 2_000L, 3_000L, 5_000L)) {
            val r = drive(90_000, quiet(ms, text))
            assertEquals("$text for $ms ms", null, r.end)
            assertTrue("$text for $ms ms took ${r.longestMs}", r.longestMs <= ms + 1_600)
            assertTrue("reset after $text for $ms ms", r.sent.none { it.second == "ATWS" })
            assertEquals("fast way of asking lost after $text for $ms ms", ElmProtocol.Caps(true, true, "AT2"), r.proto.caps)
        }
    }

    @Test fun oneLostReplyIsHardlyNoticed() = runTest {
        var lost = 0
        val r = drive(60_000) { t, cmd -> if (t > 20_000 && cmd.startsWith("010D") && lost++ == 0) SlowClone.SILENT else null }
        assertEquals(null, r.end); assertTrue("${r.longestMs}", r.longestMs < 2_000)
    }

    /** The supply dips when the engine starts: the adapter restarts and prints its name. */
    @Test fun adapterThatRestartsIsSetUpAgainAtOnce() = runTest {
        for (text in listOf("LV RESET", "ELM327 v2.1")) {
            var times = 0
            val r = drive(60_000) { t, cmd -> if (t > 20_000 && cmd.startsWith("010D") && times++ == 0) text else null }
            assertEquals(null, r.end); assertTrue("$text: ${r.longestMs}", r.longestMs < 1_500)
            assertEquals(2, r.sent.count { it.second == "ATE0" })
        }
    }

    @Test fun carSwitchedOffIsReported() = runTest {
        val r = drive(90_000) { t, cmd -> if (t > 20_000 && !cmd.startsWith("AT")) "NO DATA" else null }
        assertEquals(ErrorKind.CAR_SILENT, (r.end as ObdException).kind)
        assertTrue("${r.longestMs}", r.longestMs in 9_000..30_000)
    }

    @Test fun deadAdapterIsGivenUpSoon() = runTest {
        val r = drive(90_000) { t, _ -> if (t > 20_000) SlowClone.SILENT else null }
        assertEquals(ErrorKind.ADAPTER_UNREACHABLE, (r.end as ObdException).kind)
        assertTrue("${r.longestMs}", r.longestMs in 7_000..20_000)
    }

    @Test fun reconnectCarriesOnWhereItWas() = runTest {
        val memory = ElmMemory()
        fun proto(elm: ElmTransport) = ElmProtocol(elm, nanoTime = { currentTime * 1_000_000 }, slowIntervals = ElmProtocol.BRIDGE_SLOW, memory = memory)
        assertTrue("nothing known yet", !proto(SlowClone(this) { _, _ -> null }).resume())
        var n = 0
        proto(SlowClone(this) { _, _ -> null }).run { initialise(); try { poll { _, _ -> if (++n == 60) throw Done() } } catch (_: Done) {} }
        val elm = SlowClone(this) { _, _ -> null }; val t0 = currentTime
        var first: ObdData? = null
        proto(elm).run { assertTrue(resume()); try { poll { d, _ -> first = d; throw Done() } } catch (_: Done) {} }
        assertTrue("took ${currentTime - t0} ms", currentTime - t0 < 1_000)
        assertEquals(50, first!!.speedKmh); assertEquals("fuel is kept", 50, first!!.fuelPct)
        assertTrue(elm.sent.none { it.second == "ATZ" || it.second == "0100" })
        assertTrue(elm.sent.any { it.second == "ATTPA6" })
    }

    /** One hour with a fault every two to three minutes, as seen on 13 Dec 2026. A lost connection takes 1.7 s to open, as in the logs. */
    @Test fun anHourWithFaults() = runTest(timeout = kotlin.time.Duration.parse("120s")) {
        val rnd = Random(13)
        class Fault(val from: Long, val to: Long, val text: String)
        val texts = listOf("NO DATA", "NO DATA", "NO DATA", "STOPPED", "BUS BUSY", SlowClone.SILENT, "LV RESET")
        val faults = generateSequence(60_000L) { it + rnd.nextLong(120_000, 180_000) }.takeWhile { it < 3_600_000 }
            .map { Fault(it, it + rnd.nextLong(200, 5_000), texts[rnd.nextInt(texts.size)]) }.toList()
        val memory = ElmMemory()
        val t0 = currentTime; var last = t0; val gaps = mutableListOf<Long>(); var links = 0; var n = 0
        while (currentTime - t0 < 3_600_000) {
            links++
            val elm = SlowClone(this) { t, cmd -> faults.firstOrNull { t - t0 >= it.from && t - t0 < it.to && !(it.text == "LV RESET" && cmd.startsWith("AT")) }?.text }
            try {
                val p = ElmProtocol(elm, nanoTime = { currentTime * 1_000_000 }, slowIntervals = ElmProtocol.BRIDGE_SLOW, memory = memory)
                if (!p.resume()) p.initialise()
                p.poll { d, _ ->
                    if (d.answeredAt != null) { if (currentTime - last > 1_500 && n > 0) gaps += currentTime - last; last = currentTime; n++ }
                    if (currentTime - t0 >= 3_600_000) throw Done()
                }
            } catch (_: Done) { break } catch (_: IOException) { delay(2_000) }
        }
        val faultMs = faults.sumOf { it.to - it.from }
        println("LONG ${faults.size} faults, $faultMs ms in all, longest ${faults.maxOf { it.to - it.from }}; $n readings, $links connections; gaps over 1.5 s: ${gaps.size}, over 3 s: ${gaps.count { it > 3_000 }}, ${gaps.sum()} ms in all, longest ${gaps.maxOrNull()}")
        assertTrue("longest ${gaps.maxOrNull()}", gaps.all { it < 8_000 })
        assertEquals("connections", 1, links)
    }
}
