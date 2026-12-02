package com.apnasiri

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.MediaStore
import android.view.KeyEvent

/** Music commands. With Spotify connected they really play; otherwise they fall back to what Android allows. Blocking. */
class Music(private val ctx: Context, private val profile: Profile) {

    private val spotify get() = profile.spotifyClientId.isNotBlank() && Spotify.isConnected(ctx)

    fun run(cmd: Command): String = when (cmd) {
        is Command.PlaySong -> play(cmd)
        is Command.Media -> media(cmd.action)
        is Command.Volume -> volume(cmd.up)
        else -> "Not a music command"
    }

    private fun play(cmd: Command.PlaySong): String {
        if (spotify) return Spotify.play(ctx, profile.spotifyClientId, cmd)
        // Not connected: ask a music app to search. Most apps only open their search box this way.
        val query = if (cmd.artist != null) "${cmd.query} ${cmd.artist}" else cmd.query
        fun playIntent() = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(SearchManager.QUERY, query)
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        }
        if (profile.musicApp.isNotBlank() && start(playIntent().setPackage(profile.musicApp))) return "Searching for $query. Connect Spotify in the app to play directly."
        if (start(playIntent())) return "Searching for $query"
        val yt = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}"))
        return if (start(yt)) "Searching YouTube for $query" else "No app to play music"
    }

    private fun media(action: MediaAction): String {
        if (spotify) Spotify.control(ctx, profile.spotifyClientId, action)?.let { return it }
        val code = when (action) {
            MediaAction.RESUME -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        val am = ctx.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return when (action) { MediaAction.RESUME -> "Resuming"; MediaAction.PAUSE -> "Paused"; MediaAction.NEXT -> "Next song"; MediaAction.PREVIOUS -> "Previous song" }
    }

    private fun volume(up: Boolean): String {
        val am = ctx.getSystemService(AudioManager::class.java)
        repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0) }
        return if (up) "Volume up" else "Volume down"
    }

    private fun start(intent: Intent): Boolean = try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }
}
