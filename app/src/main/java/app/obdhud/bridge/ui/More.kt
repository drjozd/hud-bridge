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

package app.obdhud.bridge.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.obdhud.bridge.*
import app.obdhud.bridge.R

@Composable
fun Settings(actions: Actions, onBack: () -> Unit, go: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val s = BridgeSettings.get(ctx)
    val miles by s.miles.collectAsStateWithLifecycle()
    val f by s.fahrenheit.collectAsStateWithLifecycle()
    val logging by s.logging.collectAsStateWithLifecycle()
    val name by s.adapterName.collectAsStateWithLifecycle()
    val car by s.car.collectAsStateWithLifecycle()
    val mode by BridgeService.mode.collectAsStateWithLifecycle()
    val autoUpdate by s.autoUpdate.collectAsStateWithLifecycle()
    val updateState by Updates.state.collectAsStateWithLifecycle()
    val newer by Updates.available.collectAsStateWithLifecycle()
    var askCause by rememberSaveable { mutableStateOf(false) }
    // Google Play: charities only, and nothing is paid or unlocked in the app.
    if (askCause) AlertDialog(
        onDismissRequest = { askCause = false },
        title = { Text("Leave OBD Bridge?") },
        text = { Text("This opens a page on usucap.io in your browser, with a list of registered charities. Giving is up to you and changes nothing in the app.") },
        confirmButton = { TextButton({ askCause = false; actions.openCauses() }) { Text("Open browser") } },
        dismissButton = { TextButton({ askCause = false }) { Text("Cancel") } },
        containerColor = Ink.raised,
    )
    Page("Settings", onBack) {
        RowPanel(R.drawable.ic_bluetooth, "Adapter", remember(name) { AdapterFinder.currentName(ctx) } ?: "None chosen", { go(Screen.ADAPTER) })
        RowPanel(R.drawable.ic_car, "Your car", car?.name?.ifBlank { null } ?: carLine(car), { go(Screen.CAR) })
        RowPanel(R.drawable.ic_check, "What your car reports", "Filled in after the first connection", { go(Screen.SUPPORTED) })
        Section("Units on this phone")
        Choice(listOf(false to "km/h", true to "mph"), miles, s::setMiles)
        Choice(listOf(false to "°C", true to "°F"), f, s::setFahrenheit)
        Body("The glasses have their own unit settings in OBD HUD.")
        Section("Troubleshooting")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Keep adapter logs", fontSize = 17.sp)
                    Text("Saves the messages between this phone and the adapter. Applies from the next Start.", fontSize = 14.sp, lineHeight = 20.sp, color = Ink.dim)
                }
                Switch(logging, s::setLogging)
            }
        }
        QuietButton("Share the latest log", onClick = actions.shareLog)
        if (mode == BridgeService.Mode.STOPPED) QuietButton("Start a demo drive") { actions.start(true); onBack() }
        Section("Updates")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Check for updates automatically", fontSize = 17.sp)
                    Text(
                        "Once a day at most, and never while OBD Bridge is reading your car. It asks GitHub for the latest version number and sends nothing about you or your car.",
                        fontSize = 14.sp, lineHeight = 20.sp, color = Ink.dim,
                    )
                }
                Switch(autoUpdate, s::setAutoUpdate)
            }
        }
        newer?.let { RowPanel(R.drawable.ic_bell, "Version ${it.version} is out", "See what's new", { go(Screen.UPDATE) }) }
        QuietButton(if (updateState == Updates.State.Checking) "Checking…" else "Check for updates", enabled = updateState != Updates.State.Checking) {
            Updates.checkNow(ctx)
        }
        when (updateState) {
            Updates.State.UpToDate -> Body("You have the latest version, ${BuildConfig.VERSION_NAME}.")
            Updates.State.Failed -> Body("Couldn't reach GitHub. Check your internet connection and try again.")
            else -> Unit
        }
        Section("About")
        RowPanel(R.drawable.ic_help, "Help", "Connection problems and common questions", { go(Screen.HELP) })
        RowPanel(R.drawable.ic_lock, "Privacy policy", "Your car data stays on your phone", { go(Screen.PRIVACY) })
        RowPanel(R.drawable.ic_check, "Open source licence", "Apache License 2.0", { go(Screen.LICENCE) })
        RowPanel(R.drawable.ic_web, "More from ${BuildConfig.DEVELOPER}", "Opens the website in your browser", actions.openWebsite)
        RowPanel(R.drawable.ic_heart, "Support a cause", "If this usucapio saved you some trouble (and some money) consider supporting a cause", { askCause = true })
        Body(
            "OBD Bridge ${BuildConfig.VERSION_NAME}, by ${BuildConfig.DEVELOPER}. Not made or endorsed by RayNeo, Elm Electronics or any car maker.",
        )
    }
}

@Composable
fun Supported(onBack: () -> Unit) {
    val pids by BridgeSettings.get(LocalContext.current).supported.collectAsStateWithLifecycle()
    Page("What your car reports", onBack) {
        if (pids.isEmpty()) Body("Nothing read yet. Connect to your car once and the list appears here.")
        else {
            LISTED.forEach { (pid, label) ->
                val yes = pid in pids
                Row(Modifier.fillMaxWidth()) {
                    Text(label, Modifier.weight(1f), fontSize = 16.sp)
                    Text(if (yes) "Yes" else "No", fontSize = 16.sp, color = if (yes) Ink.green else Ink.dim)
                }
            }
            Section("Average consumption")
            Body("Worked out from fuel use if your car reports it, otherwise from air flow or intake pressure on petrol cars. Without any of these, the typical figure is used.")
            Section("All codes")
            Body(pids.sorted().joinToString(" ") { "%02X".format(it) })
        }
    }
}

private val LISTED = listOf(
    0x0D to "Speed", 0x0C to "Engine revs", 0x2F to "Fuel level", 0x5E to "Fuel use", 0x10 to "Air flow", 0x0B to "Intake pressure",
    0x05 to "Coolant temperature", 0x5C to "Oil temperature", 0x46 to "Outside temperature", 0x0F to "Intake air temperature",
    0x04 to "Engine load", 0x11 to "Throttle",
)

private val FAQ = listOf(
    "No adapter in the list" to "Check that its light is on. Cheap adapters only talk to one device at a time, so close other OBD apps and disconnect other phones. If it still doesn't show up, unplug it for ten seconds.",
    "Pairing fails" to "Try 1234, then 0000. If you paired it before, remove it in Android's Bluetooth settings and pair it again here.",
    "The car isn't answering" to "Turn the ignition on, not only the radio. Some cars only answer with the engine running, and older cars may not support OBD-II at all.",
    "The glasses don't connect" to "OBD HUD has to run on this same phone, inside the RayNeo AI App. Tap Start here first, then choose OBD as the speed source on OBD HUD's phone page.",
    "It stops when the screen is off" to "Some phones close background apps to save battery. In Android's settings, open Apps, OBD Bridge, Battery, and allow background use.",
    "A value is missing" to "OBD Bridge only shows what your car reports. Many cars leave out fuel level or oil temperature.",
    "Range looks wrong" to "It's an estimate from your fuel level, tank size and recent consumption. Check the car details, then give it a few drives. Don't rely on it to reach the next fuel station.",
    "After the drive" to "Tap Stop. If the car stays parked for days, unplug the adapter, because it draws a little power from the battery.",
)

@Composable
fun Help(actions: Actions, onBack: () -> Unit) = Page("Help", onBack) {
    FAQ.forEach { (q, a) -> Section(q); Body(a) }
    Spacer(Modifier.height(8.dp))
    QuietButton("Email ${BuildConfig.SUPPORT_EMAIL}", onClick = actions.email)
}

@Composable
fun Privacy(actions: Actions, onBack: () -> Unit) = Page("Privacy policy", onBack) {
    val res = LocalContext.current.resources
    val text = remember { res.openRawResource(R.raw.privacy).bufferedReader().use { it.readText() } }
    text.trim().split(Regex("\\r?\\n\\r?\\n")).forEach { p -> if (p.startsWith("# ")) Section(p.drop(2)) else Body(p) }
    if (BuildConfig.PRIVACY_URL.isNotEmpty()) QuietButton("Open on the web", onClick = actions.openPrivacyPage)
}

@Composable
fun Update(actions: Actions, onBack: () -> Unit) {
    val release by Updates.available.collectAsStateWithLifecycle()
    val r = release
    Page(
        "Update",
        onBack,
        bottom = r?.let { { BigButton("Open the release page") { actions.openUrl(it.url) } } },
    ) {
        if (r == null) {
            Body("You have the latest version, ${BuildConfig.VERSION_NAME}.")
            return@Page
        }
        Headline("Version ${r.version} is out")
        Body("You have ${BuildConfig.VERSION_NAME}.")
        if (r.notes.isNotBlank()) {
            Section("What's new")
            Body(r.notes)
        }
        Section("How to update")
        Body(
            "The button opens the release page on GitHub in your browser. Download the APK from there and open it to install it over this " +
                "version. Your settings stay. OBD Bridge never downloads or installs anything by itself.",
        )
        Body("The page also has the APK's SHA-256 in a .sha256 file, so you can check that nobody changed the download on the way.")
    }
}

@Composable
fun Licence(actions: Actions, onBack: () -> Unit) = Page("Open source licence", onBack) {
    Body("OBD Bridge is open source. Copyright 2026 ${BuildConfig.DEVELOPER}.")
    Body(
        "Licensed under the Apache License, Version 2.0. You may use, copy, change and share it under that licence. It comes " +
            "without warranties or conditions of any kind.",
    )
    Section("Built with")
    Body("AndroidX, Jetpack Compose, Kotlin and kotlinx.coroutines, all under the Apache License 2.0.")
    QuietButton("Read the licence") { actions.openUrl("https://www.apache.org/licenses/LICENSE-2.0") }
}
