package com.apnasiri

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread

/**
 * Setup screen. Asks for permissions one at a time (nothing is granted at install),
 * then starts/stops the always-listening "Hey Man" service, and connects Spotify.
 */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var spotifyButton: Button
    private lateinit var profile: Profile
    private lateinit var clientIdBox: EditText

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { status.text = i.getStringExtra(WakeService.EXTRA_TEXT) ?: "" ; refreshButtons() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light background: use dark status-bar icons so the clock/battery are visible
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        status = TextView(this).apply {
            text = "Say \"Hey Man\", then:\n\"play Tum Hi Ho\"\n\"call Mummy\"\n\"take me to Connaught Place\"\n\"open WhatsApp\""
            textSize = 18f; gravity = Gravity.CENTER; setTextColor(Color.DKGRAY)
        }
        toggle = Button(this).apply { textSize = 18f; setOnClickListener { onToggle() } }
        profile = Profile.load(this)
        spotifyButton = Button(this).apply { textSize = 16f; setOnClickListener { onSpotify() } }
        // Paste your Spotify client ID once (register the app at developer.spotify.com with redirect URI com.apnasiri://spotify-callback)
        clientIdBox = EditText(this).apply {
            hint = "Spotify client ID (paste, then press Enter)"; imeOptions = EditorInfo.IME_ACTION_DONE; setSingleLine()
            setOnEditorActionListener { v, _, _ ->
                getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("spotifyClientId", v.text.toString().trim()).apply()
                v.text = ""; status.text = "Client ID saved. Now tap Connect Spotify."; refreshButtons(); true
            }
        }
        // Type a command to test without the mic (runs through the same pipeline as speech)
        val input = EditText(this).apply {
            hint = "Or type a command…"; imeOptions = EditorInfo.IME_ACTION_GO; setSingleLine()
            setOnEditorActionListener { v, _, _ ->
                val typed = v.text.toString()
                if (typed.isNotBlank()) {
                    if (WakeService.running) {
                        startService(Intent(this@MainActivity, WakeService::class.java)
                            .setAction(WakeService.ACTION_SIMULATE).putExtra(WakeService.EXTRA_TEXT, typed))
                        status.text = "…"
                    } else status.text = "Press Start first"
                }
                v.text = ""; true
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(48, 48, 48, 48)
            addView(status); addView(toggle); addView(spotifyButton); addView(clientIdBox); addView(input)
        })
        handleSpotifyRedirect(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleSpotifyRedirect(intent) }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(WakeService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(statusReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(statusReceiver, filter)
        refreshButtons()
        // Returning from the overlay settings screen: carry on with setup.
        if (pendingStart) { pendingStart = false; onToggle() }
    }

    override fun onPause() { unregisterReceiver(statusReceiver); super.onPause() }

    private var pendingStart = false

    private fun refreshButtons() {
        profile = Profile.load(this)
        clientIdBox.visibility = if (Spotify.isConnected(this)) View.GONE else View.VISIBLE
        toggle.text = if (WakeService.running) "Stop \"Hey Man\"" else "Start \"Hey Man\""
        spotifyButton.text = when {
            profile.spotifyClientId.isBlank() -> "Spotify: paste your client ID below first"
            Spotify.isConnected(this) -> "Spotify connected ✓ (tap to disconnect)"
            else -> "Connect Spotify"
        }
        spotifyButton.isEnabled = profile.spotifyClientId.isNotBlank()
    }

    // --- Spotify ---------------------------------------------------------------------------

    private fun onSpotify() {
        if (Spotify.isConnected(this)) { Spotify.disconnect(this); refreshButtons(); return }
        startActivity(Intent(Intent.ACTION_VIEW, Spotify.authUri(this, profile.spotifyClientId)))
    }

    /** Spotify sends you back to this app (com.apnasiri://spotify-callback) after you log in. */
    private fun handleSpotifyRedirect(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != "com.apnasiri" || data.host != "spotify-callback") return
        i.data = null
        status.text = "Connecting Spotify…"
        thread {
            val error = Spotify.finishLogin(this, profile.spotifyClientId, data)
            runOnUiThread { status.text = error ?: "Spotify connected"; refreshButtons() }
        }
    }

    // --- Start / permissions ---------------------------------------------------------------

    private fun onToggle() {
        if (WakeService.running) {
            startService(Intent(this, WakeService::class.java).setAction(WakeService.ACTION_STOP)); return
        }
        // 1) Microphone
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC); return
        }
        // 2) Phone: "answer" / "decline" incoming calls, and "call <name>"
        val phonePerms = arrayOf(Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.CALL_PHONE)
        if (phonePerms.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } && !askedPhone) {
            askedPhone = true
            requestPermissions(phonePerms, REQ_PHONE); return
        }
        // 2b) Contacts: to find the person for "call <name>"
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED && !askedContacts) {
            askedContacts = true
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_CONTACTS); return
        }
        // 3) Notifications (Android 13+): so the "listening" indicator is visible
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !askedNotif) {
            askedNotif = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF); return
        }
        // 4) Display over other apps: lets the assistant open Maps/music while another app is in front
        if (!Settings.canDrawOverlays(this)) {
            status.text = "Last step: allow \"Display over other apps\" for Apna Siri, then come back."
            pendingStart = true
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        startForegroundService(Intent(this, WakeService::class.java))
        status.text = "Starting…"
    }

    private var askedNotif = false
    private var askedPhone = false
    private var askedContacts = false

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (code == REQ_MIC && res.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            status.text = "Microphone permission is needed to hear \"Hey Man\"."; return
        }
        onToggle() // continue the setup chain (other denials are fine)
    }

    companion object { private const val REQ_MIC = 1; private const val REQ_NOTIF = 2; private const val REQ_PHONE = 3; private const val REQ_CONTACTS = 4 }
}
