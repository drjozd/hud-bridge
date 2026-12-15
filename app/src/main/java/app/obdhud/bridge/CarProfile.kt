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

import org.json.JSONException
import org.json.JSONObject

enum class FuelType(val wire: String, val label: String) {
    PETROL("petrol", "Petrol"), DIESEL("diesel", "Diesel"), HYBRID("hybrid", "Hybrid"), ELECTRIC("electric", "Electric");

    companion object { fun of(wire: String?) = entries.firstOrNull { it.wire == wire } }
}

/**
 * What the range estimate needs to know about the car. Comes from the OBD HUD mini app (then [rev] is set) or
 * is typed in here. The three numbers are always present, except for electric cars, which have none of them.
 */
data class CarProfile(
    val fuelType: FuelType,
    val engineL: Double?,
    val tankL: Double?,
    val typL100: Double?,
    val name: String = "",
    val rev: String? = null,
) {
    val hasRange: Boolean get() = fuelType != FuelType.ELECTRIC && tankL != null && typL100 != null

    /** True if going from [old] to this changes no figures, e.g. the HUD sends what was typed in here before. */
    fun keepsAverageOf(old: CarProfile?): Boolean =
        old != null && (old.rev == null || old.rev == rev) && copy(rev = null, name = "") == old.copy(rev = null, name = "")

    fun toJson(): String = JSONObject().apply {
        put("type", "car"); put("fuelType", fuelType.wire); put("name", name)
        engineL?.let { put("engineL", it) }; tankL?.let { put("tankL", it) }; typL100?.let { put("typL100", it) }
        rev?.let { put("rev", it) }
    }.toString()

    companion object {
        val ENGINE = 0.6..8.0
        val TANK = 10.0..150.0
        val TYPICAL = 3.0..25.0

        /** A car line from the HUD (protocol version 2), or null if anything about it is wrong. */
        fun fromHud(line: String): CarProfile? = parse(line)?.takeIf { it.rev != null }

        /** Any app on the phone can send this, so nothing is trusted: one bad value drops the whole line. */
        fun parse(line: String): CarProfile? {
            val o = try { JSONObject(line) } catch (e: JSONException) { return null }
            if (o.opt("type") != "car") return null
            val fuel = FuelType.of(o.opt("fuelType") as? String) ?: return null
            val rev = o.opt("rev")
            if (rev != null && (rev !is String || rev.length !in 1..120)) return null
            val name = o.opt("name") ?: ""
            if (name !is String || name.length > 80) return null
            fun num(key: String, range: ClosedFloatingPointRange<Double>) =
                (o.opt(key) as? Number)?.toDouble()?.takeIf { it in range }
            val engine = num("engineL", ENGINE)
            val tank = num("tankL", TANK)
            val typical = num("typL100", TYPICAL)
            if (fuel == FuelType.ELECTRIC) return CarProfile(fuel, null, null, null, name, rev as String?)
            if (engine == null || tank == null || typical == null) return null
            return CarProfile(fuel, engine, tank, typical, name, rev as String?)
        }
    }
}
