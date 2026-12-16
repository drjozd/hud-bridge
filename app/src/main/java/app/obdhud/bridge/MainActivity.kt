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

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import app.obdhud.bridge.ui.*
import java.io.File

class MainActivity : ComponentActivity() {
    private val granted = mutableStateOf(false)
    /** Refused, and Android won't show the question again. */
    private val blocked = mutableStateOf(false)
    /** Set while Start waits for the permission: whether to start the demo. */
    private var startAfterGrant: Boolean? = null

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPermission()
        blocked.value = !granted.value && !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)
        startAfterGrant?.let { if (granted.value) BridgeService.start(this, it) }
        startAfterGrant = null
    }
    private val askBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        refreshPermission()
        val settings = BridgeSettings.get(this)
        if (savedInstanceState == null) debugStart(intent)
        val actions = Actions(
            start = ::start,
            askPermissions = { askPerms.launch(PERMS) },
            openAppSettings = ::openAppSettings,
            turnOnBluetooth = ::turnOnBluetooth,
            shareLog = ::shareLog,
            email = {
                val subject = Uri.encode("HUD Bridge ${BuildConfig.VERSION_NAME}")
                open(Intent(Intent.ACTION_SENDTO, "mailto:${BuildConfig.SUPPORT_EMAIL}?subject=$subject".toUri()))
            },
            openPrivacyPage = { open(Intent(Intent.ACTION_VIEW, BuildConfig.PRIVACY_URL.toUri())) },
            openWebsite = { open(Intent(Intent.ACTION_VIEW, BuildConfig.WEBSITE.toUri())) },
            openCauses = { open(Intent(Intent.ACTION_VIEW, "${BuildConfig.WEBSITE}/give/obd".toUri())) },
            openUrl = { open(Intent(Intent.ACTION_VIEW, it.toUri())) },
        )
        Updates.load(this)
        setContent { BridgeTheme { App(settings, actions) } }
    }

    @Composable
    private fun App(settings: BridgeSettings, actions: Actions) {
        val stack = rememberSaveable(saver = STACK) {
            mutableStateListOf(if (settings.onboarded.value) Screen.HOME else Screen.WELCOME)
        }
        fun go(s: Screen) { if (stack.last() != s) stack += s }
        fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
        fun finishSetup() { settings.setOnboarded(true); stack[0] = Screen.HOME; while (stack.size > 1) stack.removeAt(stack.lastIndex) }
        BackHandler(stack.size > 1) { back() }

        val screen = stack.last()
        // Anything that touches Bluetooth goes through the explanation first.
        if (!granted.value && (screen == Screen.ADAPTER || screen == Screen.SETUP_ADAPTER)) {
            return Permissions(blocked.value, actions, ::back)
        }
        when (screen) {
            Screen.WELCOME -> Welcome({ go(Screen.SETUP_ADAPTER) }, { go(Screen.PRIVACY) })
            Screen.SETUP_ADAPTER -> ChooseAdapter(actions, ::back, { go(Screen.SETUP_CAR) }) { go(Screen.SETUP_CAR) }
            Screen.SETUP_CAR -> CarDetails(true, ::back) { go(Screen.ALL_SET) }
            Screen.ALL_SET -> AllSet(actions, remember { AdapterFinder.currentName(this) != null }, ::finishSetup)
            Screen.HOME -> Home(actions, ::go)
            Screen.ADAPTER -> ChooseAdapter(actions, ::back, null) {
                // A running bridge still holds the old adapter: switch over to the new one.
                if (BridgeService.mode.value == BridgeService.Mode.CAR) { BridgeService.stop(this); BridgeService.start(this, false) }
                back()
            }
            Screen.CAR -> CarDetails(false, ::back, ::back)
            Screen.SETTINGS -> Settings(actions, ::back, ::go)
            Screen.SUPPORTED -> Supported(::back)
            Screen.HELP -> Help(actions, ::back)
            Screen.PRIVACY -> Privacy(actions, ::back)
            Screen.UPDATE -> Update(actions, ::back)
            Screen.LICENCE -> Licence(actions, ::back)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermission()
        // Only while the car isn't being read, at most once a day, and only if switched on.
        Updates.checkIfDue(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        debugStart(intent)
    }

    private fun refreshPermission() {
        granted.value = BridgeService.hasPermission(this)
        if (granted.value) blocked.value = false
    }

    private fun start(demo: Boolean) {
        // Android only lets a connected-device service run with the Bluetooth permission, demo included.
        when {
            BridgeService.hasPermission(this) -> BridgeService.start(this, demo)
            blocked.value -> openAppSettings()
            else -> { startAfterGrant = demo; askPerms.launch(PERMS) }
        }
    }

    private fun openAppSettings() = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))

    private fun turnOnBluetooth() {
        try {
            askBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (e: RuntimeException) { // no such screen, or permission missing
            open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
    }

    private fun shareLog() {
        val file = File(getExternalFilesDir(null), "elm-logs").listFiles()?.maxByOrNull { it.name }
        if (file == null) return toast("No log yet. Turn on Keep adapter logs, then connect to your car.")
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        open(Intent.createChooser(send, "Share adapter log"))
    }

    private fun open(i: Intent) {
        try { startActivity(i) } catch (e: ActivityNotFoundException) { toast("No app on this phone can open that.") }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    /** Debug builds only: adb shell am start -n app.obdhud.bridge/.MainActivity --es start sim|elm */
    private fun debugStart(intent: Intent?) {
        if (!BuildConfig.DEBUG) return
        when (intent?.getStringExtra("start")) { "sim" -> start(true); "elm" -> start(false) }
    }

    companion object {
        private val PERMS = arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.POST_NOTIFICATIONS,
        )
        private val STACK = listSaver<SnapshotStateList<Screen>, String>(
            save = { list -> list.map { it.name } },
            restore = { names -> names.map(Screen::valueOf).toMutableStateList() },
        )
    }
}
