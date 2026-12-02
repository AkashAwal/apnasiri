package com.apnasiri

sealed class Command {
    /** kind: "song" | "album" | "artist" | "playlist" | null (let the music app decide) */
    data class PlaySong(val query: String, val kind: String? = null) : Command()
    data class OpenApp(val name: String) : Command()
    data class Call(val who: String) : Command()
    data class Directions(val place: String) : Command()
    object AnswerCall : Command()
    object DeclineCall : Command()
    object SilenceCall : Command()
    data class Unknown(val heard: String) : Command()
}

/** Rule-based intent parsing. No AI: add new phrasings by adding regexes below. */
object CommandParser {
    // Incoming-call commands (checked first so "reject call" is never read as "call <someone>")
    private val answer = Regex("^(?:please )?(?:answer|pick up|pickup|accept|receive|take)(?: the| this)?(?: call| phone)?$")
    private val decline = Regex("^(?:please )?(?:decline|reject|cut|hang up|end|disconnect|drop)(?: the| this)?(?: call| phone)?$")
    private val silence = Regex("^(?:please )?(?:silence|silent|mute|quiet|ignore|shut up)(?: the| this)?(?: call| ringer| ringtone| phone)?$")

    private val call = Regex("^(?:please )?(?:call|dial|phone|ring)\\s+(.+)$")
    private val play = Regex(
        "^(?:please )?(?:play|put on|chalao|bajao)\\s+(?:the\\s+)?(?:(song|album|artist|playlist)\\s+)?(.+?)(?:\\s+(?:song|music|gana))?$"
    )
    private val open = Regex("^(?:please )?(?:open|launch|start|kholo|khol)\\s+(.+)$")
    private val directions = Regex(
        "^(?:please )?(?:(?:get |give me )?(?:directions?|route) to|navigate to|take me to|drive to|go to|le chalo)\\s+(.+)$"
    )

    fun parse(raw: String, profile: Profile? = null): Command {
        val heard = profile?.normalize(raw) ?: raw
        val text = heard.trim().lowercase().replace(Regex("[.,!?]"), "")
        if (answer.matches(text)) return Command.AnswerCall
        if (decline.matches(text)) return Command.DeclineCall
        if (silence.matches(text)) return Command.SilenceCall
        call.find(text)?.let { return Command.Call(it.groupValues[1]) }
        directions.find(text)?.let { return Command.Directions(it.groupValues[1]) }
        open.find(text)?.let { return Command.OpenApp(it.groupValues[1]) }
        play.find(text)?.let { m ->
            val kind = m.groupValues[1].ifBlank { null }
            return Command.PlaySong(m.groupValues[2], kind)
        }
        return Command.Unknown(raw)
    }
}
