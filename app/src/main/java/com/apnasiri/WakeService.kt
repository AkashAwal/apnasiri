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
import android.util.Log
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
 * Foreground service. Listens offline for "hey man" (Vosk, restricted to that phrase), then hears the command with
 * Android's speech recognizer. Short questions (confirm the place, pick a vehicle) are spoken aloud.
 */
class WakeService : Service() {
    companion object {
        const val ACTION_STOP = "com.apnasiri.STOP"
        const val ACTION_STATUS = "com.apnasiri.STATUS"
        const val ACTION_SIMULATE = "com.apnasiri.SIMULATE"
        const val EXTRA_TEXT = "text"
        const val EXTRA_REPLIES = "replies"
        private const val CHANNEL = "wake"
        private const val NOTIF_ID = 1
        private const val TAG = "ApnaSiri"
        @Volatile var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var vosk: SpeechService? = null
    private var recognizer: SpeechRecognizer? = null
    private lateinit var profile: Profile
    private lateinit var actions: Actions
    private lateinit var music: Music

    /** Re-reads your settings (including a Spotify client ID saved in the app) so changes apply without restarting. */
    private fun refreshProfile() {
        profile = Profile.load(this); actions = Actions(this, profile); music = Music(this, profile)
    }

    override fun onCreate() { super.onCreate(); refreshProfile() }
    private val bar by lazy { ListeningBar(this).also { it.onDismiss = { cancelSession() } } }
    private val speaker by lazy { Speaker(this) }
    private var stopped = false
    private var epoch = 0 // bumped on every cancel so late callbacks from the cancelled conversation are ignored
    private val scripted = ArrayDeque<String>() // test hook: pre-recorded answers instead of listening

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { shutdown(); return START_NOT_STICKY }
        if (intent?.action == ACTION_SIMULATE) {
            // Developer hook: pretend a command was heard (and optionally answers to follow-up questions).
            val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
            scripted.clear()
            intent.getStringExtra(EXTRA_REPLIES)?.split("|")?.filter { it.isNotBlank() }?.let { scripted.addAll(it) }
            if (running) { bar.show("Listening…", true); main.postDelayed({ handleHeard(listOf(text)) }, 1200) }
            return START_STICKY
        }
        if (running) return START_STICKY
        running = true
        startForegroundCompat("Starting…")
        speaker // start the text-to-speech engine now so the first reply isn't delayed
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
            val rec = Recognizer(m, 16000f, "[\"hey man\", \"[unk]\"]").also { it.setWords(true) }
            vosk = SpeechService(rec, 16000f).also { svc ->
                svc.startListening(object : VoskListener {
                    private var fired = false
                    override fun onPartialResult(h: String) {}
                    override fun onResult(h: String) {
                        if (fired || !isWakeWord(h)) return
                        fired = true
                        onWake()
                    }
                    override fun onFinalResult(h: String) {}
                    override fun onError(e: Exception) { toast("Mic error: ${e.message}"); stopVosk(); main.postDelayed({ restartWake() }, 2000) }
                    override fun onTimeout() {}
                })
            }
        } catch (e: IOException) {
            toast("Could not start microphone: ${e.message}")
        }
    }

    /**
     * Strict check so TV, videos and other people don't wake it:
     *  - the whole utterance must be exactly "hey man" (the same words inside a sentence are ignored),
     *  - it must be short, and both words must be recognised with enough confidence
     *    (higher bar while something is playing audio).
     */
    private fun isWakeWord(json: String): Boolean {
        val j = try { JSONObject(json) } catch (e: Exception) { return false }
        val text = j.optString("text").trim()
        if (text.isEmpty()) return false
        val words = j.optJSONArray("result")
        var minConf = 1.0
        var span = 0.0
        if (words != null && words.length() > 0) {
            for (i in 0 until words.length()) minConf = minOf(minConf, words.getJSONObject(i).optDouble("conf", 1.0))
            span = words.getJSONObject(words.length() - 1).optDouble("end") - words.getJSONObject(0).optDouble("start")
        }
        val playing = getSystemService(AudioManager::class.java).isMusicActive
        val need = if (playing) profile.wakeConfidence + 0.2 else profile.wakeConfidence
        val ok = text == "hey man" && minConf >= need && span <= 1.8
        if (text.contains("hey man")) Log.i(TAG, "wake candidate text='$text' conf=$minConf span=$span playing=$playing need=$need -> $ok")
        return ok
    }

    private fun stopVosk() { vosk?.stop(); vosk?.shutdown(); vosk = null }
    private fun restartWake() { if (!stopped && vosk == null) listenForWake() }

    /** You tapped the screen (or said "nothing"): drop whatever is happening and go back to waiting for "Hey Man". */
    private fun cancelSession() {
        epoch++
        Log.i(TAG, "cancelled")
        scripted.clear(); speaker.stop()
        recognizer?.destroy(); recognizer = null
        bar.remove(); setStatus("Say \"Hey Man\"")
        restartWake()
    }

    private fun onWake() {
        stopVosk() // release the mic for the command recognizer
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80).startTone(ToneGenerator.TONE_PROP_BEEP, 120) }
        listen(null) { handleHeard(it) }
    }

    // --- Listening and speaking helpers --------------------------------------------------

    /** Optionally asks [prompt] aloud, then listens once. [onResult] gets the recognizer's alternatives (empty = heard nothing). */
    private fun listen(prompt: String?, onResult: (List<String>) -> Unit) {
        if (stopped) return
        val e = epoch
        val cb: (List<String>) -> Unit = { r -> if (e == epoch) onResult(r) }
        if (prompt != null) Log.i(TAG, "ask: $prompt")
        bar.show(prompt ?: "Listening…", prompt == null)
        val go = {
            bar.show("Listening…", true)
            val scriptedReply = scripted.removeFirstOrNull()
            if (scriptedReply != null) main.postDelayed({ cb(listOf(scriptedReply)) }, 600)
            else main.postDelayed({ if (e == epoch) startRecognizer(cb) }, 250)
        }
        if (prompt != null) speaker.say(prompt) { if (e == epoch) go() } else go()
    }

    private fun startRecognizer(onResult: (List<String>) -> Unit) {
        if (stopped) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { finish("Speech recognition unavailable"); return }
        setStatus("Listening…")
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    onResult(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty())
                }
                override fun onError(error: Int) { onResult(emptyList()) }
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

    /** Shows the result, says it aloud (if enabled), and goes back to waiting for "Hey Man". */
    private fun finish(msg: String, speak: Boolean = true) {
        Log.i(TAG, "result: $msg")
        bar.show(msg, false, 3000); setStatus(msg)
        if (speak && profile.speakResults) speaker.say(msg) { main.postDelayed({ restartWake() }, 300) }
        else main.postDelayed({ restartWake() }, 1500)
    }

    private fun background(block: () -> String) {
        val e = epoch
        thread {
            val msg = try { block() } catch (ex: Exception) { Log.e(TAG, "action failed", ex); "Something went wrong" }
            main.post { if (e == epoch) finish(msg) }
        }
    }

    private fun askYesNo(prompt: String, onYes: () -> Unit, onNo: () -> Unit, tries: Int = 0) {
        listen(prompt) { c ->
            when (Replies.yesNo(c)) {
                Replies.YesNo.YES -> onYes()
                Replies.YesNo.NO -> onNo()
                Replies.YesNo.UNSURE -> if (tries < 1) askYesNo("Sorry, yes or no?", onYes, onNo, tries + 1) else finish("Cancelled")
            }
        }
    }

    // --- Understanding what was said -----------------------------------------------------

    private fun handleHeard(heard: List<String>, retried: Boolean = false) {
        refreshProfile()
        val parsed = heard.map { CommandParser.parse(it, profile) }
        val cmd = parsed.firstOrNull { it !is Command.Unknown } ?: Command.Unknown(heard.firstOrNull().orEmpty())
        Log.i(TAG, "heard=$heard cmd=$cmd")
        when (cmd) {
            Command.Cancel -> finish("Okay", speak = false)
            is Command.Directions -> navFlow(parsed.filterIsInstance<Command.Directions>(), 0)
            is Command.Call -> callFlow(cmd)
            is Command.PlaySong, is Command.Media, is Command.Volume -> background { music.run(cmd) }
            is Command.Unknown -> when {
                cmd.heard.isBlank() -> finish("I didn't hear anything", speak = false)
                !retried -> listen("Sorry, say that again?") { handleHeard(it, true) }
                else -> finish("Sorry, I didn't understand")
            }
            else -> { val msg = actions.run(cmd); finish(msg) }
        }
    }

    // --- Directions: confirm the place, ask the vehicle, then go ---------------------------

    private fun navFlow(options: List<Command.Directions>, attempt: Int) {
        val names = options.map { it.place }.distinct()
        val said = options.firstNotNullOfOrNull { it.mode }
        val saved = names.firstNotNullOfOrNull { n -> profile.places[n.trim().lowercase()]?.let { n to it } }
        if (saved != null) { // a place you defined yourself needs no confirmation
            chooseVehicle(said) { mode -> finish(actions.navigate(null, null, saved.second, mode, saved.first)) }
            return
        }
        bar.show("Finding ${names.first()}…", true)
        val e = epoch
        thread {
            val place = Places.find(this, names)
            main.post {
                if (e != epoch) return@post
                if (place == null) {
                    askYesNo("I couldn't find ${names.first()} on the map. Navigate there anyway?",
                        onYes = { chooseVehicle(said) { m -> finish(actions.navigate(null, null, names.first(), m, names.first())) } },
                        onNo = { askPlaceAgain(attempt) })
                } else {
                    askYesNo("Navigate to ${place.spoken}?",
                        onYes = { chooseVehicle(said) { m -> finish(actions.navigate(place.lat, place.lng, place.spoken, m, place.spoken)) } },
                        onNo = { askPlaceAgain(attempt) })
                }
            }
        }
    }

    private fun askPlaceAgain(attempt: Int) {
        if (attempt >= 1) { finish("Okay, cancelled"); return }
        listen("Okay, which place?") { heard ->
            if (heard.isEmpty() || Replies.cancelled(heard)) finish("Cancelled")
            else navFlow(heard.map { h ->
                CommandParser.parse(h, profile).let { c -> if (c is Command.Directions) c else Command.Directions(h.trim()) }
            }, attempt + 1)
        }
    }

    private fun chooseVehicle(said: Char?, tries: Int = 0, then: (Char) -> Unit) {
        if (said != null) { then(said); return }
        listen("Car, two-wheeler, bicycle, or walking?") { heard ->
            val mode = Replies.vehicle(heard)
            when {
                mode != null -> then(mode)
                Replies.cancelled(heard) -> finish("Cancelled")
                tries < 1 -> chooseVehicle(null, tries + 1, then)
                else -> finish("Cancelled")
            }
        }
    }

    // --- Calling someone: double-check when the name wasn't an exact match ------------------

    private fun callFlow(cmd: Command.Call) {
        bar.show("Looking for ${cmd.who}…", true)
        val e = epoch
        thread {
            val target = actions.callTarget(cmd.who)
            main.post {
                if (e != epoch) return@post
                when (target) {
                    is CallTarget.Problem -> finish(target.msg)
                    is CallTarget.Dial ->
                        if (!target.confirm) finish(actions.placeCall(target))
                        else askYesNo("Call ${target.label}?", onYes = { finish(actions.placeCall(target)) }, onNo = { finish("Cancelled") })
                }
            }
        }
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
        speaker.shutdown()
        model?.close(); model = null
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_TEXT, "Stopped"))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { if (!stopped) shutdown(); super.onDestroy() }
}
