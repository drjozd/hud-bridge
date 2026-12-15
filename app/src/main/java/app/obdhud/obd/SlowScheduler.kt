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
 * Decides when a slow value (fuel, temperatures, ...) may be asked for in between the speed/RPM queries.
 *
 * At most one at a time, never closer together than [minGapMs], each at its own interval. If the adapter
 * gets slower or fails, every wait is stretched (up to [MAX_STRETCH] times) and only relaxed again after
 * a calm spell, so cheap clones and the car's bus are never pushed.
 */
class SlowScheduler(intervalsMs: Map<Int, Long>, private val minGapMs: Long = 1_500) {
    private class Item(val everyMs: Long, var lastMs: Long? = null)

    private val items = LinkedHashMap<Int, Item>().apply { intervalsMs.forEach { (pid, ms) -> put(pid, Item(ms)) } }
    private var lastAnyMs: Long? = null
    private var bestLatency = Double.MAX_VALUE
    private var calmSinceMs = 0L
    private var steppedMs = 0L

    var stretch = 1; private set
    val pids: Set<Int> get() = items.keys

    /** The value to ask for now, or null to stay with speed/RPM. Marks it as asked. */
    fun next(nowMs: Long): Int? {
        val last = lastAnyMs
        if (last != null && nowMs - last < minGapMs * stretch) return null
        // First round in list order, then whatever is most overdue relative to its interval.
        val pick = items.entries.firstOrNull { it.value.lastMs == null }
            ?: items.entries.maxByOrNull { (nowMs - it.value.lastMs!!).toDouble() / it.value.everyMs }
                ?.takeIf { nowMs - it.value.lastMs!! >= it.value.everyMs * stretch }
            ?: return null
        pick.value.lastMs = nowMs
        lastAnyMs = nowMs
        return pick.key
    }

    fun remove(pid: Int) { items.remove(pid) }

    /** Report every speed/RPM round: smoothed response time, and whether it was answered. */
    fun onFastResult(nowMs: Long, latencyMs: Double, ok: Boolean) {
        if (ok && latencyMs > 0) bestLatency = minOf(bestLatency, latencyMs)
        val struggling = !ok || latencyMs > bestLatency * 2 + 40
        if (struggling) {
            // One step every 2 s at most, not one per cycle.
            if (stretch == 1 || nowMs - steppedMs > 2_000) {
                stretch = (stretch * 2).coerceAtMost(MAX_STRETCH)
                steppedMs = nowMs
            }
            calmSinceMs = nowMs
        } else if (stretch > 1 && nowMs - calmSinceMs > 20_000) {
            stretch /= 2
            calmSinceMs = nowMs
        }
    }

    companion object { const val MAX_STRETCH = 8 }
}
