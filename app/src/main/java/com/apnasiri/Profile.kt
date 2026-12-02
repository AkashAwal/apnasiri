package com.apnasiri

import android.content.Context
import org.json.JSONObject

/**
 * Your personal settings, read from assets/profile.json:
 *  - apps:    spoken name -> app label or package name ("insta" -> "com.instagram.android")
 *  - places:  spoken name -> address ("home" -> "12 MG Road, Pune")
 *  - musicApp: package that should play songs, so Android doesn't show a chooser
 *  - phrases: exact spoken phrase -> canonical command ("take me home" -> "directions to home")
 */
class Profile(
    val apps: Map<String, String>,
    val places: Map<String, String>,
    val musicApp: String,
    val phrases: Map<String, String>,
    val contacts: Map<String, String> = emptyMap(),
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
