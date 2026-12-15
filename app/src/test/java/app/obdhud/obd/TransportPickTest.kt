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

import app.obdhud.obd.TransportMode.BLE
import app.obdhud.obd.TransportMode.SPP
import org.junit.Assert.assertEquals
import org.junit.Test

class TransportPickTest {
    private fun tries(classicWorked: Boolean, lastGood: TransportMode?, justWorked: Boolean = false) =
        (0..7).map { AdapterConfig.pick(classicWorked, lastGood, it, justWorked) }

    /** 13 Dec 2026: one BLE connection made BLE the first choice for this adapter, which has classic too. */
    @Test fun classicStaysOnceItHasWorked() {
        for (good in listOf(null, SPP, BLE)) for (just in listOf(false, true)) assertEquals(List(8) { SPP }, tries(true, good, just))
    }
    /** An installed 1.0.3 that had settled on BLE starts with classic after the update. */
    @Test fun oldChoiceOfBleIsTriedAsClassicFirst() = assertEquals(SPP, AdapterConfig.pick(false, BLE, 0, false))
    @Test fun unknownAdapterGetsBothInTurn() = assertEquals(listOf(SPP, BLE, SPP, BLE, SPP, BLE, SPP, BLE), tries(false, null))
    @Test fun bleOnlyAdapterStaysOnBleWhileItWorks() {
        assertEquals(List(8) { BLE }, tries(false, BLE, justWorked = true))
        assertEquals(listOf(SPP, BLE, BLE, BLE, SPP, BLE, BLE, BLE), tries(false, BLE))
    }
}
