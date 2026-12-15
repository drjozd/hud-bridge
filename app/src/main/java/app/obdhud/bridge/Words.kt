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

import android.content.Context
import app.obdhud.obd.ConnState
import app.obdhud.obd.ErrorKind
import app.obdhud.obd.ObdSnapshot
import kotlin.math.roundToInt

enum class Tone { IDLE, BUSY, GOOD, PROBLEM }
enum class Fix { NONE, TURN_ON_BLUETOOTH, CHOOSE_ADAPTER, GRANT_PERMISSION }

data class Status(val title: String, val advice: String, val tone: Tone, val fix: Fix = Fix.NONE)

/** Turns connection states into something a driver can act on. */
object Words {
    fun status(s: ObdSnapshot): Status = when (val st = s.state) {
        ConnState.Simulated -> Status("Demo drive", "Made-up numbers, so you can see how everything works without a car.", Tone.GOOD)
        is ConnState.Searching -> Status("Looking for your adapter", "Plug it into the OBD port and turn the ignition on.", Tone.BUSY)
        is ConnState.Connecting -> Status("Connecting to ${st.device}", "This usually takes a few seconds.", Tone.BUSY)
        is ConnState.Initializing -> Status("Talking to your car", "The first answer can take up to 30 seconds.", Tone.BUSY)
        is ConnState.Connected -> Status("Connected to your car", "Reading through ${st.device}.", Tone.GOOD)
        ConnState.NeedsPermission -> Status("Bluetooth isn't allowed", "Allow Nearby devices so OBD Bridge can reach your adapter.", Tone.PROBLEM, Fix.GRANT_PERMISSION)
        is ConnState.Error -> when (st.kind) {
            ErrorKind.BLUETOOTH_OFF -> Status("Bluetooth is off", "Turn it on and OBD Bridge carries on by itself.", Tone.PROBLEM, Fix.TURN_ON_BLUETOOTH)
            ErrorKind.NO_ADAPTER -> Status("No adapter found", "Plug it in, turn the ignition on, then choose it from the list.", Tone.PROBLEM, Fix.CHOOSE_ADAPTER)
            ErrorKind.ADAPTER_UNREACHABLE -> Status("Your adapter isn't answering", "Check that it's plugged in, the ignition is on and no other app is using it. Still trying.", Tone.PROBLEM, Fix.CHOOSE_ADAPTER)
            ErrorKind.CAR_SILENT -> Status("The adapter works, but the car isn't answering", "Turn the ignition on. Some cars only answer with the engine running. Still trying.", Tone.PROBLEM)
            ErrorKind.OTHER -> Status("Connection lost", "Reconnecting by itself.", Tone.PROBLEM)
        }
    }

    /** Without retry countdowns or numbers, so the notification stays calm. */
    fun notification(ctx: Context, s: ObdSnapshot): String = when (s.state) {
        ConnState.Simulated -> ctx.getString(R.string.note_demo)
        else -> status(s).title
    }

    fun speed(kmh: Int, miles: Boolean): Int = if (miles) (kmh * 0.621371).roundToInt() else kmh
    fun distance(km: Int, miles: Boolean): String =
        if (miles) "~${(km * 0.621371 / 5).roundToInt() * 5} mi" else "~$km km"
    fun temperature(c: Int, f: Boolean): String = if (f) "${(c * 9 / 5.0 + 32).roundToInt()} °F" else "$c °C"
}
