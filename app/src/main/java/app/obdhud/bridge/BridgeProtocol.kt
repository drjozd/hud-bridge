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

package app.obdhud.bridge

import app.obdhud.obd.ConnState
import app.obdhud.obd.ErrorKind
import app.obdhud.obd.ObdSnapshot
import java.util.Locale

/**
 * Wire format for the iO mini app: one JSON object per line on 127.0.0.1:35100.
 * Protocol version 2. OBD HUD reads exactly this format, so a change here needs a new VERSION.
 * spd/rpm are null unless the car is actually answering, so the HUD can fall back to GPS.
 */
object BridgeProtocol {
    const val PORT = 35100
    const val VERSION = 2
    const val MAX_LINE = 4096

    /** [silent]: the car has stopped answering for now. Its last speed must not be shown as current.
     *  [at]: when the adapter answered; only for a line that carries a new answer, never a repeat. */
    fun encode(
        s: ObdSnapshot, rangeKm: Int? = null, lPer100: Double? = null,
        carRev: String? = null, app: String = BuildConfig.VERSION_NAME, silent: Boolean = false,
        at: Long? = null,
    ): String {
        val live = s.state is ConnState.Connected || s.state is ConnState.Simulated
        val fresh = live && !silent
        // The rate covers the last 3 s: zero means queries are going out but no answer comes back.
        val spd = if (fresh && s.link?.perPidHz?.get("SPD") != 0.0) s.data.speedKmh else null
        val rpm = if (fresh && s.link?.perPidHz?.get("RPM") != 0.0) s.data.rpm else null
        val hz = if (silent) 0.0 else s.link?.totalHz ?: 0.0
        return buildString {
            append("{\"v\":$VERSION,\"app\":\"${escape(app)}\",\"state\":\"${state(s)}\"")
            append(",\"spd\":${spd ?: "null"},\"rpm\":${rpm ?: "null"}")
            append(String.format(Locale.US, ",\"hz\":%.1f", hz))
            if (at != null && (spd != null || rpm != null)) append(",\"at\":$at")
            append(",\"st\":\"${escape(status(s))}\"")
            carRev?.let { append(",\"carRev\":\"${escape(it)}\"") }
            if (live) append(extras(s, rangeKm, lPer100))
            append("}\n")
        }
    }

    private fun extras(s: ObdSnapshot, rangeKm: Int?, lPer100: Double?): String = buildString {
        s.data.fuelPct?.let { append(",\"fuel\":$it") }
        rangeKm?.let { append(",\"rng\":$it") }
        if (rangeKm != null && lPer100 != null) append(String.format(Locale.US, ",\"avg\":%.1f", lPer100))
        s.data.coolantC?.let { append(",\"clt\":$it") }
        s.data.oilC?.let { append(",\"oil\":$it") }
        s.data.intakeC?.let { append(",\"iat\":$it") }
        s.data.ambientC?.let { append(",\"amb\":$it") }
        s.data.loadPct?.let { append(",\"load\":$it") }
        s.data.throttlePct?.let { append(",\"thr\":$it") }
        s.data.voltage?.let { append(String.format(Locale.US, ",\"volt\":%.1f", it)) }
    }

    /** Machine-readable state, see the table in PROTOCOL.md. */
    fun state(s: ObdSnapshot): String = when (val st = s.state) {
        ConnState.Simulated -> "sim"
        is ConnState.Searching -> "searching"
        is ConnState.Connecting, is ConnState.Initializing -> "connecting"
        is ConnState.Connected -> "connected"
        ConnState.NeedsPermission -> "permission"
        is ConnState.Error -> when (st.kind) {
            ErrorKind.NO_ADAPTER, ErrorKind.ADAPTER_UNREACHABLE -> "searching" // still trying; same advice
            ErrorKind.CAR_SILENT -> "nocar"
            else -> "error"
        }
    }

    fun status(s: ObdSnapshot): String = when (val st = s.state) {
        ConnState.Simulated -> "OBD simulator"
        is ConnState.Searching -> "OBD: ${st.detail}"
        is ConnState.Connecting -> "OBD: connecting ${st.device}"
        is ConnState.Initializing -> "OBD: initialising ${st.device}"
        is ConnState.Connected -> "OBD: ${st.device}" + (s.link?.let { " · ${it.mode}" } ?: "")
        is ConnState.Error -> "OBD: ${st.message} (retry ${st.retryInSec}s)"
        ConnState.NeedsPermission -> "OBD: Bluetooth permission needed"
    }

    private fun escape(s: String): String = buildString {
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append(' ')
            else -> append(c)
        }
    }
}
