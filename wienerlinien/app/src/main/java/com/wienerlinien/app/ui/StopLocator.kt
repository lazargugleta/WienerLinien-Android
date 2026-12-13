package com.wienerlinien.app.ui

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.lifecycleScope
import com.wienerlinien.app.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One foreground fix shared by Nearby and the map. Stop listening after the first result. */
internal class StopLocator(
    private val activity: AppCompatActivity,
    private val onLocation: (Location) -> Unit,
    private val onError: (Int) -> Unit
) {
    private val manager by lazy { activity.getSystemService(LocationManager::class.java) }
    private var listener: LocationListenerCompat? = null
    private var timeout: Job? = null
    private val permission = activity.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.any { it }) request() else onError(R.string.location_permission)
    }

    val permitted: Boolean
        get() = activity.checkSelfPermission(ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            activity.checkSelfPermission(ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun request() {
        cancel()
        if (!permitted) {
            permission.launch(arrayOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION))
            return
        }
        val manager = this.manager
        if (manager == null || !LocationManagerCompat.isLocationEnabled(manager)) {
            onError(R.string.location_disabled)
            return
        }
        try {
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { manager.isProviderEnabled(it) }
            val recent = providers.mapNotNull { manager.getLastKnownLocation(it) }
                .maxByOrNull { it.elapsedRealtimeNanos }
            if (recent != null && isRecentFix(SystemClock.elapsedRealtimeNanos(), recent.elapsedRealtimeNanos)) {
                onLocation(recent)
                return
            }
            if (providers.isEmpty()) {
                onError(R.string.location_unavailable)
                return
            }
            val request = object : LocationListenerCompat {
                override fun onLocationChanged(location: Location) {
                    if (listener !== this) return
                    if (!isRecentFix(SystemClock.elapsedRealtimeNanos(), location.elapsedRealtimeNanos)) return
                    cancel()
                    onLocation(location)
                }
            }
            listener = request
            for (provider in providers) {
                manager.requestLocationUpdates(provider, 0L, 0f, request, activity.mainLooper)
            }
            timeout = activity.lifecycleScope.launch {
                delay(10_000)
                cancel()
                onError(R.string.location_unavailable)
            }
        } catch (_: SecurityException) {
            cancel()
            onError(R.string.location_permission)
        }
    }

    fun cancel() {
        timeout?.cancel()
        timeout = null
        listener?.let { manager?.removeUpdates(it) }
        listener = null
    }
}

internal fun isRecentFix(nowNanos: Long, fixNanos: Long): Boolean =
    nowNanos - fixNanos in 0L..60_000_000_000L
