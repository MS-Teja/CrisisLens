package com.crisislens.engine

import android.content.Context
import android.os.Looper
import com.google.android.gms.location.*

object LocationHelper {
    private const val GPS_TIMEOUT_MS = 10_000L

    fun getLocation(
        context: Context,
        onResult: (Double, Double) -> Unit,
        onFail: () -> Unit
    ) {
        val fusedClient = LocationServices.getFusedLocationProviderClient(context)

        // Try last known location first
        fusedClient.lastLocation
            .addOnSuccessListener { location ->
                if (location != null) {
                    onResult(location.latitude, location.longitude)
                } else {
                    // Request fresh fix with timeout
                    val request = CurrentLocationRequest.Builder()
                        .setDurationMillis(GPS_TIMEOUT_MS)
                        .setMaxUpdateAgeMillis(0)
                        .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                        .build()

                    fusedClient.getCurrentLocation(request, null)
                        .addOnSuccessListener { loc ->
                            if (loc != null) {
                                onResult(loc.latitude, loc.longitude)
                            } else {
                                onFail()
                            }
                        }
                        .addOnFailureListener { onFail() }
                }
            }
            .addOnFailureListener {
                // Fallback: request fresh location
                val request = CurrentLocationRequest.Builder()
                    .setDurationMillis(GPS_TIMEOUT_MS)
                    .setMaxUpdateAgeMillis(0)
                    .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                    .build()

                fusedClient.getCurrentLocation(request, null)
                    .addOnSuccessListener { loc ->
                        if (loc != null) {
                            onResult(loc.latitude, loc.longitude)
                        } else {
                            onFail()
                        }
                    }
                    .addOnFailureListener { onFail() }
            }
    }

    fun formatCoords(lat: Double, lng: Double): String = "%.4f,%.4f".format(lat, lng)
}
