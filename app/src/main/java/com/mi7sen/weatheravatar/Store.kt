package com.mi7sen.weatheravatar

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Saved state shared by the app, the worker and the widgets. */
class Store(ctx: Context) {
    private val p = ctx.getSharedPreferences("wx", Context.MODE_PRIVATE)

    var json: String?
        get() = p.getString("json", null)
        set(v) = p.edit().putString("json", v).apply()

    var airJson: String?
        get() = p.getString("air", null)
        set(v) = p.edit().putString("air", v).apply()

    fun isOn(key: String): Boolean = p.getBoolean("on_$key", true)
    fun setOn(key: String, on: Boolean) = p.edit().putBoolean("on_$key", on).apply()

    var updatedAt: Long
        get() = p.getLong("updated", 0L)
        set(v) = p.edit().putLong("updated", v).apply()

    var lat: Double
        get() = p.getFloat("lat", Float.NaN).toDouble()
        set(v) = p.edit().putFloat("lat", v.toFloat()).apply()

    var lon: Double
        get() = p.getFloat("lon", Float.NaN).toDouble()
        set(v) = p.edit().putFloat("lon", v.toFloat()).apply()

    /** Alert keys that were active at the last check. */
    var activeKeys: Set<String>
        get() = p.getStringSet("active", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("active", v).apply()

    /** Alert keys held back during quiet hours, sent with the morning summary. */
    var heldKeys: Set<String>
        get() = p.getStringSet("held", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("held", v).apply()

    fun hasLocation() = !lat.isNaN() && !lon.isNaN()

    fun forecast(): Forecast? = try {
        json?.let { Weather.parse(it, airJson) }
    } catch (e: Exception) {
        null
    }
}

object Locator {
    fun hasFine(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(ctx: Context) =
        Build.VERSION.SDK_INT < 29 ||
            ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Best effort: a fresh fix (API 30+) or the last known one. Null if not allowed. */
    @SuppressLint("MissingPermission")
    suspend fun locate(ctx: Context): Location? {
        if (!hasFine(ctx)) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (Build.VERSION.SDK_INT >= 30) {
            for (prov in providers.filter { it != LocationManager.PASSIVE_PROVIDER }) {
                val fix = withTimeoutOrNull(12000) {
                    suspendCancellableCoroutine<Location?> { cont ->
                        val cs = CancellationSignal()
                        cont.invokeOnCancellation { cs.cancel() }
                        try {
                            lm.getCurrentLocation(prov, cs, ctx.mainExecutor) { loc -> if (cont.isActive) cont.resume(loc) }
                        } catch (e: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }
                if (fix != null) return fix
            }
        }
        return providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
    }
}
