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
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Version numbers as GitHub tags and versionName write them: "v1.2.3", "1.2.3", "1.2". */
object Versions {
    /** The numbers of [s], or null if it isn't a plain version. A pre-release such as "1.2.0-beta" is not one. */
    fun parse(s: String): List<Int>? {
        val core = s.trim().removePrefix("v").removePrefix("V")
        if (core.isEmpty()) return null
        val parts = core.split('.')
        if (parts.size > 4) return null
        return parts.map { p -> p.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull() ?: return null }
    }

    /** Negative, zero or positive, like compareTo. Missing parts count as 0, so 1.2 equals 1.2.0. */
    fun compare(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    /** True only when [tag] is a plain version above [current]. Anything it can't read counts as not newer. */
    fun isNewer(tag: String, current: String): Boolean {
        val t = parse(tag) ?: return false
        val c = parse(current) ?: return false
        return compare(t, c) > 0
    }
}

/** One GitHub release, as much of it as the app shows. */
data class Release(val tag: String, val notes: String, val url: String) {
    val version: String get() = tag.removePrefix("v").removePrefix("V")

    fun toJson(): String = JSONObject().put("tag", tag).put("notes", notes).put("url", url).toString()

    companion object {
        private const val MAX_NOTES = 4000

        /** Reads GitHub's "latest release" answer. The page link must lead to [repo]'s releases on github.com. */
        fun fromGitHub(json: String, repo: String): Release? {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
            val tag = o.optString("tag_name").trim().takeIf { it.isNotEmpty() } ?: return null
            val pages = "https://github.com/$repo/releases/"
            val url = o.optString("html_url").takeIf { it.startsWith(pages) } ?: "${pages}latest"
            return Release(tag, plainText(if (o.isNull("body")) "" else o.optString("body")), url)
        }

        fun fromJson(json: String?): Release? = json?.let {
            runCatching { JSONObject(it).let { o -> Release(o.getString("tag"), o.optString("notes"), o.getString("url")) } }.getOrNull()
        }

        /** Release notes are Markdown. The app shows them as plain text: no hashes, stars or backticks. */
        fun plainText(md: String): String = md.replace("\r\n", "\n").lines().joinToString("\n") { line ->
            val t = line.trimEnd()
            when {
                t.trimStart().startsWith("#") -> t.trimStart().trimStart('#').trim()
                t.trimStart().startsWith("- ") || t.trimStart().startsWith("* ") -> "• " + t.trimStart().drop(2)
                else -> t
            }.replace("**", "").replace("`", "")
        }.replace(Regex("\n{3,}"), "\n\n").trim().let { if (it.length > MAX_NOTES) it.take(MAX_NOTES).trimEnd() + " …" else it }
    }
}

/**
 * Asks GitHub whether a newer HUD Bridge is out. That is the app's only use of the internet.
 *
 * The request carries the app's version in the User-Agent and nothing else: no car data, no identifiers. It never
 * downloads or installs anything; a newer version shows its notes and a button to open its page in the browser.
 * The automatic check runs at most once a day, only while the app isn't reading the car, and can be switched off.
 */
object Updates {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data object Failed : State
    }

    /** Result of the last check the user asked for. Automatic checks only ever change [available]. */
    val state = MutableStateFlow<State>(State.Idle)
    /** A newer version found by any check. Kept until this version or a later one is installed. */
    val available = MutableStateFlow<Release?>(null)

    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val TIMEOUT_MS = 10_000
    private const val MAX_ANSWER = 1 shl 20
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var loaded = false
    @Volatile private var busy = false

    /** The release saved by an earlier check, unless it is no longer newer than this app. */
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val s = BridgeSettings.get(ctx)
        val saved = Release.fromJson(s.savedRelease)
        if (saved != null && Versions.isNewer(saved.tag, BuildConfig.VERSION_NAME)) available.value = saved
        else if (saved != null) s.setSavedRelease(null)
    }

    /** The automatic check: set up, switched on, the car isn't being read, and a day has passed since the last one. */
    fun checkIfDue(ctx: Context) {
        val s = BridgeSettings.get(ctx)
        if (!s.onboarded.value || !s.autoUpdate.value || BridgeService.mode.value != BridgeService.Mode.STOPPED) return
        val now = System.currentTimeMillis()
        val last = s.lastUpdateCheck
        if (now >= last && now - last < DAY_MS) return
        check(ctx, manual = false)
    }

    /** The Check for updates button. Works with the automatic check switched off. */
    fun checkNow(ctx: Context) = check(ctx, manual = true)

    private fun check(ctx: Context, manual: Boolean) {
        if (busy) return
        busy = true
        val s = BridgeSettings.get(ctx.applicationContext)
        s.setLastUpdateCheck(System.currentTimeMillis())
        if (manual) state.value = State.Checking
        scope.launch {
            val result = runCatching { latest() }
            val release = result.getOrNull()
            if (result.isSuccess) {
                if (release != null && Versions.isNewer(release.tag, BuildConfig.VERSION_NAME)) {
                    available.value = release
                    s.setSavedRelease(release.toJson())
                } else {
                    available.value = null
                    s.setSavedRelease(null)
                }
            }
            // An automatic check that fails says nothing: no network is normal in a car park.
            if (manual) state.value = when {
                result.isFailure -> State.Failed
                available.value != null -> State.Idle
                else -> State.UpToDate
            }
            busy = false
        }
    }

    /** GitHub's latest release, which leaves out drafts and pre-releases. Null while there is none. */
    private fun latest(): Release? {
        val c = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest").openConnection() as HttpsURLConnection
        try {
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.useCaches = false
            c.setRequestProperty("User-Agent", "HUD-Bridge/${BuildConfig.VERSION_NAME}")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            return when (c.responseCode) {
                200 -> {
                    val body = c.inputStream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > MAX_ANSWER) throw IOException("answer too long")
                        }
                        out.toString(Charsets.UTF_8.name())
                    }
                    Release.fromGitHub(body, BuildConfig.UPDATE_REPO) ?: throw IOException("unexpected answer")
                }
                404 -> null
                else -> throw IOException("HTTP ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
    }
}
