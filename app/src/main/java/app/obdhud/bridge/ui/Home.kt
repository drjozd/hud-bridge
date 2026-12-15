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

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.obdhud.bridge.*
import app.obdhud.bridge.R
import app.obdhud.obd.ConnState
import app.obdhud.obd.ObdSnapshot
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun Home(actions: Actions, go: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val settings = remember { BridgeSettings.get(ctx) }
    val mode by BridgeService.mode.collectAsStateWithLifecycle()
    val snap by BridgeService.latest.collectAsStateWithLifecycle()
    val clients by BridgeService.clientCount.collectAsStateWithLifecycle()
    val range by BridgeService.range.collectAsStateWithLifecycle()
    val portBusy by BridgeService.portBusy.collectAsStateWithLifecycle()
    val car by settings.car.collectAsStateWithLifecycle()
    val chosen by settings.adapterName.collectAsStateWithLifecycle()
    val miles by settings.miles.collectAsStateWithLifecycle()
    val fahrenheit by settings.fahrenheit.collectAsStateWithLifecycle()
    val newer by Updates.available.collectAsStateWithLifecycle()
    val demo = mode == BridgeService.Mode.DEMO
    val running = mode != BridgeService.Mode.STOPPED
    val adapter = remember(chosen, mode) { chosen ?: AdapterFinder.currentName(ctx) }
    val live = running && (snap.state is ConnState.Connected || snap.state is ConnState.Simulated)
    val status = when {
        !running && adapter == null -> Status("Choose your adapter first", "Plug it in, turn the ignition on and pair it here.", Tone.IDLE)
        !running -> Status("Ready when you are", "Plug in the adapter, turn the ignition on and tap Start.", Tone.IDLE)
        portBusy -> Status("The glasses can't connect", "Another app is using the connection OBD HUD needs. Restart your phone, then try again.", Tone.PROBLEM)
        else -> Words.status(snap)
    }

    Page(
        "OBD Bridge",
        action = { IconButton({ go(Screen.SETTINGS) }) { Icon(painterResource(R.drawable.ic_settings), "Settings", tint = Ink.dim) } },
        bottom = {
            when {
                running -> QuietButton(if (demo) "Stop demo" else "Stop") { BridgeService.stop(ctx) }
                adapter == null -> BigButton("Choose your adapter") { go(Screen.ADAPTER) }
                else -> BigButton("Start") { actions.start(false) }
            }
        },
    ) {
        if (live) Gauge(snap, miles)
        Panel {
            Chain(car = live, carBusy = running && !live, hud = running && clients > 0, demo = demo)
            Spacer(Modifier.height(18.dp))
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text(
                    status.title, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold,
                    color = if (status.tone == Tone.PROBLEM) Ink.amber else Ink.text,
                )
                Text(status.advice, Modifier.padding(top = 4.dp), fontSize = 15.sp, lineHeight = 21.sp, color = Ink.dim)
            }
            when (status.fix) {
                Fix.TURN_ON_BLUETOOTH -> Fixer("Turn on Bluetooth", actions.turnOnBluetooth)
                Fix.CHOOSE_ADAPTER -> Fixer("Choose adapter") { go(Screen.ADAPTER) }
                Fix.GRANT_PERMISSION -> Fixer("Allow Bluetooth", actions.openAppSettings)
                Fix.NONE -> Unit
            }
        }
        if (live) Readings(snap, range, miles, fahrenheit)
        // Not while driving: the notice waits until the bridge is stopped.
        if (!running) newer?.let { RowPanel(R.drawable.ic_bell, "Version ${it.version} is out", "See what's new", { go(Screen.UPDATE) }) }
        if (running && clients == 0) RowPanel(
            R.drawable.ic_glasses, "Glasses not connected yet",
            "Open OBD HUD from your glasses or the RayNeo AI App, and choose OBD as the speed source.", tint = Ink.dim,
        )
        RowPanel(
            R.drawable.ic_bluetooth, adapter ?: "No adapter chosen",
            if (adapter == null) "Tap to find and pair yours" else "OBD adapter", { go(Screen.ADAPTER) },
        )
        RowPanel(R.drawable.ic_car, car?.name?.ifBlank { null } ?: "Your car", carLine(car), { go(Screen.CAR) })
        if (!running) Box(Modifier.fillMaxWidth(), Alignment.Center) {
            LinkButton("No car nearby? Try a demo drive") { actions.start(true) }
        }
    }
}

fun carLine(car: CarProfile?): String = when {
    car == null -> "Add it to see your range"
    car.fuelType == FuelType.ELECTRIC -> "Electric"
    else -> "${car.fuelType.label} · ${number(car.engineL)} L engine · ${number(car.tankL)} L tank"
}

/** 1.0 and 6.5 keep their decimal, 40.0 becomes 40. */
fun number(v: Double?): String = when {
    v == null -> ""
    v >= 10 -> String.format(Locale.US, "%.1f", v).removeSuffix(".0")
    else -> String.format(Locale.US, "%.1f", v)
}

@Composable
private fun Fixer(text: String, onClick: () -> Unit) {
    Spacer(Modifier.height(14.dp))
    QuietButton(text, onClick = onClick)
}

/** Car, phone, glasses, and which of the two links is up. */
@Composable
private fun Chain(car: Boolean, carBusy: Boolean, hud: Boolean, demo: Boolean) {
    val carState = when { car && demo -> "simulated"; car -> "connected"; carBusy -> "connecting"; else -> "not connected" }
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = "Car $carState, glasses ${if (hud) "connected" else "not connected"}"
        },
        verticalAlignment = Alignment.Top,
    ) {
        Node(R.drawable.ic_car, if (demo) "Demo car" else "Car", car)
        Link(car, Modifier.weight(1f))
        Node(R.drawable.ic_phone, "Phone", car || hud)
        Link(hud, Modifier.weight(1f))
        Node(R.drawable.ic_glasses, "Glasses", hud)
    }
}

@Composable
fun Node(@DrawableRes icon: Int, label: String, on: Boolean) =
    Column(Modifier.widthIn(min = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(if (on) Ink.green.copy(alpha = .16f) else Ink.raised)
                .border(1.5.dp, if (on) Ink.green else Color.Transparent, CircleShape),
            Alignment.Center,
        ) { Icon(painterResource(icon), null, Modifier.size(26.dp), tint = if (on) Ink.green else Ink.dim) }
        Text(label, Modifier.padding(top = 6.dp), fontSize = 13.sp, color = if (on) Ink.text else Ink.dim)
    }

@Composable
fun Link(on: Boolean, modifier: Modifier) = Canvas(modifier.height(52.dp)) {
    val y = size.height / 2
    drawLine(
        if (on) Ink.green else Ink.line, Offset(0f, y), Offset(size.width, y), 3.dp.toPx(), StrokeCap.Round,
        pathEffect = if (on) null else PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 8.dp.toPx())),
    )
}

/** Speed inside an arch of rev marks, the shape of the app's icon. */
@Composable
private fun Gauge(s: ObdSnapshot, miles: Boolean) {
    val speed = s.data.speedKmh?.let { Words.speed(it, miles) }
    val rpm by animateFloatAsState((s.data.rpm ?: 0).toFloat(), tween(180), label = "rpm")
    Box(
        Modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = "${speed ?: "No"} ${if (miles) "miles" else "kilometres"} per hour, ${s.data.rpm ?: "no"} revs per minute"
        },
        Alignment.Center,
    ) {
        Canvas(Modifier.widthIn(max = 320.dp).fillMaxWidth().aspectRatio(1.75f)) {
            val centre = Offset(size.width / 2, size.height * .94f)
            val outer = size.height * .88f
            val n = 28 // 250 rpm each, up to 7000
            for (i in 0..n) {
                val a = Math.PI * (1 - i / n.toDouble())
                val lit = rpm > 0 && rpm >= i * 250f
                val inner = outer - (if (i % 4 == 0) 20.dp else 13.dp).toPx()
                val dir = Offset(cos(a).toFloat(), -sin(a).toFloat())
                drawLine(
                    if (!lit) Ink.line else if (i >= 22) Ink.amber else Ink.green,
                    centre + dir * inner, centre + dir * outer, 4.5.dp.toPx(), StrokeCap.Round,
                )
            }
        }
        Column(Modifier.padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(speed?.toString() ?: "–", fontSize = 76.sp, lineHeight = 78.sp, fontWeight = FontWeight.Bold)
            Text("${if (miles) "mph" else "km/h"}  ·  ${s.data.rpm ?: "–"} rpm", fontSize = 15.sp, color = Ink.dim)
        }
    }
}

@Composable
private fun Readings(s: ObdSnapshot, r: RangeInfo, miles: Boolean, f: Boolean) {
    val d = s.data
    val items = listOfNotNull(
        d.fuelPct?.let { "Fuel" to "$it %" },
        r.km?.let { "Range, estimated" to Words.distance(it, miles) },
        r.lPer100?.takeIf { r.km != null }?.let {
            (if (r.measured) "Average, estimated" else "Average, typical") to String.format(Locale.US, "%.1f L/100 km", it)
        },
        d.coolantC?.let { "Coolant" to Words.temperature(it, f) },
        d.oilC?.let { "Oil" to Words.temperature(it, f) },
        d.ambientC?.let { "Outside" to Words.temperature(it, f) },
        d.intakeC?.let { "Intake air" to Words.temperature(it, f) },
        d.voltage?.let { "Battery" to String.format(Locale.US, "%.1f V", it) },
        d.loadPct?.let { "Engine load" to "$it %" },
        d.throttlePct?.let { "Throttle" to "$it %" },
    )
    if (items.isEmpty()) return
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items.chunked(2).forEach { pair ->
                Row {
                    pair.forEach { (label, value) ->
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                            Text(label, fontSize = 13.sp, color = Ink.dim)
                            Text(value, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
