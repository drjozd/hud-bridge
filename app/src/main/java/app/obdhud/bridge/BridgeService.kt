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
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import app.obdhud.obd.AdapterConfig
import app.obdhud.obd.ConnState
import app.obdhud.obd.Elm327Source
import app.obdhud.obd.ElmLog
import app.obdhud.obd.ElmProtocol
import app.obdhud.obd.ObdData
import app.obdhud.obd.ObdSnapshot
import app.obdhud.obd.SimulatedObdSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Foreground service: reads the ELM327 (or the demo drive) and streams JSON lines to any client on
 * 127.0.0.1:35100. The RayNeo iO app "OBD HUD" runs inside the RayNeo AI App on this same phone
 * and connects there, since iO apps have no Bluetooth API of their own.
 *
 * Runs only between the user's Start and Stop, with a notification that has its own Stop button.
 */
class BridgeService : Service() {

    /** One connected HUD. It has its own writer, so a client that stops reading can't hold up the car data. */
    private class Client(val socket: Socket) {
        val outbox = Channel<String>(1, BufferOverflow.DROP_OLDEST)
        fun close() { outbox.close(); runCatching { socket.close() } }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clients = CopyOnWriteArrayList<Client>()
    private lateinit var settings: BridgeSettings
    private var server: ServerSocket? = null
    @Volatile private var elm: Elm327Source? = null
    private var started = false
    private var demo = false
    /** The car details the range estimate is using now. Guarded by [est]. */
    private var applied: CarProfile? = null

    private lateinit var est: RangeEstimator
    @Volatile private var snapshotAt = 0L
    @Volatile private var sentAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (started) return if (demo) START_NOT_STICKY else START_STICKY
        demo = intent?.getBooleanExtra(EXTRA_DEMO, false) ?: false
        try {
            startForeground(NOTE_ID, notification(getString(R.string.note_starting)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: RuntimeException) {
            // Permission taken away, or Android restarted us at a moment it doesn't allow this.
            Log.w(TAG, "can't run in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        started = true
        settings = BridgeSettings.get(this)
        mode.value = if (demo) Mode.DEMO else Mode.CAR
        // The demo drive must not touch the average measured on real drives.
        est = if (demo) RangeEstimator(40.0, 6.5)
        else RangeEstimator(40.0, 6.5, km = settings.avgKm, litres = settings.avgLitres)
        applied = settings.car.value?.also { est.use(it) }
        ElmLog.init(if (settings.logging.value) getExternalFilesDir(null) else null)
        snapshotAt = SystemClock.elapsedRealtime()
        startServer()
        readCar()
        heartbeat()
        scope.launch { settings.car.collect { if (it != null) apply(it) } }
        // After an app crash or a memory squeeze Android starts us again: with the car, not the demo.
        return if (demo) START_NOT_STICKY else START_STICKY
    }

    private fun readCar() = scope.launch {
        val source = if (demo) SimulatedObdSource()
        else Elm327Source(this@BridgeService, AdapterConfig(this@BridgeService), ElmProtocol.BRIDGE_SLOW).also { elm = it }
        var lastNote = ""
        var savedAt = SystemClock.elapsedRealtime()
        source.readings().collect { snap ->
            val now = SystemClock.elapsedRealtime()
            synchronized(est) {
                if (snap.state is ConnState.Connected || snap.state is ConnState.Simulated) est.update(snap.data, now)
                publishRange()
            }
            if (now - savedAt > 60_000) { savedAt = now; saveAverage() }
            snap.link?.supported?.takeIf { it.isNotEmpty() && it != settings.supported.value }?.let { settings.setSupported(it) }
            latest.value = snap
            snapshotAt = now
            broadcast(snap, at = snap.data.answeredAt)
            val note = Words.notification(this@BridgeService, snap)
            if (note != lastNote) {
                lastNote = note
                getSystemService(NotificationManager::class.java).notify(NOTE_ID, notification(note))
            }
        }
    }

    /** At least one line a second, so the HUD can tell a quiet adapter from a stopped bridge. */
    private fun heartbeat() = scope.launch {
        while (isActive) {
            delay(250)
            val now = SystemClock.elapsedRealtime()
            if (now - sentAt >= 1_000) broadcast(latest.value, silent = now - snapshotAt > SILENT_MS)
        }
    }

    private fun publishRange() {
        val has = applied?.hasRange == true
        range.value = if (has) RangeInfo(est.rangeKm(), est.lPer100, est.measured) else RangeInfo()
    }

    private fun saveAverage() {
        if (!demo) synchronized(est) { settings.saveAverage(est.km, est.litres) }
    }

    // ---- the HUD's side ----------------------------------------------------------------------

    private fun startServer() = scope.launch {
        try {
            val ss = ServerSocket()
            server = ss
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), BridgeProtocol.PORT), 4)
            while (isActive) {
                val socket = ss.accept()
                if (clients.size >= MAX_CLIENTS) { runCatching { socket.close() }; continue }
                serve(socket)
            }
        } catch (e: IOException) {
            if (isActive) {
                Log.w(TAG, "server stopped", e)
                portBusy.value = true
            }
        }
    }

    private fun serve(socket: Socket) {
        runCatching { socket.tcpNoDelay = true }
        val c = Client(socket)
        clients += c
        clientCount.value = clients.size
        c.outbox.trySend(line(latest.value, silent = false))
        val writer = scope.launch {
            try {
                val out = socket.getOutputStream()
                for (l in c.outbox) { out.write(l.toByteArray(Charsets.UTF_8)); out.flush() }
            } catch (_: IOException) {
            }
            drop(c)
        }
        scope.launch {
            try {
                readLines(socket.getInputStream()) { l -> CarProfile.fromHud(l)?.let(::useCar) }
            } catch (_: IOException) {
            }
            drop(c)
            writer.cancel()
        }
    }

    private fun drop(c: Client) {
        c.close()
        if (clients.remove(c)) clientCount.value = clients.size
    }

    /** The HUD sends its car on every connect; usually it's the one we have. */
    private fun useCar(car: CarProfile) {
        if (car != settings.car.value) settings.setCar(car)
        apply(car)
    }

    /** Use new car details, whether they came from the HUD or were typed in on this phone. */
    private fun apply(car: CarProfile) {
        synchronized(est) {
            val old = applied
            if (car == old) return
            if (demo || car.keepsAverageOf(old)) est.use(car) else est.restart(car)
            applied = car
            publishRange()
        }
        broadcast(latest.value)
    }

    private fun line(s: ObdSnapshot, silent: Boolean, at: Long? = null): String {
        val r = range.value
        return BridgeProtocol.encode(s, r.km, r.lPer100, applied?.rev, silent = silent, at = at)
    }

    private fun broadcast(s: ObdSnapshot, silent: Boolean = false, at: Long? = null) {
        sentAt = SystemClock.elapsedRealtime()
        if (clients.isEmpty()) return
        val l = line(s, silent, at)
        for (c in clients) c.outbox.trySend(l)
    }

    // ---- notification ------------------------------------------------------------------------

    private fun notification(text: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.channel_description)
                setShowBadge(false)
            },
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, BridgeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.brand))
            .setContentTitle(getString(if (demo) R.string.note_title_demo else R.string.note_title))
            .setContentText(text)
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notification), getString(R.string.stop), stop).build())
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        elm?.abort()
        runCatching { server?.close() }
        clients.forEach { it.close() }
        clients.clear()
        if (::est.isInitialized) {
            saveAverage()
            ElmLog.close()
        }
        clientCount.value = 0
        mode.value = Mode.STOPPED
        portBusy.value = false
        latest.value = IDLE
        range.value = RangeInfo()
        super.onDestroy()
    }

    enum class Mode { STOPPED, CAR, DEMO }

    companion object {
        private const val TAG = "ObdBridge"
        private const val CHANNEL = "bridge"
        private const val NOTE_ID = 1
        private const val MAX_CLIENTS = 8
        /** No reading for this long: stop passing on the last speed as if it were current. */
        private const val SILENT_MS = 2_500L
        const val ACTION_STOP = "app.obdhud.bridge.STOP"
        const val EXTRA_DEMO = "demo"
        private val IDLE = ObdSnapshot(ConnState.Searching("starting"), ObdData())

        val mode = MutableStateFlow(Mode.STOPPED)
        val latest = MutableStateFlow(IDLE)
        val clientCount = MutableStateFlow(0)
        val range = MutableStateFlow(RangeInfo())
        /** Something else on the phone holds our port, so the HUD can't connect. */
        val portBusy = MutableStateFlow(false)

        fun hasPermission(ctx: Context) = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            .all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        fun start(ctx: Context, demo: Boolean) {
            ctx.startForegroundService(Intent(ctx, BridgeService::class.java).putExtra(EXTRA_DEMO, demo))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, BridgeService::class.java))
        }

        /** Calls [onLine] for each line. A longer line than the protocol allows ends the connection. */
        fun readLines(input: InputStream, onLine: (String) -> Unit) {
            val buf = ByteArray(BridgeProtocol.MAX_LINE)
            var n = 0
            val src = input.buffered()
            while (true) {
                val b = src.read()
                if (b < 0) return
                if (b == '\n'.code) {
                    onLine(String(buf, 0, n, Charsets.UTF_8)); n = 0
                } else {
                    if (n == buf.size) throw IOException("line too long")
                    buf[n++] = b.toByte()
                }
            }
        }
    }
}
