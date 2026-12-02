package com.apnasiri

import android.content.Context
import android.location.Geocoder
import java.util.Locale

/** Looks a spoken place name up on the map, so it can be read back for confirmation. */
object Places {
    data class Place(val spoken: String, val lat: Double, val lng: Double)

    /** Blocking (network). Tries each alternative the speech recognizer offered, best first. */
    @Suppress("DEPRECATION")
    fun find(ctx: Context, names: List<String>): Place? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(ctx, Locale.getDefault())
        for (name in names.filter { it.isNotBlank() }.take(3)) {
            val a = try { geocoder.getFromLocationName(name, 1)?.firstOrNull() } catch (e: Exception) { null } ?: continue
            if (!a.hasLatitude() || !a.hasLongitude()) continue
            val parts = listOfNotNull(
                a.featureName?.takeIf { f -> f.any { it.isLetter() } },
                a.thoroughfare,
                a.subLocality,
                a.locality ?: a.subAdminArea,
                a.adminArea,
            ).distinct().take(4)
            val spoken = parts.joinToString(", ").ifBlank { a.getAddressLine(0) ?: name }
            return Place(spoken, a.latitude, a.longitude)
        }
        return null
    }
}
