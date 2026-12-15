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
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

class ElmTimeoutException(cmd: String) : IOException("Timeout waiting for '$cmd'")

/** A byte pipe to an ELM327. Responses end with the '>' prompt. */
abstract class ElmTransport : Closeable {
    abstract val label: String
    abstract suspend fun open()
    protected abstract suspend fun write(bytes: ByteArray)

    protected val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val pending = StringBuilder()

    /** Send a command (CR appended) and return everything up to and including the next '>'. */
    suspend fun command(cmd: String, timeoutMs: Long = 2_000): String {
        drain()
        lastCommand = cmd
        ElmLog.tx(cmd)
        val t0 = System.nanoTime()
        write("$cmd\r".toByteArray(Charsets.US_ASCII))
        // The adapter is looking for the car's bus: anything sent now would break that off, so let it finish.
        val r = readUntilPrompt(timeoutMs) ?: if (isSearching()) readUntilPrompt(SEARCH_MS) else null
        val ms = (System.nanoTime() - t0) / 1_000_000
        if (r == null) {
            lastReply = "(none after ${ms}ms) $pending"
            ElmLog.note("TIMEOUT after ${ms}ms, partial='${ElmLog.escape(pending.toString())}'")
            resync()
            throw ElmTimeoutException(cmd)
        }
        ElmLog.rx(r, ms)
        lastReply = r
        lastLatencyMs = ms
        if (ElmParser.hasGarbage(r)) {
            ElmLog.note("garbage in reply, resyncing")
            resync()
        }
        return r
    }

    /** Latency of the last successful command, for adaptive timeouts. */
    var lastLatencyMs: Long = 0
        private set

    /** The last exchange, to explain a lost connection in the log. */
    var lastCommand = ""; private set
    var lastReply = ""; private set

    private fun isSearching() = pending.contains("SEARCHING") || pending.contains("BUS INIT")

    /** Get back to a clean prompt after a timeout or line noise: send a bare CR, wait for '>'. */
    suspend fun resync() {
        runCatching {
            drain()
            write("\r".toByteArray(Charsets.US_ASCII))
            readUntilPrompt(1_000)
            delay(60) // a bare CR repeats the last command on an ELM327: let that answer pass too
            drain()
        }
    }

    private suspend fun readUntilPrompt(timeoutMs: Long): String? = withTimeoutOrNull(timeoutMs) {
        var i = pending.indexOf(">")
        while (i < 0) {
            // receive() throws if the link dropped, which ends this connection attempt.
            pending.append(String(incoming.receive(), Charsets.US_ASCII))
            i = pending.indexOf(">")
        }
        val out = pending.substring(0, i + 1)
        pending.delete(0, i + 1)
        out
    }

    private companion object { const val SEARCH_MS = 10_000L }

    /** Discard stale bytes (late answers, the ATZ banner) before a new command. */
    fun drain() {
        pending.setLength(0)
        while (incoming.tryReceive().isSuccess) Unit
    }
}

/** Classic Bluetooth serial port profile (most ELM327 "Bluetooth" dongles). */
@SuppressLint("MissingPermission")
class SppTransport(private val device: BluetoothDevice) : ElmTransport() {
    override val label: String = device.name ?: "OBD adapter"
    @Volatile private var socket: BluetoothSocket? = null

    override suspend fun open() {
        // Kept in [socket] before connecting, so close() can interrupt a connect that hangs.
        val s = try {
            device.createRfcommSocketToServiceRecord(SPP_UUID).also { socket = it; it.connect() }
        } catch (e: IOException) {
            if (socket == null) throw e // closed on purpose
            runCatching { socket?.close() }
            Log.w(TAG, "SPP UUID connect failed, trying channel 1", e)
            // Some clones only answer on RFCOMM channel 1 without SDP.
            @Suppress("UNCHECKED_CAST")
            (device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                .invoke(device, 1) as BluetoothSocket).also { socket = it; it.connect() }
        }
        val input = s.inputStream
        thread(name = "elm-spp-reader", isDaemon = true) {
            val buf = ByteArray(512)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) incoming.trySend(buf.copyOf(n))
                }
                incoming.close(IOException("Adapter closed the connection"))
            } catch (e: IOException) {
                incoming.close(e)
            }
        }
    }

    override suspend fun write(bytes: ByteArray) {
        val out = socket?.outputStream ?: throw IOException("Not connected")
        out.write(bytes)
        out.flush()
    }

    override fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val TAG = "ObdHud"
    }
}

/** Bluetooth LE ELM327 clones (Vgate iCar Pro BLE, Vlinker, Veepeak BLE, …). */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION") // targetSdk 31: the pre-API-33 GATT calls are the ones that exist on the glasses.
class BleTransport(private val context: Context, private val device: BluetoothDevice) : ElmTransport() {
    override val label: String = device.name ?: "OBD adapter"

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val servicesReady = CompletableDeferred<Unit>()
    private var opDone: CompletableDeferred<Int>? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val e = IOException("BLE disconnected (status $status)")
                servicesReady.completeExceptionally(e)
                opDone?.completeExceptionally(e)
                incoming.close(e)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) servicesReady.complete(Unit)
            else servicesReady.completeExceptionally(IOException("Service discovery failed ($status)"))
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            c.value?.let { incoming.trySend(it.copyOf()) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            opDone?.complete(status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            opDone?.complete(status)
        }
    }

    override suspend fun open() {
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("connectGatt returned null")
        gatt = g
        withTimeoutOrNull(15_000) { servicesReady.await() } ?: throw IOException("BLE connect timeout")

        val (notify, write) = pickCharacteristics(g.services)
            ?: throw IOException("No ELM327 serial service on ${label}")
        writeChar = write
        g.setCharacteristicNotification(notify, true)
        notify.getDescriptor(CCCD)?.let { d ->
            d.value = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            awaitOp { g.writeDescriptor(d) }
        }
    }

    override suspend fun write(bytes: ByteArray) {
        val g = gatt ?: throw IOException("Not connected")
        val c = writeChar ?: throw IOException("No write characteristic")
        c.writeType = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        // Default ATT MTU leaves 20 bytes of payload; ELM commands are shorter, but be safe.
        bytes.toList().chunked(20).forEach { chunk ->
            c.value = chunk.toByteArray()
            awaitOp { g.writeCharacteristic(c) }
        }
    }

    private suspend fun awaitOp(start: () -> Boolean) {
        val d = CompletableDeferred<Int>()
        opDone = d
        if (!start()) throw IOException("GATT operation refused")
        val status = withTimeoutOrNull(3_000) { d.await() } ?: throw IOException("GATT operation timeout")
        if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("GATT operation failed ($status)")
    }

    override fun close() {
        runCatching { gatt?.disconnect(); gatt?.close() }
        gatt = null
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private fun uuid16(x: Int): UUID = UUID.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(x))

        /** Known ELM327 BLE serial services, most common first. */
        val KNOWN_SERVICES: List<UUID> = listOf(uuid16(0xFFF0), uuid16(0xFFE0), uuid16(0x18F0))
        private val STANDARD_SERVICES = setOf(uuid16(0x1800), uuid16(0x1801), uuid16(0x180A), uuid16(0x180F))

        private const val NOTIFY_MASK =
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE
        private const val WRITE_MASK =
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE

        /**
         * Find a (notify, write) pair: first in the known services, then generically in any
         * non-standard service that has both kinds of characteristic.
         */
        fun pickCharacteristics(services: List<BluetoothGattService>): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
            val ordered = services.sortedBy { s ->
                KNOWN_SERVICES.indexOf(s.uuid).let { if (it < 0) Int.MAX_VALUE else it }
            }.filterNot { it.uuid in STANDARD_SERVICES }
            for (s in ordered) {
                val n = s.characteristics.firstOrNull { it.properties and NOTIFY_MASK != 0 } ?: continue
                // Prefer a separate write characteristic (FFF2), else the same one (FFE1).
                val w = s.characteristics.firstOrNull { it !== n && it.properties and WRITE_MASK != 0 }
                    ?: n.takeIf { it.properties and WRITE_MASK != 0 } ?: continue
                return n to w
            }
            return null
        }
    }
}
