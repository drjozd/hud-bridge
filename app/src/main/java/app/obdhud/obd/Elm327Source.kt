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

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.math.min

/**
 * Live data from an ELM327 over classic Bluetooth (SPP) or BLE.
 * Finds the adapter, initialises it, polls PIDs, and reconnects with backoff forever.
 */
@SuppressLint("MissingPermission") // The activity only starts this source once permissions are granted.
class Elm327Source(
    private val context: Context,
    private val config: AdapterConfig,
    private val slowIntervals: Map<Int, Long>? = null,
) : ObdSource {

    private val adapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter
    private var attempt = 0
    @Volatile private var current: ElmTransport? = null
    private var memory = ElmMemory()
    private var lastAnswerMs: Long? = null

    private fun sinceAnswer(): Long? = lastAnswerMs?.let { SystemClock.elapsedRealtime() - it }
    /** It worked a moment ago, so it is the same adapter in the same car: skip what is already known. */
    private fun justWorked() = (sinceAnswer() ?: Long.MAX_VALUE) < 120_000

    /** Drop the link now. Connecting blocks its thread, so cancelling the flow alone can leave the adapter busy for seconds. */
    fun abort() { runCatching { current?.close() } }

    override fun readings(): Flow<ObdSnapshot> = flow {
        var backoffSec = 1
        while (true) {
            if (!justWorked()) memory = ElmMemory()
            var dropped = lastAnswerMs != null
            val openedMs = SystemClock.elapsedRealtime()
            val data = ObdData()
            try {
                val transport = findTransport()
                emit(ObdSnapshot(ConnState.Connecting(transport.label), data))
                transport.use { t ->
                    ElmLog.newSession("${t.label} ${t.javaClass.simpleName}")
                    current = t
                    try {
                        t.open()
                    } catch (e: IOException) {
                        throw ObdException(ErrorKind.ADAPTER_UNREACHABLE, "Adapter not answering", e)
                    }
                    emit(ObdSnapshot(ConnState.Initializing(t.label), data))
                    val proto = ElmProtocol(t, slowIntervals = slowIntervals, memory = memory)
                    if (!proto.resume()) proto.initialise()
                    attempt = 0
                    config.lastGood = if (t is BleTransport) TransportMode.BLE else TransportMode.SPP
                    backoffSec = 1
                    proto.poll { d, link ->
                        if (d.answeredAt != null) {
                            if (dropped) { dropped = false; ElmLog.note("RECOVERED ${sinceAnswer()} ms after the last answer") }
                            lastAnswerMs = SystemClock.elapsedRealtime()
                        }
                        emit(ObdSnapshot(ConnState.Connected(t.label), d, link))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                emit(ObdSnapshot(ConnState.NeedsPermission, ObdData()))
                delay(5_000)
            } catch (e: Exception) {
                Log.w(TAG, "ELM327 link failed", e)
                ElmLog.note("LOST link failed: $e" + (e.cause?.let { " ($it)" } ?: "") +
                    "; last answer ${sinceAnswer()?.let { "$it ms ago" } ?: "never"}, connection tried ${SystemClock.elapsedRealtime() - openedMs} ms ago" +
                    (current?.let { "; last exchange ${it.lastCommand} -> ${ElmLog.escape(it.lastReply).take(80)}" } ?: ""))
                current = null
                attempt++
                if (justWorked()) backoffSec = min(backoffSec, 2) // it was there a moment ago: don't wait long
                emit(ObdSnapshot(ConnState.Error(e.message ?: e.javaClass.simpleName, backoffSec, (e as? ObdException)?.kind ?: ErrorKind.OTHER), ObdData()))
                delay(if (attempt == 1 && justWorked()) 300L else backoffSec * 1000L)
                backoffSec = min(backoffSec * 2, 30)
            }
        }
    }.flowOn(Dispatchers.IO)

    // ---- discovery -------------------------------------------------------------------------

    private suspend fun FlowCollector<ObdSnapshot>.findTransport(): ElmTransport {
        val bt = adapter ?: throw ObdException(ErrorKind.NO_ADAPTER, "No Bluetooth on this device")
        if (!bt.isEnabled) throw ObdException(ErrorKind.BLUETOOTH_OFF, "Bluetooth is off")

        val device: BluetoothDevice = config.mac?.let { bt.getRemoteDevice(it) }
            ?: bt.bondedDevices.firstOrNull { AdapterConfig.NAME_PATTERN.containsMatchIn(it.name.orEmpty()) }
            ?: run {
                emit(ObdSnapshot(ConnState.Searching("BLE scan"), ObdData()))
                bleScan(bt) ?: throw ObdException(ErrorKind.NO_ADAPTER, "No OBD adapter found")
            }
        return when (pickTransport(device)) {
            TransportMode.BLE -> BleTransport(context, device)
            else -> SppTransport(device)
        }
    }

    private fun pickTransport(device: BluetoothDevice): TransportMode = when (config.transport) {
        TransportMode.SPP -> TransportMode.SPP
        TransportMode.BLE -> TransportMode.BLE
        TransportMode.AUTO -> when (device.type) {
            BluetoothDevice.DEVICE_TYPE_LE -> TransportMode.BLE
            BluetoothDevice.DEVICE_TYPE_DUAL, BluetoothDevice.DEVICE_TYPE_UNKNOWN ->
                AdapterConfig.pick(config.classicWorked, config.lastGood, attempt, justWorked())
            else -> TransportMode.SPP
        }
    }

    private suspend fun bleScan(bt: BluetoothAdapter): BluetoothDevice? {
        val scanner = bt.bluetoothLeScanner ?: return null
        val found = CompletableDeferred<BluetoothDevice>()
        val known = BleTransport.KNOWN_SERVICES.map { ParcelUuid(it) }
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name.orEmpty()
                val uuids = result.scanRecord?.serviceUuids.orEmpty()
                if (AdapterConfig.NAME_PATTERN.containsMatchIn(name) || uuids.any { it in known }) {
                    found.complete(result.device)
                }
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, cb)
        return try {
            withTimeoutOrNull(12_000) { found.await() }
        } finally {
            runCatching { scanner.stopScan(cb) }
        }
    }

    companion object {
        private const val TAG = "ObdHud"
    }
}
