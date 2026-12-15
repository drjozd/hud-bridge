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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlowSchedulerTest {
    private val plan = linkedMapOf(1 to 5_000L, 2 to 30_000L)

    /** Run at 10 cycles a second and return when each value was asked for. */
    private fun run(s: SlowScheduler, fromMs: Long, toMs: Long, latency: Double = 100.0, ok: Boolean = true): List<Pair<Long, Int>> {
        val out = ArrayList<Pair<Long, Int>>()
        for (t in fromMs until toMs step 100) {
            s.onFastResult(t, latency, ok)
            if (ok) s.next(t)?.let { out += t to it }
        }
        return out
    }

    @Test fun respectsIntervalsAndGap() {
        val asked = run(SlowScheduler(plan), 0, 60_000)
        assertEquals(listOf(1, 2), asked.take(2).map { it.second }) // everything once, in order
        assertTrue(asked.zipWithNext().all { (a, b) -> b.first - a.first >= 1_500 })
        assertTrue(asked.count { it.second == 1 } in 11..12)
        assertEquals(2, asked.count { it.second == 2 })
    }

    @Test fun slowAdapterIsAskedLess() {
        val s = SlowScheduler(plan)
        val normal = run(s, 0, 60_000).size
        val strained = run(s, 60_000, 120_000, latency = 400.0).size
        assertEquals(SlowScheduler.MAX_STRETCH, s.stretch)
        assertTrue("normal=$normal strained=$strained", strained <= normal / 3)
    }

    @Test fun recoversAfterACalmSpell() {
        val s = SlowScheduler(plan)
        run(s, 0, 5_000)
        run(s, 5_000, 6_000, ok = false)
        assertTrue(s.stretch >= 2)
        run(s, 6_000, 100_000)
        assertEquals(1, s.stretch)
    }

    @Test fun nothingLeftToAsk() {
        val s = SlowScheduler(mapOf(1 to 5_000L)); s.remove(1)
        assertNull(s.next(0))
    }
}
