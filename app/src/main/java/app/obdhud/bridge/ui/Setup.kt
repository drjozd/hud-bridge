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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.obdhud.bridge.*
import app.obdhud.bridge.R

@Composable
fun Welcome(onNext: () -> Unit, onPrivacy: () -> Unit) = Page(
    null,
    bottom = { BigButton("Set it up", onNext); LinkButton("Privacy policy", onPrivacy) },
) {
    Spacer(Modifier.height(28.dp))
    Row(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
        Node(R.drawable.ic_car, "Car", true); Link(true, Modifier.weight(1f))
        Node(R.drawable.ic_phone, "Phone", true); Link(true, Modifier.weight(1f))
        Node(R.drawable.ic_glasses, "Glasses", true)
    }
    Headline("Your car's data, on your glasses")
    Body("OBD Bridge reads speed, revs, fuel and more from a Bluetooth OBD adapter and passes them to OBD HUD on RayNeo iO glasses.")
    Section("You need")
    Body("An ELM327 Bluetooth adapter in your car's OBD port, usually under the dash on the driver's side.")
    Body("The OBD HUD mini app, which runs inside the RayNeo AI App on this phone.")
    Section("Before you drive")
    Body("Set everything up while parked. Your car's own speedometer is the one that counts, and some places restrict wearing display glasses while driving.")
}

@Composable
fun Permissions(blocked: Boolean, actions: Actions, onBack: () -> Unit) = Page(
    "", onBack,
    bottom = {
        if (blocked) BigButton("Open app settings", actions.openAppSettings) else BigButton("Continue", actions.askPermissions)
    },
) {
    Headline("Two permissions")
    Body("Android asks about each one next.")
    RowPanel(R.drawable.ic_bluetooth, "Nearby devices", "Needed to find your OBD adapter and talk to it over Bluetooth.")
    RowPanel(R.drawable.ic_bell, "Notifications", "Optional. Shows the connection, with a Stop button, while OBD Bridge runs in the background.")
    Body("OBD Bridge never asks for your location, and it sends nothing about you or your car over the internet. It only goes online to check, once a day, whether a newer version is out. You can switch that off in Settings.")
    if (blocked) Warn("Nearby devices is switched off. Open app settings, tap Permissions, then allow Nearby devices.")
}

@Composable
fun ChooseAdapter(actions: Actions, onBack: () -> Unit, onSkip: (() -> Unit)?, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val done by rememberUpdatedState(onDone)
    val finder = remember { AdapterFinder(ctx.applicationContext) { done() } }
    DisposableEffect(finder) { finder.start(); onDispose { finder.stop() } }
    val devices by finder.devices.collectAsStateWithLifecycle()
    val scanning by finder.scanning.collectAsStateWithLifecycle()
    val on by finder.bluetoothOn.collectAsStateWithLifecycle()
    val pairing by finder.pairing.collectAsStateWithLifecycle()
    val problem by finder.problem.collectAsStateWithLifecycle()
    var all by rememberSaveable { mutableStateOf(false) }
    val likely = devices.filter { it.likely }
    val others = devices.filterNot { it.likely }

    @Composable
    fun Item(d: FoundDevice) = RowPanel(
        R.drawable.ic_bluetooth, d.name,
        when {
            pairing == d.address -> "Pairing. Enter 1234 or 0000 if asked."
            d.paired -> "Paired with this phone"
            else -> "Tap to pair"
        },
        if (pairing == null) ({ finder.pick(d) }) else null,
        if (d.likely) Ink.green else Ink.dim,
    )

    Page(
        "", onBack,
        bottom = {
            if (!on) BigButton("Turn on Bluetooth", actions.turnOnBluetooth)
            else QuietButton(if (scanning) "Searching…" else "Search again", !scanning && pairing == null) { finder.scan() }
            if (onSkip != null) LinkButton("Skip for now", onSkip)
        },
    ) {
        Headline("Choose your adapter")
        Body("Plug it into the OBD port and turn the ignition on. If Android asks for a PIN, it's usually 1234 or 0000.")
        if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink.green, trackColor = Ink.card)
        problem?.let { Warn(it) }
        if (!on) Warn("Bluetooth is off.")
        likely.forEach { key(it.address) { Item(it) } }
        if (on && likely.isEmpty() && !scanning) Body("No adapter found. Check that its light is on and that no other phone or app is connected to it.")
        if (others.isNotEmpty()) {
            if (all) {
                Section("Other Bluetooth devices")
                others.forEach { key(it.address) { Item(it) } }
            } else LinkButton("Not listed? Show other Bluetooth devices (${others.size})") { all = true }
        }
    }
}

@Composable
fun CarDetails(onboarding: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    val settings = BridgeSettings.get(LocalContext.current)
    val car by settings.car.collectAsStateWithLifecycle()
    val hudCar = car?.takeIf { it.rev != null }
    if (hudCar != null) HudCar(hudCar, onboarding, onBack, onDone) else TypedCar(settings, car, onboarding, onBack, onDone)
}

@Composable
private fun HudCar(car: CarProfile, onboarding: Boolean, onBack: () -> Unit, onDone: () -> Unit) =
    Page("Your car", onBack, bottom = { if (onboarding) BigButton("Continue", onDone) }) {
        RowPanel(R.drawable.ic_car, car.name.ifBlank { "Your car" }, carLine(car))
        car.typL100?.let { Body("Typical consumption: ${number(it)} L/100 km. The range estimate starts from this and learns as you drive.") }
        Body("These details come from OBD HUD. To change them, open OBD HUD in the RayNeo AI App and tap Your car.")
    }

@Composable
private fun TypedCar(settings: BridgeSettings, car: CarProfile?, onboarding: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    var fuel by rememberSaveable { mutableStateOf(car?.fuelType ?: FuelType.PETROL) }
    var engine by rememberSaveable { mutableStateOf(number(car?.engineL)) }
    var tank by rememberSaveable { mutableStateOf(number(car?.tankL)) }
    var typical by rememberSaveable { mutableStateOf(number(car?.typL100)) }
    var tried by rememberSaveable { mutableStateOf(false) }
    val electric = fuel == FuelType.ELECTRIC
    fun num(s: String, r: ClosedFloatingPointRange<Double>) = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in r }
    val e = num(engine, CarProfile.ENGINE)
    val t = num(tank, CarProfile.TANK)
    val c = num(typical, CarProfile.TYPICAL)

    Page(
        if (onboarding) "" else "Your car", onBack,
        bottom = {
            BigButton("Save") {
                tried = true
                val new = when {
                    electric -> CarProfile(fuel, null, null, null)
                    e != null && t != null && c != null -> CarProfile(fuel, e, t, c)
                    else -> null
                }
                if (new != null) { settings.setCar(new); onDone() }
            }
            if (onboarding) LinkButton("Skip. OBD HUD can send this later", onDone)
        },
    ) {
        if (onboarding) Headline("Your car")
        Body("Used only to estimate your range. If you pick your car in OBD HUD, it fills this in for you.")
        Choice(FuelType.entries.map { it to it.label }, fuel) { fuel = it }
        if (electric) Body("Range isn't estimated for electric cars. Speed and the other readings work if your car reports them.")
        else {
            Field("Engine size, litres", engine, "0.6 to 8", tried && e == null) { engine = it }
            Field("Fuel tank, litres", tank, "10 to 150", tried && t == null) { tank = it }
            Field("Typical consumption, L/100 km", typical, "3 to 25", tried && c == null, last = true) { typical = it }
        }
    }
}

@Composable
private fun Field(label: String, value: String, hint: String, wrong: Boolean, last: Boolean = false, onChange: (String) -> Unit) = OutlinedTextField(
    value, { if (it.length <= 6) onChange(it) }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, isError = wrong,
    supportingText = { Text(if (wrong) "Enter a number from $hint" else "From $hint") },
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = if (last) ImeAction.Done else ImeAction.Next),
)

@Composable
fun AllSet(actions: Actions, adapter: Boolean, onDone: () -> Unit) = Page(
    null,
    bottom = {
        if (adapter) {
            BigButton("Start reading my car") { onDone(); actions.start(false) }
            LinkButton("Later", onDone)
        } else {
            BigButton("Go to the app", onDone)
            LinkButton("Try a demo drive") { onDone(); actions.start(true) }
        }
    },
) {
    Spacer(Modifier.height(28.dp))
    Headline(if (adapter) "All set" else "Almost there")
    if (!adapter) Body("You haven't chosen an adapter yet. You can do that any time from the main screen.")
    Section("Each time you drive")
    Body("1.  Ignition on, then tap Start here.")
    Body("2.  Open OBD HUD from your glasses. The first time, choose OBD as the speed source on its phone page.")
    Body("3.  Tap Stop when you arrive, here or in the notification.")
}
