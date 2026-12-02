package com.apnasiri

import android.content.Context
import org.json.JSONObject

/**
 * Your personal settings, read from assets/profile.json:
 *  - apps:    spoken name -> app label or package name ("insta" -> "com.instagram.android")
 *  - places:  spoken name -> address ("home" -> "12 MG Road, Pune")
 *  - contacts: spoken name -> exact contact name or a number
 *  - musicApp: package used when Spotify isn't connected
 *  - phrases: exact spoken phrase -> canonical command ("take me home" -> "directions to home")
 *  - spotifyClientId: from developer.spotify.com, enables real playback
 *  - speakResults: speak short confirmations aloud
 */
class Profile(
    val apps: Map<String, String>,
    val places: Map<String, String>,
    val musicApp: String,
    val phrases: Map<String, String>,
    val contacts: Map<String, String> = emptyMap(),
    val spotifyClientId: String = "",
    val speakResults: Boolean = true,
    /** How sure the wake-word listener must be (0 to 1). Raise it if videos/people still wake it, lower it if "Hey Man" is missed. */
    val wakeConfidence: Double = 0.6,
) {
    /** Rewrites a heard phrase using your custom phrases. */
    fun normalize(text: String): String =
        phrases[text.trim().lowercase().replace(Regex("[.,!?]"), "")] ?: text

    companion object {
        fun load(ctx: Context): Profile = try {
            val json = JSONObject(ctx.assets.open("profile.json").bufferedReader().use { it.readText() })
            Profile(
                map(json.optJSONObject("apps")),
                map(json.optJSONObject("places")),
                json.optString("musicApp"),
                map(json.optJSONObject("phrases")),
                map(json.optJSONObject("contacts")),
                json.optString("spotifyClientId").trim()
                    .ifBlank { ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("spotifyClientId", "")?.trim().orEmpty() },
                json.optBoolean("speakResults", true),
                json.optDouble("wakeConfidence", 0.6),
            )
        } catch (e: Exception) {
            Profile(emptyMap(), emptyMap(), "", emptyMap())
        }

        private fun map(o: JSONObject?): Map<String, String> {
            if (o == null) return emptyMap()
            val out = HashMap<String, String>()
            o.keys().forEach { k ->
                if (k.startsWith("_")) return@forEach // "_help" notes
                o.optString(k).takeIf { it.isNotBlank() }?.let { out[k.lowercase()] = it }
            }
            return out
        }
    }
}
