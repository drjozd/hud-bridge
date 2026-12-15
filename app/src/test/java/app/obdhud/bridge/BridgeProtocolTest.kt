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
import app.obdhud.obd.LinkStats
import app.obdhud.obd.ObdData
import app.obdhud.obd.ObdSnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class BridgeProtocolTest {
    private fun enc(s: ObdSnapshot, rng: Int? = null, rev: String? = null, silent: Boolean = false) =
        BridgeProtocol.encode(s, rng, if (rng != null) 6.3 else null, rev, "1.0.0", silent)

    private val car = """{"v":2,"type":"car","rev":"vw|petrol|1.0|40|5.8","name":"Volkswagen T-Cross 85TSI","fuelType":"petrol","engineL":1.0,"tankL":40,"typL100":5.8}"""

    @Test
    fun connectedLineMatchesTheContract() {
        val s = ObdSnapshot(
            ConnState.Connected("OBDII"), ObdData(speedKmh = 87, rpm = 2450, fuelPct = 54, coolantC = 91, voltage = 14.07),
            LinkStats(7.94, mapOf("SPD" to 4.0, "RPM" to 4.0), "multi", 120),
        )
        assertEquals(
            """{"v":2,"app":"1.0.0","state":"connected","spd":87,"rpm":2450,"hz":7.9,"st":"OBD: OBDII · multi","carRev":"a|b","fuel":54,"rng":380,"avg":6.3,"clt":91,"volt":14.1}""" + "\n",
            enc(s, 380, "a|b"),
        )
    }

    @Test
    fun staleSpeedIsNeverSentAsCurrent() {
        val d = ObdData(speedKmh = 100, rpm = 2000)
        val silent = JSONObject(enc(ObdSnapshot(ConnState.Connected("X"), d), silent = true))
        assertTrue(silent.isNull("spd")); assertTrue(silent.isNull("rpm")); assertEquals("connected", silent.getString("state"))
        // Queries still going out, but no speed answer for 3 s.
        val o = JSONObject(enc(ObdSnapshot(ConnState.Connected("X"), d, LinkStats(1.0, mapOf("SPD" to 0.0, "RPM" to 2.0), "m", 1))))
        assertTrue(o.isNull("spd")); assertEquals(2000, o.getInt("rpm"))
    }

    @Test
    fun answerTimeOnlyGoesWithACurrentValue() {
        val s = ObdSnapshot(ConnState.Connected("X"), ObdData(speedKmh = 50, rpm = 2000))
        assertEquals(1796995370592L, JSONObject(BridgeProtocol.encode(s, app = "x", at = 1796995370592L)).getLong("at"))
        assertFalse(JSONObject(BridgeProtocol.encode(s, app = "x")).has("at"))
        assertFalse(JSONObject(BridgeProtocol.encode(s, app = "x", silent = true, at = 1L)).has("at"))
    }

    @Test
    fun statesFollowTheTable() {
        fun state(s: ConnState) = JSONObject(enc(ObdSnapshot(s, ObdData(speedKmh = 5)))).also {
            if (s !is ConnState.Connected && s !is ConnState.Simulated) assertTrue(it.isNull("spd"))
        }.getString("state")
        assertEquals("sim", state(ConnState.Simulated))
        assertEquals("searching", state(ConnState.Searching("BLE scan")))
        assertEquals("searching", state(ConnState.Error("No OBD adapter found", 1, ErrorKind.NO_ADAPTER)))
        assertEquals("searching", state(ConnState.Error("x", 1, ErrorKind.ADAPTER_UNREACHABLE)))
        assertEquals("connecting", state(ConnState.Initializing("x")))
        assertEquals("nocar", state(ConnState.Error("x", 1, ErrorKind.CAR_SILENT)))
        assertEquals("error", state(ConnState.Error("Bluetooth is off", 1, ErrorKind.BLUETOOTH_OFF)))
        assertEquals("permission", state(ConnState.NeedsPermission))
    }

    @Test
    fun textIsEscaped() {
        val o = JSONObject(enc(ObdSnapshot(ConnState.Connected("My \"car\"\\x\n"), ObdData()), rev = "a\"b"))
        assertEquals("OBD: My \"car\"\\x ", o.getString("st")); assertEquals("a\"b", o.getString("carRev"))
    }

    @Test
    fun carLineIsRead() {
        val c = CarProfile.fromHud(car)!!
        assertEquals(CarProfile(FuelType.PETROL, 1.0, 40.0, 5.8, "Volkswagen T-Cross 85TSI", "vw|petrol|1.0|40|5.8"), c)
        assertEquals(c, CarProfile.parse(c.toJson()))
        assertFalse(CarProfile.fromHud("""{"type":"car","rev":"e","fuelType":"electric"}""")!!.hasRange)
    }

    @Test
    fun badCarLinesAreDroppedWhole() {
        for (bad in listOf(
            "", "nonsense", "[]", "{}", car.replace("\"car\"", "\"cat\""), car.replace(":40,", ":4000,"), car.replace(":40,", ":\"40\","),
            car.replace("\"engineL\":1.0", "\"engineL\":0"), car.replace("\"fuelType\":\"petrol\"", "\"fuelType\":\"steam\""),
            car.replace(",\"typL100\":5.8", ""), car.replace("vw|", "x".repeat(120)),
            car.replace("\"rev\":\"vw|petrol|1.0|40|5.8\",", ""), car.replace("Volkswagen", "V".repeat(80)),
        )) assertNull(bad, CarProfile.fromHud(bad))
    }

    @Test
    fun linesAreSplitAndLimited() {
        val got = ArrayList<String>()
        BridgeService.readLines("a\nbé\n\nrest".byteInputStream()) { got += it }
        assertEquals(listOf("a", "bé", ""), got)
        try {
            BridgeService.readLines("x".repeat(5000).byteInputStream()) { }
            fail("expected IOException")
        } catch (_: IOException) {
        }
    }
}
