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

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** A scripted ELM327. [reply] maps a command to the text it prints before the prompt (null = silence). */
private class FakeElm(
    private val echo: Boolean = false,
    private val reply: (String) -> String?,
) : ElmTransport() {
    override val label = "fake"
    val sent = mutableListOf<String>()
    override suspend fun open() = Unit
    override suspend fun write(bytes: ByteArray) {
        val cmd = String(bytes).trim()
        if (cmd.isEmpty()) { incoming.trySend(">".toByteArray()); return } // resync CR
        sent += cmd
        val r = reply(cmd) ?: return
        val text = (if (echo) "$cmd\r" else "") + r + "\r\r>"
        incoming.trySend(text.toByteArray(Charsets.ISO_8859_1))
    }
    override fun close() = Unit
}

private class Stop : RuntimeException()

class ElmProtocolTest {

    private suspend fun collect(p: ElmProtocol, n: Int): List<ObdData> {
        val out = mutableListOf<ObdData>()
        try {
            p.poll { d, _ -> out += d; if (out.size >= n) throw Stop() }
        } catch (_: Stop) {}
        return out
    }

    /** Cheap clone: echo stuck on, '?' to ATAT/ATRV/multi-PID/count hint, SEARCHING on first query. */
    private fun cheapClone() = FakeElm(echo = true) { cmd ->
        when {
            cmd == "ATZ" -> "\u0000ÿELM327 v1.5"
            cmd.startsWith("ATAT") || cmd == "ATRV" -> "?"
            cmd.startsWith("AT") -> "OK"
            cmd == "0100" -> "SEARCHING...\r4100BE3EB811"
            cmd == "010D" -> "41 0D 32"
            cmd == "010C" -> "41 0C 1A F8"
            cmd == "0105" -> "BUS INIT: ...OK\r41 05 82"
            cmd == "012F" -> "NO DATA"
            else -> "?" // multi-PID and count hint not understood
        }
    }

    @Test fun cheapCloneFallsBackToSinglePids() = runTest {
        val elm = cheapClone()
        val p = ElmProtocol(elm)
        p.initialise()
        assertEquals(ElmProtocol.Caps(multiPid = false, countHint = false, adaptiveTiming = "none"), p.caps)

        val data = collect(p, 60)
        assertEquals(50, data.last().speedKmh)
        assertEquals(1726, data.last().rpm)
        // Fast loop dominates: almost everything sent after init is 010D / 010C.
        val polled = elm.sent.dropWhile { it != "010D1" }.drop(1)
        val fast = polled.count { it == "010D" || it == "010C" }
        assertTrue("fast=$fast of ${polled.size}", fast >= polled.size * 0.9)
        assertEquals(90, data.last().coolantC) // rare extra still arrives
    }

    @Test fun goodAdapterUsesMultiPidAndCountHint() = runTest {
        val elm = FakeElm { cmd ->
            when {
                cmd.startsWith("AT") -> "OK"
                cmd == "0100" -> "4100BE3EB811"
                cmd == "010D0C" || cmd == "010D0C1" -> "410D320C1AF8"
                cmd == "010D1" -> "410D32"
                else -> "NO DATA"
            }
        }
        val p = ElmProtocol(elm)
        p.initialise()
        assertEquals(ElmProtocol.Caps(multiPid = true, countHint = true, adaptiveTiming = "AT2"), p.caps)
        val data = collect(p, 5)
        assertEquals(50, data.last().speedKmh)
        assertEquals(1726, data.last().rpm)
        assertTrue(elm.sent.contains("010D0C1"))
    }

    @Test fun multiPidThatLiesIsDisabledAtRuntime() = runTest {
        // Probe answers fine, then the clone starts returning junk for multi queries.
        var probing = true
        val elm = FakeElm { cmd ->
            when {
                cmd.startsWith("AT") -> "OK"
                cmd == "0100" -> "4100BE3EB811"
                cmd.startsWith("010D0C") -> if (probing) "410D320C1AF8" else "STOPPED"
                cmd == "010D" || cmd == "010D1" -> "410D32"
                cmd == "010C" || cmd == "010C1" -> "410C1AF8"
                else -> "NO DATA"
            }
        }
        val p = ElmProtocol(elm)
        p.initialise()
        probing = false
        val data = collect(p, 20)
        assertFalse(p.caps.multiPid)
        assertEquals(50, data.last().speedKmh)
    }

    @Test fun onlyPollsWhatTheCarSupports() = runTest {
        var ns = 0L
        val clock = { ns }
        val elm = FakeElm { cmd ->
            when {
                cmd == "ATRV" -> "14.1V"
                cmd.startsWith("AT") -> "OK"
                cmd == "0100" -> "4100BE3FB811" // has air flow (10), continues at 20
                cmd == "0120" -> "412000020001" // has fuel level (2F), continues at 40
                cmd == "0140" -> "414040000000" // no fuel rate (5E), no block 60
                cmd == "010D0C" || cmd == "010D0C1" -> { ns += 100_000_000; "410D320C1AF8" }
                cmd == "012F" -> "412F80"
                cmd == "0110" -> "41100400"
                cmd == "0105" -> "410582"
                else -> "NO DATA"
            }
        }
        val p = ElmProtocol(elm, nanoTime = clock, slowIntervals = ElmProtocol.BRIDGE_SLOW)
        p.initialise()
        val d = collect(p, 400).last() // 40 s
        assertEquals(50, d.fuelPct); assertEquals(10.24, d.mafGs!!, 1e-9); assertEquals(90, d.coolantC); assertEquals(14.1, d.voltage!!, 1e-9)
        assertFalse("asked for an unsupported PID", elm.sent.contains("015E"))
        assertFalse(elm.sent.contains("0160"))
        assertTrue(0x2F in p.stats().supported)
        val polled = elm.sent.dropWhile { it != "010D0C1" }.drop(1)
        val slow = polled.count { it != "010D0C1" }
        assertTrue("slow=$slow in 40 s", slow in 10..27)
        // never two slow questions in a row
        assertTrue(polled.zipWithNext().none { (a, b) -> a != "010D0C1" && b != "010D0C1" })
    }

    /** A slow question must not hold back the speed that came before it. */
    @Test fun speedIsPassedOnBeforeSlowQuestions() = runTest {
        var ns = 0L
        var answered = 0L
        val elm = FakeElm { cmd ->
            when {
                cmd.startsWith("AT") -> "OK"
                cmd == "0100" -> "4100BE3EB811"
                cmd.startsWith("010D0C") -> { ns += 190_000_000; answered = ns / 1_000_000; "410D320C1AF8" }
                cmd == "0105" -> { ns += 400_000_000; "41055A" }
                else -> { ns += 400_000_000; "NO DATA" }
            }
        }
        val p = ElmProtocol(elm, nanoTime = { ns }, slowIntervals = ElmProtocol.BRIDGE_SLOW, wallMs = { ns / 1_000_000 })
        p.initialise()
        var n = 0
        var last = 0L
        try {
            p.poll { d, _ ->
                assertEquals("held back", answered, ns / 1_000_000)
                assertEquals(answered, d.answeredAt)
                assertTrue("same answer sent twice", answered > last)
                last = answered
                if (++n == 200) { assertEquals(50, d.coolantC); throw Stop() }
            }
        } catch (_: Stop) {}
        assertEquals(200, n)
        assertTrue(elm.sent.contains("0105"))
    }

    /** Replies copied from the adapter log of a 2023 VW T-Cross: two ECUs answer, no air flow sensor. */
    @Test fun realTCrossReplies() = runTest {
        var ns = 0L
        val elm = FakeElm { cmd ->
            when {
                cmd == "ATRV" -> "14.5V"
                cmd.startsWith("AT") -> "OK"
                cmd == "0100" -> "SEARCHING...\r410098180001\r4100BE3EA013"
                cmd == "0120" -> "412000020000" // not in the log; fuel level is known to work
                cmd.startsWith("010D0C") -> { ns += 190_000_000; "410D320C1AF8\r410D320C1AF8" }
                cmd == "0105" -> "410569\r410569"
                cmd == "012F" -> "412F59"
                cmd == "010F" -> "410F48"
                cmd == "010B" -> "410B5A"
                cmd == "0111" -> "41112E"
                cmd == "0104" -> "410440\r410449"
                else -> "NO DATA"
            }
        }
        val p = ElmProtocol(elm, nanoTime = { ns }, slowIntervals = ElmProtocol.BRIDGE_SLOW)
        p.initialise()
        val d = collect(p, 300).last()
        assertEquals(35, d.fuelPct); assertEquals(90, d.mapKpa); assertEquals(65, d.coolantC); assertEquals(32, d.intakeC)
        assertFalse(elm.sent.any { it == "0110" || it == "015E" || it == "0140" })
    }

    @Test fun ignitionOffFailsInit() = runTest {
        val elm = FakeElm { cmd -> if (cmd.startsWith("AT")) "OK" else "SEARCHING...\rUNABLE TO CONNECT" }
        try {
            ElmProtocol(elm).initialise(); fail("expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("ignition"))
        }
    }

    @Test fun silentAdapterEventuallyGivesUp() = runTest {
        var answering = true
        val elm = FakeElm { cmd ->
            when {
                cmd.startsWith("AT") -> "OK"
                cmd == "0100" -> if (answering) "4100BE3EB811" else null
                else -> if (answering) "NO DATA" else null
            }
        }
        val p = ElmProtocol(elm, nanoTime = { testScheduler.currentTime * 1_000_000 }) // what is done depends on time
        p.initialise()
        answering = false
        try {
            collect(p, 1_000); fail("expected IOException")
        } catch (e: IOException) {
            // warm reset was attempted before giving up
            assertTrue(elm.sent.contains("ATWS"))
        }
    }
}
