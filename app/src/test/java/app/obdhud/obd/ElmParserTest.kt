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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElmParserTest {

    private fun near(expected: Double, actual: Double?, eps: Double = 0.01) {
        requireNotNull(actual) { "expected $expected but was null" }
        assertEquals(expected, actual, eps)
    }

    @Test fun speedWithoutSpaces() = near(50.0, ElmParser.decode(Pid.SPEED, "410D32\r\r>"))

    @Test fun speedWithSpaces() = near(50.0, ElmParser.decode(Pid.SPEED, "41 0D 32 \r\r>"))

    @Test fun rpm() = near(1726.0, ElmParser.decode(Pid.RPM, "41 0C 1A F8\r>")) // (26*256+248)/4

    @Test fun coolantAndIntakeOffset() {
        near(90.0, ElmParser.decode(Pid.COOLANT, "410582>"))      // 130-40
        near(-40.0, ElmParser.decode(Pid.INTAKE_TEMP, "410F00>"))
    }

    @Test fun percentages() {
        near(100.0, ElmParser.decode(Pid.THROTTLE, "4111FF>"))
        near(50.2, ElmParser.decode(Pid.ENGINE_LOAD, "410480>"), 0.1)
        near(25.1, ElmParser.decode(Pid.FUEL_LEVEL, "412F40>"), 0.1)
    }

    @Test fun maf() = near(5.24, ElmParser.decode(Pid.MAF, "41 10 02 0C>")) // 524/100

    @Test fun searchingPrefixIsIgnored() =
        near(1000.0, ElmParser.decode(Pid.RPM, "SEARCHING...\r410C0FA0\r\r>"))

    @Test fun busInitIsIgnored() =
        near(30.0, ElmParser.decode(Pid.SPEED, "BUS INIT: ...OK\r410D1E\r>"))

    @Test fun echoedCommandIsIgnored() =
        near(30.0, ElmParser.decode(Pid.SPEED, "010D\r410D1E\r\r>"))

    @Test fun noDataIsNull() {
        assertNull(ElmParser.decode(Pid.SPEED, "NO DATA\r\r>"))
        assertTrue(ElmParser.isError("NO DATA\r\r>"))
        assertTrue(ElmParser.isError("SEARCHING...\rUNABLE TO CONNECT\r>"))
        assertTrue(ElmParser.isError("?\r>"))
        assertTrue(ElmParser.isError(">"))
        assertFalse(ElmParser.isError("4100BE3EB811\r>"))
        // echo stuck on: the echoed command must not count as a valid answer
        assertTrue(ElmParser.isError("ATAT2\r?\r\r>", "ATAT2"))
        assertTrue(ElmParser.isError("010D\rNO DATA\r\r>", "010D"))
        assertTrue(ElmParser.isError("STOPPED\r>"))
        assertTrue(ElmParser.isError("CAN ERROR\r>"))
        assertTrue(ElmParser.isError("BUS INIT: ...ERROR\r>"))
    }

    @Test fun wrongPidIsNull() = assertNull(ElmParser.decode(Pid.SPEED, "410C0FA0>"))

    @Test fun truncatedAnswerIsNull() = assertNull(ElmParser.decode(Pid.RPM, "410C0F>"))

    @Test fun multipleEcusFirstValidWins() =
        near(60.0, ElmParser.decode(Pid.SPEED, "410D3C\r410D00\r\r>"))

    @Test fun canHeadersStillParse() {
        // ATH1 left on by a clone: "7E8 03 41 0D 32"
        near(50.0, ElmParser.decode(Pid.SPEED, "7E8 03 41 0D 32 \r>"))
        near(1726.0, ElmParser.decode(Pid.RPM, "7E8 04 41 0C 1A F8\r>"))
        near(50.0, ElmParser.decode(Pid.SPEED, "7E803410D32\r>"))
    }

    @Test fun garbageBytesAreStripped() {
        assertTrue(ElmParser.hasGarbage("\u0000\u00ff410D32>"))
        near(50.0, ElmParser.decode(Pid.SPEED, "\u00ff\u0000410D32\r>"))
    }

    @Test fun extraSpacesAndCrs() = near(50.0, ElmParser.decode(Pid.SPEED, "\r\r  41  0D  32  \r\r\r>"))

    @Test fun multiPidSingleLine() {
        val m = ElmParser.decodeMulti(listOf(Pid.SPEED, Pid.RPM), "410D320C1AF8\r>")
        near(50.0, m[Pid.SPEED]); near(1726.0, m[Pid.RPM])
    }

    @Test fun multiPidWithSpacesAndHeaders() {
        val m = ElmParser.decodeMulti(listOf(Pid.SPEED, Pid.RPM), "7E8 06 41 0D 32 0C 1A F8 \r>")
        near(50.0, m[Pid.SPEED]); near(1726.0, m[Pid.RPM])
    }

    @Test fun multiPidIsoTpFrames() {
        val raw = "00A\r0: 41 0D 32 0C 1A F8\r1: 05 82 00 00 00 00\r>"
        val m = ElmParser.decodeMulti(listOf(Pid.SPEED, Pid.RPM, Pid.COOLANT), raw)
        near(50.0, m[Pid.SPEED]); near(1726.0, m[Pid.RPM]); near(90.0, m[Pid.COOLANT])
    }

    @Test fun multiPidPartialOrRejected() {
        assertTrue(ElmParser.decodeMulti(listOf(Pid.SPEED, Pid.RPM), "?\r>").isEmpty())
        // ECU only answered speed
        val m = ElmParser.decodeMulti(listOf(Pid.SPEED, Pid.RPM), "410D32\r>")
        near(50.0, m[Pid.SPEED]); assertNull(m[Pid.RPM])
    }

    @Test fun lowercaseHex() = near(50.0, ElmParser.decode(Pid.SPEED, "410d32>"))

    @Test fun mode01BytesExtractsPayload() =
        assertArrayEquals(intArrayOf(0x1A, 0xF8), ElmParser.mode01Bytes(Pid.RPM, "41 0C 1A F8>"))

    @Test fun supportedPidBitmap() {
        val s = ElmParser.supportedPids(0x00, "41 00 BE 3E B8 11 \r>")!!
        assertTrue(s.containsAll(listOf(0x01, 0x05, 0x0C, 0x0D, 0x0F, 0x11, 0x20)))
        assertFalse(0x10 in s) // no air flow sensor
        // two ECUs: union
        assertTrue(0x10 in ElmParser.supportedPids(0x00, "4100BE3EB811\r410000010000\r>")!!)
        assertEquals(setOf(0x2F, 0x40), ElmParser.supportedPids(0x20, "412000020001>"))
        assertNull(ElmParser.supportedPids(0x20, "NO DATA\r>"))
        assertNull(ElmParser.supportedPids(0x20, "4100BE3EB811>"))
    }

    @Test fun fuelRate() = near(5.5, ElmParser.decode(Pid.FUEL_RATE, "415E006E>")) // 110/20

    @Test fun voltage() {
        near(12.6, ElmParser.parseVoltage("12.6V\r\r>"))
        near(14.1, ElmParser.parseVoltage("ATRV\r14.1 V\r>"))
        assertNull(ElmParser.parseVoltage("?\r>"))
    }

    @Test fun pidCommandFormat() {
        assertEquals("010D", Pid.command(Pid.SPEED))
        assertEquals("012F", Pid.command(Pid.FUEL_LEVEL))
    }
}
