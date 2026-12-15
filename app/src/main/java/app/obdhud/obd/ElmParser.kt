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
 * Pure parsing of ELM327 text responses. No Android dependencies, so it is unit-tested on the JVM.
 *
 * Written for cheap clones: copes with the '>' prompt, echo left on, "SEARCHING...",
 * "BUS INIT: ...OK", CR/LF soup, spaces on or off, CAN headers a clone left on despite ATH0,
 * several ECUs answering, ISO-TP multi-frame lines ("0: 41 0D ..."), and stray garbage bytes.
 */
object ElmParser {

    /** Error words an ELM327 prints instead of data. */
    private val ERRORS = listOf(
        "NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS BUSY", "FB ERROR",
        "DATA ERROR", "STOPPED", "ERROR", "?", "BUFFER FULL", "LV RESET", "ACT ALERT", "<RX ERROR",
    )

    private val FRAME_LINE = Regex("^([0-9A-Fa-f]):\\s*(.*)$")

    /** Split a raw response into meaningful lines (prompt, noise and echo removed). */
    fun lines(raw: String, echoedCommand: String? = null): List<String> {
        val echo = echoedCommand?.replace(" ", "")
        return raw.replace('>', '\n')
            .filter { it == '\n' || it == '\r' || it in ' '..'~' } // drop non-printable garbage
            .split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.startsWith("SEARCHING", ignoreCase = true) }
            .filterNot { it.startsWith("BUS INIT", ignoreCase = true) }
            .filterNot { echo != null && it.replace(" ", "").equals(echo, ignoreCase = true) }
    }

    /** True if the response is an error / no-data answer rather than a value. */
    fun isError(raw: String, command: String? = null): Boolean {
        val ls = lines(raw, command)
        if (ls.isEmpty()) return true
        return ls.all { line -> ERRORS.any { line.uppercase().startsWith(it) } }
    }

    /** True if an AT command was accepted ("OK", or any non-error text such as a version banner). */
    fun isOk(raw: String, command: String? = null): Boolean = !isError(raw, command)

    /** True if the raw bytes contain something that is clearly line noise (baud mismatch, BLE junk). */
    fun hasGarbage(raw: String): Boolean = raw.any { it != '\r' && it != '\n' && it != '\t' && it !in ' '..'~' }

    /**
     * Candidate byte sequences for each line. With spaces we trust the tokens. Without spaces a
     * line can be byte-aligned from offset 0 or, behind a 3-digit CAN ID ("7E8…"), offset 1.
     * ISO-TP frames ("0: …", "1: …") are joined into one sequence.
     */
    private fun byteCandidates(raw: String): List<IntArray> {
        val out = ArrayList<IntArray>()
        val frames = StringBuilder()
        for (line in lines(raw)) {
            val up = line.uppercase()
            val fm = FRAME_LINE.find(up)
            if (fm != null) { frames.append(fm.groupValues[2].replace(" ", "")); continue }
            if (up.any { it !in "0123456789ABCDEF " }) continue
            if (up.contains(' ')) {
                val tok = up.split(' ').filter { it.isNotEmpty() }
                // A 3-digit CAN ID token is a header; skip it, keep the 2-digit bytes.
                out += tok.filter { it.length == 2 }.map { it.toInt(16) }.toIntArray()
            } else {
                out += pairs(up, 0)
                if (up.length % 2 == 1) out += pairs(up, 1)
            }
        }
        if (frames.isNotEmpty()) out += pairs(frames.toString(), 0)
        return out
    }

    private fun pairs(hex: String, offset: Int): IntArray =
        IntArray((hex.length - offset) / 2) { hex.substring(offset + it * 2, offset + it * 2 + 2).toInt(16) }

    /** Return the data bytes that follow "41 <pid>" for a mode 01 query, or null. */
    fun mode01Bytes(pid: Int, raw: String): IntArray? {
        for (b in byteCandidates(raw)) {
            for (i in 0 until b.size - 1) {
                if (b[i] == 0x41 && b[i + 1] == pid && i + 2 < b.size) return b.copyOfRange(i + 2, b.size)
            }
        }
        return null
    }

    /** Number of data bytes each supported PID returns. */
    fun dataLength(pid: Int): Int = when (pid) {
        Pid.RPM, Pid.MAF, Pid.FUEL_RATE -> 2
        Pid.SPEED, Pid.COOLANT, Pid.INTAKE_TEMP, Pid.THROTTLE, Pid.ENGINE_LOAD, Pid.FUEL_LEVEL, Pid.AMBIENT_TEMP, Pid.OIL_TEMP, Pid.MAP -> 1
        else -> -1
    }

    /** Decode PID data bytes to an engineering value. */
    fun decodeBytes(pid: Int, b: IntArray): Double? {
        if (dataLength(pid) < 0 || b.size < dataLength(pid)) return null
        return when (pid) {
            Pid.SPEED, Pid.MAP -> b[0].toDouble()
            Pid.RPM -> (b[0] * 256 + b[1]) / 4.0
            Pid.COOLANT, Pid.INTAKE_TEMP, Pid.AMBIENT_TEMP, Pid.OIL_TEMP -> b[0] - 40.0
            Pid.THROTTLE, Pid.ENGINE_LOAD, Pid.FUEL_LEVEL -> b[0] * 100.0 / 255.0
            Pid.MAF -> (b[0] * 256 + b[1]) / 100.0
            Pid.FUEL_RATE -> (b[0] * 256 + b[1]) / 20.0 // L/h
            else -> null
        }
    }

    /** Decode a mode 01 PID to its engineering value, or null if missing/unsupported. */
    fun decode(pid: Int, raw: String): Double? = mode01Bytes(pid, raw)?.let { decodeBytes(pid, it) }

    /**
     * Decode a multi-PID answer such as "41 0D 32 0C 1A F8" (query "010D0C").
     * Returns only the PIDs that were asked for and fully present.
     */
    fun decodeMulti(pids: List<Int>, raw: String): Map<Int, Double> {
        val result = HashMap<Int, Double>()
        for (b in byteCandidates(raw)) {
            var i = b.indexOfFirstPair(0x41, pids) ?: continue
            i++ // now at the first PID byte
            while (i < b.size) {
                val pid = b[i]
                val len = dataLength(pid)
                if (pid !in pids || len < 0 || i + 1 + len > b.size) break
                decodeBytes(pid, b.copyOfRange(i + 1, i + 1 + len))?.let { result.putIfAbsent(pid, it) }
                i += 1 + len
            }
        }
        return result
    }

    /**
     * PIDs reported by a "supported PIDs" answer (0100, 0120, 0140, 0160), united over all ECUs that
     * replied. Null if no valid answer was found. [base] is 0x00, 0x20, 0x40 or 0x60.
     */
    fun supportedPids(base: Int, raw: String): Set<Int>? {
        var found: MutableSet<Int>? = null
        for (b in byteCandidates(raw)) {
            val i = (0 until b.size - 5).firstOrNull { b[it] == 0x41 && b[it + 1] == base } ?: continue
            val set = found ?: sortedSetOf<Int>().also { found = it }
            for (bit in 0 until 32) {
                if (b[i + 2 + bit / 8] and (0x80 shr (bit % 8)) != 0) set += base + bit + 1
            }
        }
        return found
    }

    private fun IntArray.indexOfFirstPair(first: Int, seconds: List<Int>): Int? =
        (0 until size - 1).firstOrNull { this[it] == first && this[it + 1] in seconds }

    private val VOLT = Regex("""(\d{1,2}(?:\.\d+)?)\s*V""", RegexOption.IGNORE_CASE)

    /** Parse an ATRV answer such as "12.6V" or "14.1 V". */
    fun parseVoltage(raw: String): Double? =
        lines(raw, "ATRV").firstNotNullOfOrNull { VOLT.find(it)?.groupValues?.get(1)?.toDoubleOrNull() }
}

object Pid {
    const val ENGINE_LOAD = 0x04
    const val COOLANT = 0x05
    const val MAP = 0x0B // intake manifold pressure, kPa
    const val RPM = 0x0C
    const val SPEED = 0x0D
    const val INTAKE_TEMP = 0x0F
    const val MAF = 0x10
    const val THROTTLE = 0x11
    const val FUEL_LEVEL = 0x2F
    const val AMBIENT_TEMP = 0x46
    const val OIL_TEMP = 0x5C
    const val FUEL_RATE = 0x5E

    /** "01" + PIDs, e.g. command(SPEED, RPM) = "010D0C". [responses] appends the count hint digit. */
    fun command(vararg pids: Int, responses: Int? = null): String =
        "01" + pids.joinToString("") { "%02X".format(it) } + (responses?.toString() ?: "")
}
