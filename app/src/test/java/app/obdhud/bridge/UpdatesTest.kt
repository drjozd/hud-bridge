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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    @Test fun readsTagsWithAndWithoutV() {
        assertEquals(listOf(1, 2, 3), Versions.parse("v1.2.3"))
        assertEquals(listOf(1, 2, 3), Versions.parse("1.2.3"))
        assertEquals(listOf(1, 10), Versions.parse("V1.10"))
    }

    @Test fun refusesWhatIsNotAPlainVersion() {
        assertNull(Versions.parse(""))
        assertNull(Versions.parse("v"))
        assertNull(Versions.parse("latest"))
        assertNull(Versions.parse("1.2.0-beta"))
        assertNull(Versions.parse("1..2"))
        assertNull(Versions.parse("1.2.3.4.5"))
        assertNull(Versions.parse("-1.2"))
    }

    @Test fun newerOnlyWhenHigher() {
        assertTrue(Versions.isNewer("v1.1.1", "1.1.0"))
        assertTrue(Versions.isNewer("v1.2.0", "1.1.9"))
        assertTrue(Versions.isNewer("v2.0.0", "1.99.99"))
        assertFalse(Versions.isNewer("v1.1.0", "1.1.0"))
        assertFalse(Versions.isNewer("v1.0.5", "1.1.0"))
    }

    @Test fun comparesNumbersNotText() {
        assertTrue(Versions.isNewer("v1.10.0", "1.9.0"))
        assertFalse(Versions.isNewer("v1.9.0", "1.10.0"))
    }

    @Test fun missingPartsCountAsZero() {
        assertFalse(Versions.isNewer("v1.1", "1.1.0"))
        assertFalse(Versions.isNewer("v1.1.0", "1.1"))
        assertTrue(Versions.isNewer("v1.2", "1.1.5"))
    }

    @Test fun unreadableTagsNeverCountAsNewer() {
        assertFalse(Versions.isNewer("v9.0.0-rc1", "1.1.0"))
        assertFalse(Versions.isNewer("nightly", "1.1.0"))
        assertFalse(Versions.isNewer("v2.0.0", "1.1.0-debug"))
    }

    @Test fun readsGitHubsAnswer() {
        val json = """{"tag_name":"v1.2.0","name":"HUD Bridge 1.2.0",
            "html_url":"https://github.com/drjozd/hud-bridge/releases/tag/v1.2.0",
            "body":"## Fixes\r\n- **Faster** start\r\n* Uses `ATSP6`"}"""
        val r = Release.fromGitHub(json, "drjozd/hud-bridge")!!
        assertEquals("v1.2.0", r.tag)
        assertEquals("1.2.0", r.version)
        assertEquals("https://github.com/drjozd/hud-bridge/releases/tag/v1.2.0", r.url)
        assertEquals("Fixes\n• Faster start\n• Uses ATSP6", r.notes)
    }

    @Test fun pageLinkMustBeThisRepository() {
        val json = """{"tag_name":"v1.2.0","html_url":"https://example.com/evil.apk","body":null}"""
        val r = Release.fromGitHub(json, "drjozd/hud-bridge")!!
        assertEquals("https://github.com/drjozd/hud-bridge/releases/latest", r.url)
        assertEquals("", r.notes)
    }

    @Test fun answerWithoutTagIsIgnored() {
        assertNull(Release.fromGitHub("""{"message":"Not Found"}""", "drjozd/hud-bridge"))
        assertNull(Release.fromGitHub("not json", "drjozd/hud-bridge"))
    }

    @Test fun savedReleaseRoundTrips() {
        val r = Release("v1.2.0", "• One\n• Two", "https://github.com/drjozd/hud-bridge/releases/tag/v1.2.0")
        assertEquals(r, Release.fromJson(r.toJson()))
        assertNull(Release.fromJson("{}"))
        assertNull(Release.fromJson(null))
    }

    @Test fun longNotesAreCut() {
        val notes = Release.plainText("x".repeat(10_000))
        assertTrue(notes.length < 4100)
        assertTrue(notes.endsWith("…"))
    }
}
