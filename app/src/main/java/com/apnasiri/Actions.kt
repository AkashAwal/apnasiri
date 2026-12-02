package com.apnasiri

import android.Manifest
import android.app.NotificationManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.MediaStore
import android.telecom.TelecomManager

/** Executes a Command; returns a short message to show the user. */
class Actions(private val ctx: Context, private val profile: Profile = Profile(emptyMap(), emptyMap(), "", emptyMap())) {

    companion object {
        private var savedRingerMode: Int? = null
        private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    }

    fun run(cmd: Command): String = when (cmd) {
        is Command.PlaySong -> playSong(cmd.query, cmd.kind)
        is Command.OpenApp -> openApp(cmd.name)
        is Command.Call -> call(cmd.who)
        is Command.Directions -> directions(cmd.place)
        Command.AnswerCall -> answerCall()
        Command.DeclineCall -> declineCall()
        Command.SilenceCall -> silenceCall()
        is Command.Unknown -> if (cmd.heard.isBlank()) "Didn't catch that" else "Not understood: \"${cmd.heard}\""
    }

    private fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun start(intent: Intent): Boolean = try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    // --- Music -----------------------------------------------------------------------------

    private fun playSong(query: String, kind: String?): String {
        // Asks a music app (Spotify, YouTube Music, ...) to search and play.
        fun playIntent() = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(SearchManager.QUERY, query)
            when (kind) {
                "artist" -> { putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE); putExtra(MediaStore.EXTRA_MEDIA_ARTIST, query) }
                "album" -> { putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE); putExtra(MediaStore.EXTRA_MEDIA_ALBUM, query) }
                "playlist" -> putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE)
                "song" -> { putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE); putExtra(MediaStore.EXTRA_MEDIA_TITLE, query) }
                else -> putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*") // song, artist or album
            }
        }
        // Your preferred app (from profile.json) avoids Android's "choose an app" popup.
        if (profile.musicApp.isNotBlank() && start(playIntent().setPackage(profile.musicApp))) return "Playing $query"
        if (start(playIntent())) return "Playing $query"
        val yt = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}"))
        return if (start(yt)) "Searching YouTube for $query" else "No app to play music"
    }

    // --- Apps ------------------------------------------------------------------------------

    private fun openApp(name: String): String {
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val spoken = name.trim()
        // Your own aliases first ("insta" -> Instagram), then match against app names.
        val target = profile.apps[spoken.lowercase()] ?: spoken
        val t = norm(target)
        // Names are compared ignoring spaces/punctuation, so "kotak 811" matches "Kotak811".
        val match = apps.firstOrNull { it.second.equals(target, true) }
            ?: apps.firstOrNull { norm(it.first) == t }
            ?: apps.filter { norm(it.first).contains(t) }.minByOrNull { it.first.length }
            ?: apps.filter { norm(it.first).length >= 3 && t.contains(norm(it.first)) }.maxByOrNull { it.first.length }
        val intent = match?.let { pm.getLaunchIntentForPackage(it.second) }
        return if (match != null && intent != null && start(intent)) "Opening ${match.first}"
        else "Couldn't find app \"$name\""
    }

    // --- Directions ------------------------------------------------------------------------

    private fun directions(spokenPlace: String): String {
        val place = profile.places[spokenPlace.trim().lowercase()] ?: spokenPlace
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(place)}"))
            .setPackage("com.google.android.apps.maps")
        if (start(nav)) return "Navigating to $spokenPlace"
        val web = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(place)}")
        )
        return if (start(web)) "Directions to $spokenPlace" else "No maps app found"
    }

    // --- Calling someone -------------------------------------------------------------------

    private fun looksLikeNumber(s: String) = s.none { it.isLetter() } && s.count { it.isDigit() } >= 7

    private fun call(spoken: String): String {
        if (!granted(Manifest.permission.CALL_PHONE)) return "Call permission needed"
        val alias = profile.contacts[spoken.trim().lowercase()] ?: spoken
        val number: String
        val label: String
        if (looksLikeNumber(alias)) {
            number = alias.filter { it.isDigit() || it == '+' }; label = number
        } else {
            if (!granted(Manifest.permission.READ_CONTACTS)) return "Contacts permission needed"
            val c = findContact(alias) ?: return "No contact named \"$spoken\""
            number = c.second; label = c.first
        }
        return if (start(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)))) "Calling $label" else "Couldn't call"
    }

    /** Best contact for a spoken name: exact, then partial, then close spelling (speech recognition mishears names). */
    private fun findContact(spoken: String): Pair<String, String>? {
        val wanted = norm(spoken)
        if (wanted.isEmpty()) return null
        var best: Pair<String, String>? = null
        var bestScore = Int.MAX_VALUE
        val cols = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, cols, null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                val name = cur.getString(0) ?: continue
                val number = cur.getString(1) ?: continue
                val n = norm(name)
                val score = when {
                    n == wanted -> 0
                    n.startsWith(wanted) || (n.length >= 3 && wanted.startsWith(n)) -> 1
                    n.contains(wanted) -> 2
                    else -> editDistance(n, wanted).let { d -> if (d <= maxOf(1, wanted.length / 4)) 3 + d else Int.MAX_VALUE }
                }
                if (score < bestScore) { bestScore = score; best = name to number }
            }
        }
        return best
    }

    private fun editDistance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    // --- Incoming calls (talks to Android's phone system directly, so it works the same
    //     whether the call is ringing on the phone, earbuds or a car) -------------------------

    private fun telecom(): TelecomManager? =
        if (granted(Manifest.permission.ANSWER_PHONE_CALLS)) ctx.getSystemService(TelecomManager::class.java) else null

    @Suppress("DEPRECATION")
    private fun answerCall(): String {
        val tm = telecom() ?: return "Phone permission needed"
        return try { tm.acceptRingingCall(); "Answering call" } catch (e: Exception) { "Couldn't answer" }
    }

    @Suppress("DEPRECATION")
    private fun declineCall(): String {
        val tm = telecom() ?: return "Phone permission needed"
        return try { if (tm.endCall()) "Call declined" else "No call to decline" } catch (e: Exception) { "Couldn't decline" }
    }

    /** Mutes the ringer for this call, then restores your previous ringer mode. */
    private fun silenceCall(): String {
        val am = ctx.getSystemService(AudioManager::class.java)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        return try {
            if (savedRingerMode == null) savedRingerMode = am.ringerMode
            // Full silence needs "Do Not Disturb access"; vibrate-only works without it.
            am.ringerMode = if (nm.isNotificationPolicyAccessGranted) AudioManager.RINGER_MODE_SILENT
            else AudioManager.RINGER_MODE_VIBRATE
            Handler(Looper.getMainLooper()).postDelayed({
                savedRingerMode?.let { am.ringerMode = it }; savedRingerMode = null
            }, 45_000)
            "Ringer silenced"
        } catch (e: SecurityException) { "Couldn't silence" }
    }
}
