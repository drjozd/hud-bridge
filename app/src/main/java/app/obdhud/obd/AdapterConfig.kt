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

import android.content.Context
import android.content.Intent

enum class SourceMode { AUTO, SIM, ELM }
enum class TransportMode { AUTO, SPP, BLE }

/**
 * Adapter settings kept in SharedPreferences: data source, adapter address and transport.
 */
class AdapterConfig(context: Context) {
    private val prefs = context.getSharedPreferences("obdhud", Context.MODE_PRIVATE)

    var source: SourceMode
        get() = enumOr(prefs.getString(KEY_SOURCE, null), SourceMode.AUTO)
        set(v) = prefs.edit().putString(KEY_SOURCE, v.name).apply()

    var mac: String?
        get() = prefs.getString(KEY_MAC, null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString(KEY_MAC, v?.uppercase()).apply()

    /** Transport of the last successful car connection, tried first next time. */
    var lastGood: TransportMode?
        get() = prefs.getString("lastGood", null)?.let { n -> TransportMode.entries.firstOrNull { it.name == n } }
        set(v) {
            prefs.edit().putString("lastGood", v?.name).apply()
            if (v == TransportMode.SPP) classicWorked = true
        }

    /** Classic Bluetooth has carried car data with this adapter, so BLE isn't needed for it. */
    var classicWorked: Boolean
        get() = prefs.getBoolean("classicWorked", false) || lastGood == TransportMode.SPP
        set(v) = prefs.edit().putBoolean("classicWorked", v).apply()

    var transport: TransportMode
        get() = enumOr(prefs.getString(KEY_TRANSPORT, null), TransportMode.AUTO)
        set(v) = prefs.edit().putString(KEY_TRANSPORT, v.name).apply()

    /** Apply adb extras. Returns true if anything changed. */
    fun applyIntent(intent: Intent?): Boolean {
        val x = intent?.extras ?: return false
        var changed = false
        if (x.getBoolean("clear", false)) {
            prefs.edit().clear().apply(); changed = true
        }
        x.getString("source")?.let { s -> enumOrNull<SourceMode>(s)?.let { source = it; changed = true } }
        x.getString("transport")?.let { s -> enumOrNull<TransportMode>(s)?.let { transport = it; changed = true } }
        if (x.containsKey("mac")) {
            val m = x.getString("mac")?.trim().orEmpty()
            mac = if (MAC.matches(m)) m else null
            changed = true
        }
        return changed
    }

    private inline fun <reified E : Enum<E>> enumOr(s: String?, d: E): E = s?.let { enumOrNull<E>(it) } ?: d
    private inline fun <reified E : Enum<E>> enumOrNull(s: String): E? =
        enumValues<E>().firstOrNull { it.name.equals(s.trim(), ignoreCase = true) }

    companion object {
        /**
         * Which way to connect to an adapter that offers both (or doesn't say). Classic comes first and, once it has worked, is
         * the only one: up to 1.0.3 a single successful BLE connection made BLE the first choice from then on, even though all
         * long drives without a drop were on classic. BLE is for adapters where classic has never worked.
         */
        fun pick(classicWorked: Boolean, lastGood: TransportMode?, attempt: Int, justWorked: Boolean): TransportMode = when {
            classicWorked -> TransportMode.SPP
            lastGood == TransportMode.BLE && (justWorked || attempt % 4 != 0) -> TransportMode.BLE
            else -> if (attempt % 2 == 0) TransportMode.SPP else TransportMode.BLE
        }

        private const val KEY_SOURCE = "source"
        private const val KEY_MAC = "mac"
        private const val KEY_TRANSPORT = "transport"
        private val MAC = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")

        /** Names ELM327 dongles advertise. */
        val NAME_PATTERN = Regex("(?i)obd|elm|v-?link|vgate|icar|vlinker|veepeak|konnwei|kiwi|carista")
    }
}
