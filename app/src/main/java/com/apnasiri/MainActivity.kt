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
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Setup screen. Asks for permissions one at a time (nothing is granted at install),
 * then starts/stops the always-listening "Hey Man" service.
 */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private val profile by lazy { Profile.load(this) }
    private val actions by lazy { Actions(this, profile) }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { status.text = i.getStringExtra(WakeService.EXTRA_TEXT) ?: "" ; refreshButton() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light background: use dark status-bar icons so the clock/battery are visible
        window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        status =TextView(this).apply {
            text = "Say \"Hey Man\", then:\n\"play Tum Hi Ho\"\n\"open WhatsApp\"\n\"directions to Connaught Place\""
            textSize = 18f; gravity = Gravity.CENTER; setTextColor(Color.DKGRAY)
        }
        toggle = Button(this).apply { textSize = 18f; setOnClickListener { onToggle() } }
        // Type a command to test without the mic
        val input = EditText(this).apply {
            hint = "Or type a command…"; imeOptions = EditorInfo.IME_ACTION_GO; setSingleLine()
            setOnEditorActionListener { v, _, _ ->
                val typed = v.text.toString()
                if (typed.isNotBlank()) status.text = actions.run(CommandParser.parse(typed, profile))
                v.text = ""; true
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(48, 48, 48, 48)
            addView(status); addView(toggle); addView(input)
        })
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(WakeService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(statusReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(statusReceiver, filter)
        refreshButton()
        // Returning from the overlay settings screen: carry on with setup.
        if (pendingStart) { pendingStart = false; onToggle() }
    }

    override fun onPause() { unregisterReceiver(statusReceiver); super.onPause() }

    private var pendingStart = false

    private fun refreshButton() {
        toggle.text = if (WakeService.running) "Stop \"Hey Man\"" else "Start \"Hey Man\""
    }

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
        onToggle() // continue the setup chain (notification denial is fine)
    }

    companion object { private const val REQ_MIC = 1; private const val REQ_NOTIF = 2; private const val REQ_PHONE = 3; private const val REQ_CONTACTS = 4 }
}
