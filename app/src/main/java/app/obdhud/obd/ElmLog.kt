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

import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Raw TX/RX transcript of the ELM327 conversation, for debugging a real adapter after a drive.
 * Written to <external files>/elm-logs/elm-YYYYMMDD-HHMMSS.txt, i.e. on the glasses:
 *   /sdcard/Android/data/app.obdhud/files/elm-logs/
 * Pull with: adb pull /sdcard/Android/data/app.obdhud/files/elm-logs .
 */
object ElmLog {
    private const val MAX_BYTES = 5L * 1024 * 1024
    private var dir: File? = null
    private var file: File? = null
    private var writer: BufferedWriter? = null
    private var startNs = System.nanoTime()
    private var startMs = 0L
    private var sleptMs = 0L
    private var lastFlushNs = 0L

    @Synchronized
    fun init(baseDir: File?) {
        dir = baseDir?.let { File(it, "elm-logs").apply { mkdirs() } }
    }

    /**
     * Note a new connection attempt. All attempts since Start go into one file: with a file each, retries after parking
     * would soon push the drive itself out.
     */
    @Synchronized
    fun newSession(label: String) {
        if (writer == null) open()
        line("--", "session $label")
    }

    /** Start a file. Keeps the 20 most recent ones. */
    private fun open() {
        val d = dir ?: return
        d.listFiles()?.sortedByDescending { it.name }?.drop(19)?.forEach { it.delete() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        file = File(d, "elm-$stamp.txt")
        writer = runCatching { BufferedWriter(FileWriter(file, true)) }.getOrNull()
        startNs = System.nanoTime(); startMs = System.currentTimeMillis(); sleptMs = 0
    }

    fun tx(cmd: String) = line("TX", cmd)
    fun rx(resp: String, ms: Long) = line("RX", "${escape(resp)}  (${ms}ms)")
    fun note(msg: String) = line("--", msg)

    @Synchronized
    private fun line(dirTag: String, text: String) {
        val w = writer ?: return
        val now = System.nanoTime()
        runCatching {
            // The first clock stands still while the phone's processor sleeps, the second doesn't.
            val slept = System.currentTimeMillis() - startMs - (now - startNs) / 1_000_000
            if (slept - sleptMs > 1_000) w.write("-- the phone slept or its clock was changed: ${slept - sleptMs} ms\n")
            sleptMs = slept
            w.write(String.format(Locale.US, "%9.3f %s %s\n", (now - startNs) / 1e9, dirTag, text))
            if (dirTag == "--" || now - lastFlushNs > 1_000_000_000L) { w.flush(); lastFlushNs = now }
            if ((file?.length() ?: 0) > MAX_BYTES) { w.write("-- continues in the next file\n"); close(); open() }
        }
    }

    @Synchronized
    fun close() {
        runCatching { writer?.flush(); writer?.close() }
        writer = null
    }

    fun escape(s: String): String = buildString {
        for (c in s) when (c) {
            '\r' -> append("\\r")
            '\n' -> append("\\n")
            in ' '..'~' -> append(c)
            else -> append("\\x%02x".format(c.code and 0xFF))
        }
    }
}

/** Counts events per key over a sliding window to report rates in Hz. */
class RateMeter(private val windowNs: Long = 3_000_000_000L) {
    private val events = HashMap<String, ArrayDeque<Long>>()

    fun mark(key: String, nowNs: Long) {
        events.getOrPut(key) { ArrayDeque() }.addLast(nowNs)
    }

    fun rates(nowNs: Long): Map<String, Double> = events.mapValues { (_, q) ->
        while (q.isNotEmpty() && nowNs - q.first() > windowNs) q.removeFirst()
        q.size * 1e9 / windowNs
    }

    fun clear() = events.clear()
}
