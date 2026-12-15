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
import kotlin.math.roundToInt

/** What was learned about the adapter and the car. The source keeps it, so a dropped connection carries on where it was. */
class ElmMemory {
    /** The fastest way of asking that has worked on this adapter. */
    var caps: ElmProtocol.Caps? = null
    /** Supported PIDs, and the 0x20-wide blocks for which the car gave a definite answer. */
    var supported: Set<Int> = emptySet()
    val knownBlocks = HashSet<Int>()
    /** The car's bus as ATDPN names it, such as "A6". Null if the adapter didn't say. */
    var bus: String? = null
    var data = ObdData()
}

/**
 * ELM327 conversation logic, independent of Bluetooth so it can be tested against a fake clone.
 *
 * Priorities: speed and RPM as often as the adapter allows. Everything else is polled rarely.
 * Clone tolerance: '?' on any AT command is ignored, features (multi-PID query, response-count
 * hint, adaptive timing) are probed and only used if they verifiably work, timeouts adapt to the
 * adapter, and line noise triggers a resync.
 *
 * Cars and clones go quiet for a moment now and then (NO DATA, a lost reply, the engine restarting). What is done about
 * it depends on how long it lasts, not on how many questions failed: first just ask again, then in a simpler way; after
 * [SETTLE_MS] set the adapter up again without a reset; after [RESET_MS] reset it. The connection is only given up when
 * the car still doesn't answer after that, or when the adapter itself says nothing at all for [DEAD_MS].
 */
class ElmProtocol(
    private val t: ElmTransport,
    private val nanoTime: () -> Long = System::nanoTime,
    /** Slow values and how often to ask for each (ms). Null = one of [EXTRAS] every [EXTRA_EVERY] cycles. */
    private val slowIntervals: Map<Int, Long>? = null,
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val memory: ElmMemory = ElmMemory(),
) {
    data class Caps(val multiPid: Boolean, val countHint: Boolean, val adaptiveTiming: String)

    var caps = Caps(multiPid = false, countHint = false, adaptiveTiming = "none")
        private set

    val supported: Set<Int> get() = memory.supported
    private val knownBlocks get() = memory.knownBlocks

    private val rates = RateMeter()
    private var timeoutMs = 2_000L
    private var ewmaLatency = 0.0

    /** Reset and configure the adapter, wait for the car, then probe what this clone can do. */
    suspend fun initialise() {
        ElmLog.note("init")
        runCatching { t.command("ATZ", 3_000) } // clones answer ATZ slowly, garbled, or not at all
        delay(500)
        t.drain()
        for (cmd in listOf("ATE0", "ATL0", "ATS0", "ATH0")) tryAt(cmd)
        val at = when {
            tryAt("ATAT2") -> "AT2"
            tryAt("ATAT1") -> "AT1"
            else -> "none"
        }
        tryAt("ATSP0")

        // First OBD query makes the ELM search protocols ("SEARCHING..."), up to ~10 s on clones.
        var r = t.command("0100", 15_000)
        if (ElmParser.isError(r, "0100")) {
            delay(1_000)
            r = t.command("0100", 15_000)
        }
        if (ElmParser.isError(r, "0100")) {
            throw ObdException(ErrorKind.CAR_SILENT, "Car not answering (ignition on?): " + ElmParser.lines(r).joinToString(" ").take(40))
        }
        if (knownBlocks.isEmpty()) scanSupported(r)
        memory.bus = runCatching { t.command("ATDPN", 1_500) }.getOrNull()?.let { r -> ElmParser.lines(r, "ATDPN").firstOrNull { BUS.matches(it) } }
        caps = probe(at)
        memory.caps = caps
        ElmLog.note("caps $caps bus ${memory.bus}")
    }

    /**
     * Set up an adapter that has already worked, in under a second: no reset, no search through all kinds of bus, no probing.
     * False if there is nothing to go by or the adapter doesn't react; then [initialise] is needed.
     */
    suspend fun resume(): Boolean {
        val known = memory.caps ?: return false
        ElmLog.note("quick set-up")
        if (!tryAt("ATE0")) return false
        for (cmd in listOf("ATL0", "ATS0", "ATH0")) tryAt(cmd)
        if (known.adaptiveTiming != "none") tryAt("ATAT" + known.adaptiveTiming.last())
        val bus = memory.bus
        if (bus == null || !tryAt("ATTP$bus")) tryAt("ATSP0")
        caps = known
        return true
    }

    /** Read the supported-PID bitmaps. Never fatal: a block that can't be read just stays unknown. */
    private suspend fun scanSupported(first: String) {
        var raw: String? = first
        var base = 0
        while (raw != null) {
            val set = ElmParser.supportedPids(base, raw) ?: break
            memory.supported = supported + set
            knownBlocks += base
            base += 0x20
            if (base !in set || base > 0x60) break // last PID of a block says whether the next one exists
            raw = try { t.command(Pid.command(base), 3_000) } catch (e: ElmTimeoutException) { null }
        }
        ElmLog.note("supported PIDs: " + supported.joinToString(" ") { "%02X".format(it) })
    }

    /** False only when the car definitely said it does not have this PID. */
    private fun maySupport(pid: Int): Boolean {
        if (pid < 0 || pid in supported) return true
        val block = (pid - 1) / 0x20 * 0x20
        if (block in knownBlocks) return false
        // A missing block is definite too if an earlier block said there is no next one.
        return (0x20..block step 0x20).none { (it - 0x20) in knownBlocks && it !in supported }
    }

    private suspend fun probe(at: String): Caps {
        val multi = runCatching {
            val m = ElmParser.decodeMulti(FAST, t.command(Pid.command(*FAST.toIntArray()), 3_000))
            m.keys.containsAll(FAST)
        }.getOrDefault(false)
        // The count hint ("010D1") lets the ELM return right after the first answer instead of
        // waiting out its timer. Only keep it if the reply is valid with it.
        val hintCmd = if (multi) Pid.command(*FAST.toIntArray(), responses = 1) else Pid.command(Pid.SPEED, responses = 1)
        val hint = runCatching {
            val r = t.command(hintCmd, 3_000)
            if (multi) ElmParser.decodeMulti(FAST, r).keys.containsAll(FAST) else ElmParser.decode(Pid.SPEED, r) != null
        }.getOrDefault(false)
        return Caps(multi, hint, at)
    }

    /** AT command whose failure is not fatal. Returns true if the adapter accepted it. */
    private suspend fun tryAt(cmd: String): Boolean = try {
        ElmParser.isOk(t.command(cmd, 1_500), cmd)
    } catch (e: ElmTimeoutException) {
        false
    }

    private fun nowMs() = nanoTime() / 1_000_000

    /** Ways of asking for speed and RPM, fastest first. */
    private fun waysToAsk(best: Caps) = listOf(best, best.copy(countHint = false), best.copy(multiPid = false, countHint = false)).distinct()

    /** Poll forever. Throws IOException when the link is beyond saving (caller reconnects). */
    suspend fun poll(onData: suspend (ObdData, LinkStats) -> Unit) {
        var d = memory.data.copy(speedKmh = null, rpm = null, answeredAt = null)
        var cycle = 0
        var failures = 0
        var resets = 0
        var settled = false
        var answeredMs = nowMs() // last speed or RPM
        var heardMs = answeredMs // last reply of any kind
        var ways = waysToAsk(memory.caps ?: caps)
        var way = ways.indexOf(caps).coerceAtLeast(0)
        var retryBestMs = 0L
        var retryGapMs = RETRY_BEST_MS
        var tryingBest = false
        var extraIdx = 0
        val slow = slowIntervals?.let { SlowScheduler(pickSlow(it)) }
        slow?.let { ElmLog.note("slow values: " + it.pids.joinToString(" ") { p -> name(p) }) }
        val extras = EXTRAS.filter { maySupport(it) }.toMutableList()
        val misses = HashMap<Int, Int>()

        while (true) {
            cycle++
            var gotFast = false
            var reply: String?
            caps = ways[way]

            // ---- speed + RPM ----
            if (caps.multiPid) {
                reply = ask(Pid.command(*FAST.toIntArray(), responses = if (caps.countHint) 1 else null))
                val m = reply?.let { ElmParser.decodeMulti(FAST, it) }.orEmpty()
                m[Pid.SPEED]?.let { d = d.copy(speedKmh = it.roundToInt()); mark("SPD"); gotFast = true }
                m[Pid.RPM]?.let { d = d.copy(rpm = it.roundToInt()); mark("RPM"); gotFast = true }
            } else {
                val pid = if (cycle % 2 == 0) Pid.SPEED else Pid.RPM
                reply = ask(Pid.command(pid, responses = if (caps.countHint) 1 else null))
                val v = reply?.let { ElmParser.decode(pid, it) }
                if (v != null) {
                    d = if (pid == Pid.SPEED) d.copy(speedKmh = v.roundToInt()) else d.copy(rpm = v.roundToInt())
                    mark(if (pid == Pid.SPEED) "SPD" else "RPM"); gotFast = true
                }
            }

            d = d.copy(answeredAt = if (gotFast) wallMs() else null)
            memory.data = d
            // Pass speed and RPM on now: a slow value can take another 0.4 s. It goes out with the next answer.
            if (gotFast) onData(d, stats())

            // ---- recovery ----
            val nowMs = nowMs()
            if (reply != null) heardMs = nowMs
            if (gotFast) {
                if (nowMs - answeredMs > NOTE_MS) ElmLog.note("answers are back after ${nowMs - answeredMs} ms")
                failures = 0; resets = 0; settled = false
                answeredMs = nowMs
                if (way == 0) {
                    tryingBest = false
                } else if (retryBestMs == 0L) {
                    retryBestMs = nowMs + retryGapMs
                } else if (nowMs >= retryBestMs) {
                    // It went quiet and came back while asking in a slower way. That may have been chance: try the fast way again.
                    way = 0; tryingBest = true; retryBestMs = 0L
                    retryGapMs = (retryGapMs * 2).coerceAtMost(RETRY_BEST_MAX_MS)
                }
            } else {
                failures++
                val quiet = nowMs - answeredMs
                if (failures == 1 || failures == 3) ElmLog.note("no speed: ${t.lastCommand} -> ${ElmLog.escape(t.lastReply).take(60)}")
                if (reply != null && RESTARTED.any { it in reply }) {
                    ElmLog.note("the adapter restarted by itself")
                    if (!resume()) initialise()
                } else if (nowMs - heardMs >= DEAD_MS) {
                    ElmLog.note("adapter silent for ${nowMs - heardMs} ms, warm reset")
                    if (runCatching { t.command("ATWS", 3_000) }.isFailure) throw ObdException(ErrorKind.ADAPTER_UNREACHABLE, "Adapter stopped answering")
                    initialise(); heardMs = nowMs(); answeredMs = heardMs
                } else if (quiet >= RESET_MS) {
                    if (resets++ >= 1) throw ObdException(ErrorKind.CAR_SILENT, "No answers from car/adapter")
                    ElmLog.note("no speed for $quiet ms, warm reset + re-init")
                    runCatching { t.command("ATWS", 3_000) }
                    initialise()
                    ways = waysToAsk(caps); way = 0; settled = false
                    answeredMs = nowMs(); heardMs = answeredMs
                } else if (quiet >= SETTLE_MS && !settled) {
                    settled = true
                    ElmLog.note("no speed for $quiet ms")
                    resume(); way = 0
                } else if (tryingBest || failures % 3 == 0) {
                    way = if (tryingBest) ways.lastIndex.coerceAtMost(1) else (way + 1) % ways.size
                    tryingBest = false; retryBestMs = 0L
                    if (ways.size > 1) ElmLog.note("asking differently: ${ways[way]}")
                }
                if (reply != null && failures > 2) delay(50) // it answers at once that there is no data; don't pile up questions
            }

            // ---- slow values: at most one per cycle, only after a good speed/RPM answer ----
            val stretchBefore = slow?.stretch
            slow?.onFastResult(nowMs, ewmaLatency, gotFast)
            if (slow != null && slow.stretch != stretchBefore) ElmLog.note("slow values stretched x${slow.stretch}")
            val slowPid = when {
                slow != null -> if (gotFast) slow.next(nowMs) else null
                cycle % EXTRA_EVERY == 0 && extras.isNotEmpty() -> { extraIdx %= extras.size; extras[extraIdx++] }
                else -> null
            }
            if (slowPid != null) {
                val pid: Int = slowPid
                val raw = query(if (pid == VOLTAGE) "ATRV" else Pid.command(pid), measure = slow == null, longest = SLOW_TIMEOUT)
                val v = raw?.let { if (pid == VOLTAGE) ElmParser.parseVoltage(it) else ElmParser.decode(pid, it) }
                if (v == null) {
                    val m = (misses[pid] ?: 0) + 1
                    misses[pid] = m
                    if (m >= 3) { extras.remove(pid); slow?.remove(pid); ElmLog.note("dropping unsupported ${name(pid)}") }
                } else {
                    misses[pid] = 0
                    mark(name(pid))
                    d = when (pid) {
                        Pid.COOLANT -> d.copy(coolantC = v.roundToInt())
                        Pid.INTAKE_TEMP -> d.copy(intakeC = v.roundToInt())
                        Pid.THROTTLE -> d.copy(throttlePct = v.roundToInt())
                        Pid.ENGINE_LOAD -> d.copy(loadPct = v.roundToInt())
                        Pid.FUEL_LEVEL -> d.copy(fuelPct = v.roundToInt())
                        Pid.MAF -> d.copy(mafGs = v)
                        Pid.FUEL_RATE -> d.copy(fuelRateLh = v)
                        Pid.MAP -> d.copy(mapKpa = v.roundToInt())
                        Pid.AMBIENT_TEMP -> d.copy(ambientC = v.roundToInt())
                        Pid.OIL_TEMP -> d.copy(oilC = v.roundToInt())
                        VOLTAGE -> d.copy(voltage = v)
                        else -> d
                    }
                }
            }
            // No speed this time: still report, so the rates fall and the HUD learns the value is old.
            if (!gotFast) onData(d, stats())
        }
    }

    /** Keep only what the car offers, and only the best of the three ways to work out fuel use. */
    private fun pickSlow(wanted: Map<Int, Long>): Map<Int, Long> {
        val flow = listOf(Pid.FUEL_RATE, Pid.MAF, Pid.MAP).firstOrNull { it in supported }
        return wanted.filterKeys { maySupport(it) && (flow == null || it == flow || it !in listOf(Pid.FUEL_RATE, Pid.MAF, Pid.MAP)) }
    }

    /** Like [ask], but null for an error reply too. */
    private suspend fun query(cmd: String, measure: Boolean = true, longest: Long = MAX_TIMEOUT): String? =
        ask(cmd, measure, longest)?.takeUnless { ElmParser.isError(it, cmd) }

    /** One command with an adaptive timeout. Null on timeout. [measure]: count its latency. */
    private suspend fun ask(cmd: String, measure: Boolean = true, longest: Long = MAX_TIMEOUT): String? = try {
        val r = t.command(cmd, timeoutMs.coerceAtMost(longest))
        val ms = t.lastLatencyMs.toDouble()
        if (measure && !ElmParser.isError(r, cmd)) ewmaLatency = if (ewmaLatency == 0.0) ms else ewmaLatency * 0.8 + ms * 0.2
        timeoutMs = (ewmaLatency * 4).toLong().coerceIn(MIN_TIMEOUT, MAX_TIMEOUT)
        r
    } catch (e: ElmTimeoutException) {
        if (measure) timeoutMs = (timeoutMs * 2).coerceAtMost(MAX_TIMEOUT)
        null
    }

    private fun mark(key: String) = rates.mark(key, nanoTime())

    fun stats(): LinkStats {
        val r = rates.rates(nanoTime())
        val mode = buildString {
            append(if (caps.multiPid) "multi" else "single")
            if (caps.countHint) append("+hint")
            append(" ").append(caps.adaptiveTiming)
        }
        // A multi-PID answer marks SPD and RPM together: count it as one response.
        val responses = if (caps.multiPid) (r["SPD"] ?: 0.0) + r.filterKeys { it != "SPD" && it != "RPM" }.values.sum()
        else r.values.sum()
        return LinkStats(responses, r, mode, ewmaLatency.roundToInt().toLong(), supported)
    }

    companion object {
        const val VOLTAGE = -1 // pseudo-PID for ATRV
        const val EXTRA_EVERY = 25
        const val MIN_TIMEOUT = 1_000L // replies of 760 ms are normal now and then, and breaking one off costs more than waiting
        const val MAX_TIMEOUT = 2_000L
        const val SLOW_TIMEOUT = 1_200L // a temperature must not hold up the speed
        const val NOTE_MS = 1_500L
        const val SETTLE_MS = 4_000L
        const val RESET_MS = 9_000L
        const val DEAD_MS = 7_000L
        const val RETRY_BEST_MS = 5_000L
        const val RETRY_BEST_MAX_MS = 300_000L
        private val BUS = Regex("A?[1-9A-C]")
        private val RESTARTED = listOf("ELM327", "LV RESET")
        val FAST = listOf(Pid.SPEED, Pid.RPM)
        val EXTRAS = listOf(Pid.COOLANT, VOLTAGE, Pid.FUEL_LEVEL, Pid.INTAKE_TEMP, Pid.THROTTLE, Pid.ENGINE_LOAD, Pid.MAF)

        /** For the iO bridge, in the order they are first asked for. About one slow question every 2 s in total. */
        val BRIDGE_SLOW: Map<Int, Long> = linkedMapOf(
            Pid.FUEL_LEVEL to 30_000L,
            Pid.FUEL_RATE to 8_000L,
            Pid.MAF to 8_000L,
            Pid.MAP to 8_000L,
            Pid.COOLANT to 15_000L,
            VOLTAGE to 20_000L,
            Pid.AMBIENT_TEMP to 30_000L,
            Pid.OIL_TEMP to 30_000L,
            Pid.INTAKE_TEMP to 30_000L,
            Pid.ENGINE_LOAD to 30_000L,
            Pid.THROTTLE to 30_000L,
        )

        fun name(pid: Int) = when (pid) {
            Pid.SPEED -> "SPD"; Pid.RPM -> "RPM"; Pid.COOLANT -> "CLT"; Pid.INTAKE_TEMP -> "IAT"
            Pid.THROTTLE -> "TPS"; Pid.ENGINE_LOAD -> "LOAD"; Pid.FUEL_LEVEL -> "FUEL"; Pid.MAF -> "MAF"; Pid.FUEL_RATE -> "RATE"
            Pid.AMBIENT_TEMP -> "AMB"; Pid.OIL_TEMP -> "OIL"; Pid.MAP -> "MAP"
            VOLTAGE -> "VOLT"; else -> "%02X".format(pid)
        }
    }
}
