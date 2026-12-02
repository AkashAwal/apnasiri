package com.apnasiri

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telecom.TelecomManager

/** A person or number the assistant is about to call. [confirm] = ask "Call X?" first because the match wasn't exact. */
sealed class CallTarget {
    data class Dial(val label: String, val number: String, val confirm: Boolean) : CallTarget()
    data class Problem(val msg: String) : CallTarget()
}

/** The simple, single-step actions. Longer conversations (directions, calling) live in WakeService. */
class Actions(private val ctx: Context, private val profile: Profile = Profile(emptyMap(), emptyMap(), "", emptyMap())) {

    companion object {
        private var savedRingerMode: Int? = null
    }

    fun run(cmd: Command): String = when (cmd) {
        is Command.OpenApp -> openApp(cmd.name)
        Command.AnswerCall -> answerCall()
        Command.DeclineCall -> declineCall()
        Command.SilenceCall -> silenceCall()
        else -> "Not understood"
    }

    private fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun start(intent: Intent): Boolean = try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    // --- Apps ------------------------------------------------------------------------------

    private fun openApp(name: String): String {
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val spoken = name.trim()
        // Your own aliases first ("insta" -> Instagram), then match against app names.
        val target = profile.apps[spoken.lowercase()] ?: spoken
        val t = Text.norm(target)
        // Names are compared ignoring spaces/punctuation, so "kotak 811" matches "Kotak811".
        val match = apps.firstOrNull { it.second.equals(target, true) }
            ?: apps.firstOrNull { Text.norm(it.first) == t }
            ?: apps.filter { Text.norm(it.first).contains(t) }.minByOrNull { it.first.length }
            ?: apps.filter { Text.norm(it.first).length >= 3 && t.contains(Text.norm(it.first)) }.maxByOrNull { it.first.length }
            // Mishearings ("instagram" -> "insta gram"): accept a close spelling
            ?: apps.map { it to Text.similarity(t, it.first) }.filter { it.second >= 0.75 }.maxByOrNull { it.second }?.first
        val intent = match?.let { pm.getLaunchIntentForPackage(it.second) }
        return if (match != null && intent != null && start(intent)) "Opening ${match.first}"
        else "Couldn't find app \"$name\""
    }

    // --- Directions ------------------------------------------------------------------------

    /** Starts Google Maps navigation. Uses coordinates when known (most precise), else the place text. */
    fun navigate(lat: Double?, lng: Double?, query: String, mode: Char, label: String): String {
        val dest = if (lat != null && lng != null) "$lat,$lng" else query
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(dest)}&mode=$mode"))
            .setPackage("com.google.android.apps.maps")
        val how = when (mode) { 'w' -> "on foot"; 'b' -> "by bicycle"; 'l' -> "by two-wheeler"; else -> "by car" }
        if (start(nav)) return "Navigating to $label, $how"
        val travel = when (mode) { 'w' -> "walking"; 'b' -> "bicycling"; 'l' -> "two-wheeler"; else -> "driving" }
        val web = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(dest)}&travelmode=$travel")
        )
        return if (start(web)) "Directions to $label, $how" else "No maps app found"
    }

    // --- Calling someone -------------------------------------------------------------------

    private fun looksLikeNumber(s: String) = s.none { it.isLetter() } && s.count { it.isDigit() } >= 7

    /** Blocking (contacts query). Works out who to call and whether to double-check with you first. */
    fun callTarget(spoken: String): CallTarget {
        if (!granted(Manifest.permission.CALL_PHONE)) return CallTarget.Problem("Call permission needed")
        val alias = profile.contacts[spoken.trim().lowercase()] ?: spoken
        if (looksLikeNumber(alias)) {
            val number = alias.filter { it.isDigit() || it == '+' }
            return CallTarget.Dial(number.chunked(1).joinToString(" "), number, confirm = true)
        }
        if (!granted(Manifest.permission.READ_CONTACTS)) return CallTarget.Problem("Contacts permission needed")
        val (match, exact) = findContact(alias) ?: return CallTarget.Problem("No contact named $spoken")
        return CallTarget.Dial(match.first, match.second, confirm = !exact)
    }

    fun placeCall(t: CallTarget.Dial): String =
        if (start(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", t.number, null)))) "Calling ${t.label}" else "Couldn't call"

    /** Best contact for a spoken name: exact, then partial, then close spelling. Second value = was it an exact match. */
    private fun findContact(spoken: String): Pair<Pair<String, String>, Boolean>? {
        val wanted = Text.norm(spoken)
        if (wanted.isEmpty()) return null
        var best: Pair<String, String>? = null
        var bestScore = Int.MAX_VALUE
        val cols = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, cols, null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                val name = cur.getString(0) ?: continue
                val number = cur.getString(1) ?: continue
                val n = Text.norm(name)
                val score = when {
                    n == wanted -> 0
                    n.startsWith(wanted) || (n.length >= 3 && wanted.startsWith(n)) -> 1
                    n.contains(wanted) -> 2
                    else -> Text.editDistance(n, wanted).let { d -> if (d <= maxOf(1, wanted.length / 4)) 3 + d else Int.MAX_VALUE }
                }
                if (score < bestScore) { bestScore = score; best = name to number }
            }
        }
        return best?.let { it to (bestScore == 0) }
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
