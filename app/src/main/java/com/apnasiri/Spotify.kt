package com.apnasiri

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Spotify Web API (official). Needs Spotify Premium and a free app registered at developer.spotify.com
 * with the redirect URI [REDIRECT_URI]. Login uses PKCE, so no secret is stored in the app.
 * Every function except [authUri] and [isConnected] blocks on the network: call them off the main thread.
 */
object Spotify {
    const val REDIRECT_URI = "com.apnasiri://spotify-callback"
    private const val SCOPES = "user-modify-playback-state user-read-playback-state"
    private const val API = "https://api.spotify.com/v1"

    private class ApiError(val code: Int, body: String) : Exception("Spotify $code: $body")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("spotify", Context.MODE_PRIVATE)
    fun isConnected(ctx: Context) = prefs(ctx).getString("refresh", null) != null
    fun disconnect(ctx: Context) = prefs(ctx).edit().clear().apply()

    // --- Login -----------------------------------------------------------------------------

    fun authUri(ctx: Context, clientId: String): Uri {
        val bytes = ByteArray(48).also { SecureRandom().nextBytes(it) }
        val verifier = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        prefs(ctx).edit().putString("verifier", verifier).apply()
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        )
        return Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("scope", SCOPES)
            .build()
    }

    /** Finishes login from the redirect. Returns null on success, or an error message. */
    fun finishLogin(ctx: Context, clientId: String, callback: Uri): String? {
        callback.getQueryParameter("error")?.let { return "Spotify said: $it" }
        val code = callback.getQueryParameter("code") ?: return "No login code received"
        val verifier = prefs(ctx).getString("verifier", null) ?: return "Login expired, try again"
        return tokenRequest(
            ctx,
            "grant_type=authorization_code&code=${enc(code)}&redirect_uri=${enc(REDIRECT_URI)}" +
                "&client_id=${enc(clientId)}&code_verifier=${enc(verifier)}"
        )
    }

    private fun tokenRequest(ctx: Context, form: String): String? = try {
        val (code, text) = http("POST", "https://accounts.spotify.com/api/token",
            mapOf("Content-Type" to "application/x-www-form-urlencoded"), form)
        if (code != 200) "Spotify login failed ($code)"
        else {
            val j = JSONObject(text)
            val e = prefs(ctx).edit()
                .putString("access", j.getString("access_token"))
                .putLong("exp", System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
            j.optString("refresh_token").takeIf { it.isNotBlank() }?.let { e.putString("refresh", it) }
            e.apply(); null
        }
    } catch (e: Exception) { "Network problem: ${e.message}" }

    private fun accessToken(ctx: Context, clientId: String, force: Boolean = false): String? {
        val p = prefs(ctx)
        if (!force && System.currentTimeMillis() < p.getLong("exp", 0) - 30_000) p.getString("access", null)?.let { return it }
        val refresh = p.getString("refresh", null) ?: return null
        tokenRequest(ctx, "grant_type=refresh_token&refresh_token=${enc(refresh)}&client_id=${enc(clientId)}") ?: return p.getString("access", null)
        return null
    }

    // --- HTTP ------------------------------------------------------------------------------

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun http(method: String, url: String, headers: Map<String, String> = emptyMap(), body: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 8000; c.readTimeout = 10000
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        return code to text
    }

    private fun api(ctx: Context, clientId: String, method: String, path: String, body: String? = null): Pair<Int, String> {
        var token = accessToken(ctx, clientId) ?: throw ApiError(401, "no token")
        fun go() = http(method, "$API$path", mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"),
            body ?: if (method == "GET") null else "")
        var r = go()
        if (r.first == 401) { token = accessToken(ctx, clientId, force = true) ?: throw ApiError(401, "expired"); r = go() }
        return r
    }

    private fun friendly(e: Exception): String = when {
        e is ApiError && e.code == 401 -> "Spotify login expired. Reconnect it in the app."
        e is ApiError && e.code == 403 -> "Spotify Premium is needed for playback."
        e is ApiError && e.code == 429 -> "Spotify is busy, try again."
        e is ApiError -> "Spotify error ${e.code}."
        e is IOException -> "No internet for Spotify."
        else -> "Spotify problem."
    }

    // --- Playback --------------------------------------------------------------------------

    private data class Item(val type: String, val name: String, val by: String?, val uri: String)

    private fun search(ctx: Context, id: String, q: String, types: String): List<Item> {
        val (code, text) = api(ctx, id, "GET", "/search?q=${enc(q)}&type=$types&limit=5")
        if (code != 200) throw ApiError(code, text)
        val j = JSONObject(text)
        val out = ArrayList<Item>()
        fun collect(key: String, type: String, by: (JSONObject) -> String?) {
            val arr = j.optJSONObject(key)?.optJSONArray("items") ?: return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue   // playlists can contain nulls
                out.add(Item(type, o.optString("name"), by(o), o.optString("uri")))
            }
        }
        val firstArtist = { o: JSONObject -> o.optJSONArray("artists")?.optJSONObject(0)?.optString("name") }
        collect("tracks", "track", firstArtist)
        collect("artists", "artist") { null }
        collect("albums", "album", firstArtist)
        collect("playlists", "playlist") { o -> o.optJSONObject("owner")?.optString("display_name") }
        return out
    }

    /** Finds the best match for what you said and plays it. Returns what to tell you. */
    fun play(ctx: Context, clientId: String, cmd: Command.PlaySong): String = try {
        val types = when (cmd.kind) { "song" -> "track"; "artist" -> "artist"; "album" -> "album"; "playlist" -> "playlist"; else -> "track,artist,album,playlist" }
        var items = emptyList<Item>()
        if (cmd.artist != null) {
            items = search(ctx, clientId, "track:${cmd.query} artist:${cmd.artist}", "track")
            if (items.isEmpty()) items = search(ctx, clientId, "${cmd.query} ${cmd.artist}", "track")
        }
        if (items.isEmpty()) items = search(ctx, clientId, cmd.query, types)
        val priority = listOf("track", "artist", "album", "playlist")
        val best = items.withIndex().maxWithOrNull(
            compareBy<IndexedValue<Item>> { Text.similarity(cmd.query, it.value.name) }
                .thenBy { -priority.indexOf(it.value.type) }.thenBy { -it.index }
        )?.value
        if (best == null) "I couldn't find ${cmd.query} on Spotify"
        else {
            val body = if (best.type == "track") """{"uris":["${best.uri}"]}""" else """{"context_uri":"${best.uri}"}"""
            startPlayback(ctx, clientId, body)
            val label = if (best.by != null && best.type != "playlist") "${best.name} by ${best.by}" else best.name
            when (best.type) { "artist" -> "Playing songs by ${best.name}"; "album" -> "Playing album $label"; "playlist" -> "Playing playlist ${best.name}"; else -> "Playing $label" }
        }
    } catch (e: Exception) { friendly(e) }

    /** Resume, pause, next, previous. Returns null if Spotify could not be reached (caller falls back to media keys). */
    fun control(ctx: Context, clientId: String, action: MediaAction): String? = try {
        when (action) {
            MediaAction.RESUME -> { startPlayback(ctx, clientId, null); "Resuming" }
            MediaAction.PAUSE -> { check(ctx, clientId, api(ctx, clientId, "PUT", "/me/player/pause")); "Paused" }
            MediaAction.NEXT -> { check(ctx, clientId, api(ctx, clientId, "POST", "/me/player/next")); "Next song" }
            MediaAction.PREVIOUS -> { check(ctx, clientId, api(ctx, clientId, "POST", "/me/player/previous")); "Previous song" }
        }
    } catch (e: Exception) { if (e is ApiError && e.code != 404) friendly(e) else null }

    private fun check(ctx: Context, id: String, r: Pair<Int, String>) {
        if (r.first !in 200..299) throw ApiError(r.first, r.second)
    }

    /** Plays on the active device; if none is active, picks your phone (opening Spotify once if it isn't running). */
    private fun startPlayback(ctx: Context, id: String, body: String?) {
        var r = api(ctx, id, "PUT", "/me/player/play", body)
        if (r.first == 404) {
            val device = findDevice(ctx, id) ?: throw ApiError(404, "no device")
            r = api(ctx, id, "PUT", "/me/player/play?device_id=${enc(device)}", body)
        }
        if (r.first !in 200..299) throw ApiError(r.first, r.second)
    }

    private fun devices(ctx: Context, id: String): List<Triple<String, String, Boolean>> {
        val (code, text) = api(ctx, id, "GET", "/me/player/devices")
        if (code != 200) return emptyList()
        val arr = JSONObject(text).optJSONArray("devices") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .map { Triple(it.optString("id"), it.optString("type"), it.optBoolean("is_active")) }
    }

    private fun findDevice(ctx: Context, id: String): String? {
        var list = devices(ctx, id)
        if (list.isEmpty()) {
            // Spotify isn't running: start it, then wait for it to appear as a device.
            ctx.packageManager.getLaunchIntentForPackage("com.spotify.music")?.let {
                try { ctx.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
            repeat(8) { if (list.isEmpty()) { Thread.sleep(1000); list = devices(ctx, id) } }
        }
        return (list.firstOrNull { it.third } ?: list.firstOrNull { it.second.equals("Smartphone", true) } ?: list.firstOrNull())?.first
    }
}
