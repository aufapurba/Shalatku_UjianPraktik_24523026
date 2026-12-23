/**
 * @author      masjohncook
 * @version     1.0.0
 * @copyright   (C) Copyright 2026
 * @license     None
 * @maintainer  masjohncook
 * @status      Exam starter -- see EXAM.md, Task 4 (Location access)
 */
package com.example.shalatku.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Seam for testability: ShalatkuViewModel depends on this interface, not the concrete
// Play-Services-backed class, so unit tests can substitute a plain in-memory fake.
/**
 * Abstraction over "get the device's last known location" so callers don't
 * depend on a concrete Play Services implementation.
 */
interface LocationSource {
    /**
     * Returns the device's last known location, if available.
     *
     * @return a (latitude, longitude) pair, or null if unavailable/denied.
     */
    suspend fun getLastLocation(): Pair<Double, Double>?

    /**
     * Reverse-geocodes [lat] and [lon] into a human-readable city/region name
     * (e.g. "Yogyakarta, Indonesia"). Returns a fallback string on failure.
     */
    suspend fun getLocationName(lat: Double, lon: Double): String
}

// Device location for the real prayer schedule / Qibla direction. Requires
// ACCESS_COARSE_LOCATION to already be granted by the caller before use.
/**
 * Play-Services-backed [LocationSource] used to power the real prayer
 * schedule and Qibla direction features.
 *
 * @param context application/activity context used to obtain the fused
 * location provider client.
 */
class LocationProvider(private val context: Context) : LocationSource {

    /**
     * Returns the cached fix, or actively requests one if there is no cache.
     *
     * @return a (latitude, longitude) pair, or null if denied or unavailable.
     */
    @SuppressLint("MissingPermission")
    override suspend fun getLastLocation(): Pair<Double, Double>? {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null

        val client = LocationServices.getFusedLocationProviderClient(context)
        val cancellation = CancellationTokenSource()
        val location = try {
            client.lastLocation.awaitOrNull()
                ?: withTimeoutOrNull(10_000) {
                    client.getCurrentLocation(
                        Priority.PRIORITY_BALANCED_POWER_ACCURACY, cancellation.token
                    ).awaitOrNull()
                }
        } catch (e: SecurityException) {
            null
        } finally {
            cancellation.cancel()
        }
        return location?.let { it.latitude to it.longitude }
    }

    /**
     * Reverse-geocodes the coordinates into "City, Country". Falls back to the
     * formatted coordinates if the geocoder fails or finds nothing.
     */
    override suspend fun getLocationName(lat: Double, lon: Double): String = withContext(Dispatchers.IO) {
        val name = runCatching {
            @Suppress("DEPRECATION")
            val address = Geocoder(context, Locale.getDefault())
                .getFromLocation(lat, lon, 1)
                ?.firstOrNull()
            listOfNotNull(
                address?.locality ?: address?.subAdminArea ?: address?.adminArea,
                address?.countryName
            ).joinToString(", ")
        }.getOrNull()
        if (name.isNullOrBlank()) String.format(Locale.US, "%.3f, %.3f", lat, lon) else name
    }

    /** Suspends until this Play Services task finishes; null on failure or cancel. */
    private suspend fun <T> Task<T>.awaitOrNull(): T? = suspendCancellableCoroutine { cont ->
        addOnCompleteListener { task ->
            if (cont.isActive) cont.resume(if (task.isSuccessful) task.result else null)
        }
    }

    companion object {
        val FALLBACK_LOCATION = -7.7956 to 110.3695
    }
}
