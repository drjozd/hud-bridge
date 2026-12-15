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

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import app.obdhud.obd.AdapterConfig
import app.obdhud.obd.BleTransport
import app.obdhud.obd.TransportMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

data class FoundDevice(val address: String, val name: String, val paired: Boolean, val likely: Boolean)

/**
 * Finds and pairs an adapter without leaving the app: devices already paired, plus a 12-second scan for classic
 * Bluetooth (most cheap ELM327s) and Bluetooth LE. Scan results are only used to fill this list.
 */
@SuppressLint("MissingPermission") // The screen only creates this once the permission is granted.
class AdapterFinder(private val context: Context, private val onChosen: () -> Unit) {
    private val bt: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private val seen = HashMap<String, BluetoothDevice>()
    private val le = HashSet<String>()
    private var registered = false

    val devices = MutableStateFlow<List<FoundDevice>>(emptyList())
    val scanning = MutableStateFlow(false)
    val bluetoothOn = MutableStateFlow(bt?.isEnabled == true)
    /** Address being paired now. */
    val pairing = MutableStateFlow<String?>(null)
    val problem = MutableStateFlow<String?>(null)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            when (i.action) {
                BluetoothDevice.ACTION_FOUND, BluetoothDevice.ACTION_NAME_CHANGED ->
                    if (d != null) add(d, i.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: d.name)
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val on = bt?.isEnabled == true
                    if (on != bluetoothOn.value) { bluetoothOn.value = on; if (on) scan() else stopScan() }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> if (d != null && d.address == pairing.value) {
                    when (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                        BluetoothDevice.BOND_BONDED -> { pairing.value = null; choose(d) }
                        BluetoothDevice.BOND_NONE -> { pairing.value = null; problem.value = PAIRING_FAILED }
                    }
                }
            }
        }
    }

    private val leCallback = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            val known = r.scanRecord?.serviceUuids.orEmpty().any { it in LE_SERVICES }
            main.post { le += r.device.address; add(r.device, r.scanRecord?.deviceName ?: r.device.name, known) }
        }
    }

    fun start() {
        if (registered) return
        registered = true
        // Bluetooth broadcasts don't come from the system's own user id, so the receiver has to be exported.
        // All of these actions are protected: only Android itself can send them.
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }, ContextCompat.RECEIVER_EXPORTED)
        bluetoothOn.value = bt?.isEnabled == true
        if (bluetoothOn.value) scan()
    }

    fun scan() {
        val bt = bt ?: return
        runCatching {
            bt.bondedDevices.forEach { add(it, it.name) }
            scanning.value = true
            bt.startDiscovery()
            bt.bluetoothLeScanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), leCallback)
        }
        main.removeCallbacks(stopper)
        main.postDelayed(stopper, SCAN_MS)
    }

    private val stopper = Runnable { stopScan() }

    private fun stopScan() {
        main.removeCallbacks(stopper)
        runCatching { bt?.cancelDiscovery() }
        runCatching { bt?.bluetoothLeScanner?.stopScan(leCallback) }
        scanning.value = false
    }

    fun stop() {
        stopScan()
        if (registered) { registered = false; runCatching { context.unregisterReceiver(receiver) } }
    }

    private fun add(d: BluetoothDevice, name: String?, known: Boolean = false) {
        seen[d.address] = d
        if (name.isNullOrBlank() && !known) return // nothing the user could recognise
        val item = FoundDevice(
            d.address, name?.takeIf { it.isNotBlank() } ?: "OBD adapter", d.bondState == BluetoothDevice.BOND_BONDED,
            known || AdapterConfig.NAME_PATTERN.containsMatchIn(name.orEmpty()),
        )
        devices.update { old -> (old.filterNot { it.address == item.address } + item).sortedWith(compareBy({ !it.likely }, { !it.paired }, { it.name.lowercase() })) }
    }

    /** Tapped in the list. Classic adapters get paired first; Android shows its own PIN dialog for that. */
    fun pick(f: FoundDevice) {
        val d = seen[f.address] ?: return
        problem.value = null
        stopScan() // scanning slows pairing and connecting down a lot
        if (d.bondState == BluetoothDevice.BOND_BONDED || isLeOnly(d)) return choose(d)
        pairing.value = d.address
        if (!d.createBond()) { pairing.value = null; problem.value = PAIRING_FAILED }
    }

    private fun isLeOnly(d: BluetoothDevice) = d.type == BluetoothDevice.DEVICE_TYPE_LE ||
        (d.type == BluetoothDevice.DEVICE_TYPE_UNKNOWN && d.address in le)

    private fun choose(d: BluetoothDevice) {
        AdapterConfig(context).apply {
            if (mac != d.address) { lastGood = null; classicWorked = false }
            mac = d.address
            transport = if (isLeOnly(d)) TransportMode.BLE else TransportMode.AUTO
        }
        BridgeSettings.get(context).setAdapterName(devices.value.firstOrNull { it.address == d.address }?.name ?: d.name ?: "OBD adapter")
        onChosen()
    }

    companion object {
        private const val SCAN_MS = 12_000L
        private val LE_SERVICES = BleTransport.KNOWN_SERVICES.map { ParcelUuid(it) }
        const val PAIRING_FAILED = "Pairing didn't work. Try again and enter 1234 or 0000 as the PIN. If that fails, unplug the adapter for ten seconds."

        /** The adapter the bridge will use: the chosen one, else a paired device that looks like one. */
        fun currentName(context: Context): String? {
            BridgeSettings.get(context).adapterName.value?.let { return it }
            if (!BridgeService.hasPermission(context)) return null
            val bt = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
            return runCatching {
                AdapterConfig(context).mac?.let { bt.getRemoteDevice(it).name ?: it }
                    ?: bt.bondedDevices.firstOrNull { AdapterConfig.NAME_PATTERN.containsMatchIn(it.name.orEmpty()) }?.name
            }.getOrNull()
        }
    }
}
