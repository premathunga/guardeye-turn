package com.guardeye.app.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.guardeye.app.model.DeviceLocation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

class LocationTracker(private val context: Context) {

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    fun observeLocation(minTimeMs: Long = 30_000L, minDistanceMeters: Float = 15f): Flow<DeviceLocation> =
        callbackFlow {
            if (!hasLocationPermission()) {
                close()
                return@callbackFlow
            }
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

            val listener = LocationListener { location ->
                trySend(location.toDeviceLocation())
            }

            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).forEach { provider ->
                if (runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)) {
                    runCatching { manager.getLastKnownLocation(provider) }
                        .getOrNull()
                        ?.let { trySend(it.toDeviceLocation()) }
                    runCatching {
                        manager.requestLocationUpdates(
                            provider,
                            minTimeMs,
                            minDistanceMeters,
                            listener,
                            Looper.getMainLooper()
                        )
                    }
                }
            }

            awaitClose {
                runCatching { manager.removeUpdates(listener) }
            }
        }

    private fun Location.toDeviceLocation(): DeviceLocation =
        DeviceLocation(
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = accuracy,
            updatedAtMillis = time
        )
}
