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

import kotlinx.coroutines.flow.Flow

/** Latest known values. Null means "not received yet / not supported by this car". Metric units. */
data class ObdData(
    val speedKmh: Int? = null,
    val rpm: Int? = null,
    val coolantC: Int? = null,
    val intakeC: Int? = null,
    val throttlePct: Int? = null,
    val loadPct: Int? = null,
    val fuelPct: Int? = null,
    val mafGs: Double? = null,
    val mapKpa: Int? = null,
    val voltage: Double? = null,
    /** Engine fuel rate in L/h, from the car itself (PID 5E). */
    val fuelRateLh: Double? = null,
    val ambientC: Int? = null,
    val oilC: Int? = null,
    /** When the adapter gave this speed/RPM (wall clock, ms). Null if this reading brought no new one. */
    val answeredAt: Long? = null,
)

/** Why a connection attempt failed, so a screen can say what to do about it. */
enum class ErrorKind { BLUETOOTH_OFF, NO_ADAPTER, ADAPTER_UNREACHABLE, CAR_SILENT, OTHER }

/** An [java.io.IOException] with a reason. */
class ObdException(val kind: ErrorKind, message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

/** Connection state shown in the HUD corner. */
sealed class ConnState {
    data object Simulated : ConnState()
    data class Searching(val detail: String) : ConnState()
    data class Connecting(val device: String) : ConnState()
    data class Initializing(val device: String) : ConnState()
    data class Connected(val device: String) : ConnState()
    data class Error(val message: String, val retryInSec: Int, val kind: ErrorKind = ErrorKind.OTHER) : ConnState()
    data object NeedsPermission : ConnState()
}

/** How fast data is really arriving. [perPidHz] keys are short names (SPD, RPM, ...). */
data class LinkStats(
    val totalHz: Double,
    val perPidHz: Map<String, Double>,
    val mode: String,
    val latencyMs: Long,
    /** Mode 01 PIDs the car says it supports; empty if it could not be read. */
    val supported: Set<Int> = emptySet(),
)

data class ObdSnapshot(val state: ConnState, val data: ObdData, val link: LinkStats? = null)

/** A source of live readings. Collecting the flow starts the source; cancelling it stops it. */
interface ObdSource {
    fun readings(): Flow<ObdSnapshot>
}
