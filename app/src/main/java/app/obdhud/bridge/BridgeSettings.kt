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
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow

/** Everything the app remembers. One instance per process, so the screens and the service see the same values. */
class BridgeSettings private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    val onboarded = MutableStateFlow(prefs.getBoolean("onboarded", false))
    fun setOnboarded(v: Boolean) { prefs.edit().putBoolean("onboarded", v).apply(); onboarded.value = v }

    /** Name of the chosen adapter, for display. Its address lives in AdapterConfig. */
    val adapterName = MutableStateFlow(prefs.getString("adapterName", null))
    fun setAdapterName(v: String?) { prefs.edit().putString("adapterName", v).apply(); adapterName.value = v }

    val miles = MutableStateFlow(prefs.getBoolean("miles", Locale.getDefault().country in setOf("US", "GB", "LR", "MM")))
    fun setMiles(v: Boolean) { prefs.edit().putBoolean("miles", v).apply(); miles.value = v }

    val fahrenheit = MutableStateFlow(prefs.getBoolean("fahrenheit", Locale.getDefault().country in setOf("US", "LR")))
    fun setFahrenheit(v: Boolean) { prefs.edit().putBoolean("fahrenheit", v).apply(); fahrenheit.value = v }

    val logging = MutableStateFlow(prefs.getBoolean("logging", BuildConfig.DEBUG))
    fun setLogging(v: Boolean) { prefs.edit().putBoolean("logging", v).apply(); logging.value = v }

    /** Ask GitHub once a day whether a newer version is out. The only use of the internet, so it can be switched off. */
    val autoUpdate = MutableStateFlow(prefs.getBoolean("autoUpdate", true))
    fun setAutoUpdate(v: Boolean) { prefs.edit().putBoolean("autoUpdate", v).apply(); autoUpdate.value = v }

    /** Wall-clock time of the last update check, in milliseconds. */
    val lastUpdateCheck: Long get() = prefs.getLong("lastUpdateCheck", 0L)
    fun setLastUpdateCheck(v: Long) = prefs.edit().putLong("lastUpdateCheck", v).apply()

    /** The newer release the last check found, as JSON, so it still shows after the app is closed. */
    val savedRelease: String? get() = prefs.getString("savedRelease", null)
    fun setSavedRelease(v: String?) = prefs.edit().putString("savedRelease", v).apply()

    /** Null until the HUD sends a car or one is typed in. No range is estimated before that. */
    val car = MutableStateFlow(loadCar())

    /** Saves the car. With new figures the learned consumption starts over, because it belonged to the old ones. */
    fun setCar(v: CarProfile) {
        prefs.edit().putString("car", v.toJson()).apply {
            if (!v.keepsAverageOf(car.value)) { remove("avgKm"); remove("avgLitres") }
        }.apply()
        car.value = v
    }

    private fun loadCar(): CarProfile? {
        prefs.getString("car", null)?.let { return CarProfile.parse(it) }
        // Updating from 0.8, which had these as built-in defaults and only stored changes.
        if (!prefs.contains("avgKm") && !prefs.contains("tankL")) return null
        fun old(key: String, default: Float) = prefs.getFloat(key, default).toString().toDouble()
        return CarProfile(FuelType.PETROL, old("engineL", 1.0f), old("tankL", 40f), old("typical", 6.5f))
    }

    val avgKm: Double get() = prefs.getFloat("avgKm", 0f).toDouble()
    val avgLitres: Double get() = prefs.getFloat("avgLitres", 0f).toDouble()
    fun saveAverage(km: Double, litres: Double) =
        prefs.edit().putFloat("avgKm", km.toFloat()).putFloat("avgLitres", litres.toFloat()).apply()

    /** Last PID list read from the car, so it can still be looked at after the drive. */
    val supported = MutableStateFlow(
        prefs.getString("supported", null).orEmpty().split(' ').mapNotNull { it.toIntOrNull(16) }.toSet(),
    )
    fun setSupported(v: Set<Int>) {
        prefs.edit().putString("supported", v.sorted().joinToString(" ") { "%02X".format(it) }).apply()
        supported.value = v
    }

    companion object {
        @Volatile private var instance: BridgeSettings? = null
        fun get(context: Context): BridgeSettings =
            instance ?: synchronized(this) { instance ?: BridgeSettings(context.applicationContext).also { instance = it } }
    }
}

data class RangeInfo(val km: Int? = null, val lPer100: Double? = null, val measured: Boolean = false)
