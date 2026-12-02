package com.apnasiri

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Foreground service. Listens offline for "hey man" using Vosk constrained to that phrase,
 * then hands the mic to Android's SpeechRecognizer to hear the actual command.
 */
class WakeService : Service() {
    companion object {
        const val ACTION_STOP = "com.apnasiri.STOP"
        const val ACTION_STATUS = "com.apnasiri.STATUS"
        const val ACTION_SIMULATE = "com.apnasiri.SIMULATE"
        const val EXTRA_TEXT = "text"
        private const val CHANNEL = "wake"
        private const val NOTIF_ID = 1
        private const val WAKE_PHRASE = "hey man"
        @Volatile var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var vosk: SpeechService? = null
    private var recognizer: SpeechRecognizer? = null
    private val profile by lazy { Profile.load(this) }
    private val actions by lazy { Actions(this, profile) }
    private val bar by lazy { ListeningBar(this) }
    private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { shutdown(); return START_NOT_STICKY }
        if (intent?.action == ACTION_SIMULATE) {
            // Developer hook: pretend the command was heard (used for testing without speaking)
            val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
            if (running) { bar.show("Listening…", true); main.postDelayed({ handleHeard(listOf(text)) }, 1200) }
            return START_STICKY
        }
        if (running) return START_STICKY
        running = true
        startForegroundCompat("Starting…")
        thread(name = "model-load") {
            try {
                val m = Model(prepareModel().absolutePath)
                main.post { if (!stopped) { model = m; listenForWake() } else m.close() }
            } catch (e: Exception) {
                main.post { toast("Speech model failed to load: ${e.message}"); shutdown() }
            }
        }
        return START_STICKY
    }

    // --- Wake word -----------------------------------------------------------------------

    private fun listenForWake() {
        val m = model ?: return
        setStatus("Say \"Hey Man\"")
        try {
            val rec = Recognizer(m, 16000f, "[\"$WAKE_PHRASE\", \"[unk]\"]")
            vosk = SpeechService(rec, 16000f).also { svc ->
                svc.startListening(object : VoskListener {
                    private var fired = false
                    private fun check(json: String, key: String) {
                        if (fired) return
                        if (JSONObject(json).optString(key).contains(WAKE_PHRASE)) {
                            fired = true
                            onWake()
                        }
                    }
                    override fun onPartialResult(h: String) = check(h, "partial")
                    override fun onResult(h: String) = check(h, "text")
                    override fun onFinalResult(h: String) {}
                    override fun onError(e: Exception) { toast("Mic error: ${e.message}"); main.postDelayed({ restartWake() }, 2000) }
                    override fun onTimeout() {}
                })
            }
        } catch (e: IOException) {
            toast("Could not start microphone: ${e.message}")
        }
    }

    private fun stopVosk() { vosk?.stop(); vosk?.shutdown(); vosk = null }
    private fun restartWake() { if (!stopped) { stopVosk(); listenForWake() } }

    private fun onWake() {
        stopVosk() // release the mic for the command recognizer
        // Short beep so you know it heard you
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80).startTone(ToneGenerator.TONE_PROP_BEEP, 120) }
        bar.show("Listening…", true)
        main.postDelayed({ listenForCommand() }, 250)
    }

    // --- Command -------------------------------------------------------------------------

    private fun listenForCommand() {
        if (stopped) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            bar.show("Speech recognition unavailable", false, 2500); restartWake(); return
        }
        setStatus("Listening…")
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    handleHeard(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty())
                }
                override fun onError(error: Int) {
                    bar.show("Didn't catch that", false, 1500); restartWake()
                }
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            })
        }
    }

    /** Tries every alternative the recognizer offered; the first one we understand wins. */
    private fun handleHeard(candidates: List<String>) {
        val cmd = candidates.map { CommandParser.parse(it, profile) }.firstOrNull { it !is Command.Unknown }
            ?: Command.Unknown(candidates.firstOrNull() ?: "")
        val msg = actions.run(cmd)
        android.util.Log.i("ApnaSiri", "heard=$candidates cmd=$cmd -> $msg")
        bar.show(msg, false, 2500); setStatus(msg)
        main.postDelayed({ restartWake() }, 1500)
    }

    // --- Model files ---------------------------------------------------------------------

    /** Copies the bundled model from assets to internal storage once. */
    private fun prepareModel(): File {
        val dest = File(filesDir, "model")
        val marker = File(filesDir, "model.ready")
        if (!marker.exists()) {
            dest.deleteRecursively()
            copyAsset("model", dest)
            marker.createNewFile()
        }
        return dest
    }

    private fun copyAsset(path: String, dest: File) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            assets.open(path).use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
        } else {
            dest.mkdirs()
            children.forEach { copyAsset("$path/$it", File(dest, it)) }
        }
    }

    // --- Notification / lifecycle --------------------------------------------------------

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Assistant", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, WakeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Apna Siri")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
    }

    private fun startForegroundCompat(text: String) {
        startForeground(NOTIF_ID, notification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    private fun setStatus(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_TEXT, text))
    }

    private fun toast(msg: String) = Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()

    private fun shutdown() {
        stopped = true; running = false
        bar.remove(); stopVosk(); recognizer?.destroy(); recognizer = null
        model?.close(); model = null
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_TEXT, "Stopped"))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { if (!stopped) shutdown(); super.onDestroy() }
}
