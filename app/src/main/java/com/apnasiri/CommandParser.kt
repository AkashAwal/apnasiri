package com.apnasiri

enum class MediaAction { RESUME, PAUSE, NEXT, PREVIOUS }

sealed class Command {
    /** kind: "song" | "album" | "artist" | "playlist" | null (best match of any kind). */
    data class PlaySong(val query: String, val kind: String? = null, val artist: String? = null) : Command()
    data class Media(val action: MediaAction) : Command()
    data class Volume(val up: Boolean) : Command()
    data class OpenApp(val name: String) : Command()
    data class Call(val who: String) : Command()
    /** mode: Google Maps mode letter (d car, l two-wheeler, b bicycle, w walking), or null = ask. */
    data class Directions(val place: String, val mode: Char? = null) : Command()
    object AnswerCall : Command()
    object DeclineCall : Command()
    object SilenceCall : Command()
    /** "nothing", "never mind", "cancel": stop listening and do nothing. */
    object Cancel : Command()
    data class Unknown(val heard: String) : Command()
}

/**
 * Rule-based understanding, no AI. It forgives filler words ("can you please...", "I wanna..."),
 * many ways of saying the same thing, and small mishearings of the first word ("plae" -> "play").
 */
object CommandParser {
    private val leadFillers = Regex(
        "^(?:(?:hey|hi|hello|ok|okay|yo|man|so|well|um+|uh+|please|kindly|just|now|then|actually|and|also|" +
            "can you|could you|would you|will you|can u|could u|i want you to|i need you to|i would like you to|" +
            "i'd like you to|i want to|i wanna|i need to|i would like to|i'd like to|i'd love to|let's|lets|let me|" +
            "go ahead and|try to)\\s+)+"
    )
    private val tailFillers = Regex("(?:\\s+(?:please|for me|right now|now|thanks|thank you|ok|okay|man|buddy|dude))+$")

    // Words we already understand as a first word; anything else close to one of `repairable` gets corrected.
    private val repairable = listOf(
        "play", "pause", "resume", "continue", "next", "skip", "previous", "open", "launch", "call", "dial",
        "navigate", "directions", "answer", "reject", "decline", "silence", "volume", "stop", "drive"
    )
    private val knownFirstWords = repairable.toSet() + setOf(
        "make", "give", "place", "do", "show", "find", "get", "how", "where", "what", "go", "head", "bring", "guide",
        "reach", "walk", "ride", "turn", "raise", "lower", "increase", "decrease", "louder", "quieter", "softer",
        "back", "last", "forward", "listen", "hear", "put", "start", "switch", "run", "keep", "carry", "shuffle",
        "stream", "phone", "ring", "video", "not", "busy", "hang", "cut", "disconnect", "end", "drop", "ignore",
        "mute", "quiet", "shut", "nothing", "nevermind", "never", "cancel", "forget", "leave", "take", "tell", "lead", "travel", "queue", "bring", "navigation", "unpause",
        "accept", "receive", "pickup", "pick", "replay", "rewind", "prev", "halt", "hold", "chalao", "bajao",
        "kholo", "khol", "silent", "the", "a", "my", "some", "something"
    )

    private val modeTail = Regex(
        "\\s+(?:by|on|using|via|in|with)\\s+(?:a |an |my |the |your )?" +
            "(car|cab|taxi|bike|motorcycle|motorbike|scooter|scooty|moped|two wheeler|2 wheeler|four wheeler|" +
            "bicycle|cycle|foot|walking|walk)\\s*$"
    )

    private val cancel = Regex(
        "^(?:nothing(?: nothing| at all| really)?|never ?mind(?: it)?|cancel(?: that| it)?|forget it|leave it|it's nothing|my bad|sorry wrong|false alarm)$"
    )

    // --- incoming calls -------------------------------------------------------------------------
    private val answer = Regex(
        "^(?:(?:answer|accept|receive|pick up|pickup|pick|take|attend|yes pick up)(?: it| the| this| that)?(?: up)?(?: call| phone)?|" +
            "pick up the phone|yes|haan|ha)$"
    )
    private val decline = Regex(
        "^(?:(?:decline|reject|cut|disconnect|hang up|end|drop|ignore and reject)(?: it| the| this| that)?(?: call| phone)|" +
            "(?:decline|reject|cut|disconnect|hang up)(?: it)?|not now|i am busy|i'm busy|busy|no thanks)$"
    )
    private val silence = Regex(
        "^(?:(?:silence|silent|mute|quiet|ignore|shut up)(?: it| the| this| that)?(?: call| ringer| ringtone| phone| ring)?|" +
            "stop (?:the )?(?:ringing|ringtone|ringer)|turn off (?:the )?ringer)$"
    )

    // --- music controls -------------------------------------------------------------------------
    private val musicWord = "(?: the| this| my| that)?(?: music| song| track| playback| playing| spotify| audio)?"
    private val pause = Regex("^(?:pause|stop|halt|hold|shut)$musicWord$|^stop playing$musicWord$|^pause it$")
    private val resume = Regex("^(?:resume|continue|unpause|keep playing|carry on|start playing|play|play it|play again|start)$musicWord$")
    private val next = Regex(
        "^(?:(?:next|skip|forward)(?: the| this| to the)?(?: song| track| one)?|" +
            "(?:play|go to|change|switch to) (?:the )?next(?: song| track| one)?|change (?:the |this )?song)$"
    )
    private val previous = Regex(
        "^(?:(?:previous|prev|back|rewind|last)(?: song| track| one)?|" +
            "(?:play|go to) (?:the )?(?:previous|last)(?: song| track| one)?|go back|replay(?: this| the)?(?: song| track)?)$"
    )
    private val volumeUp = Regex("^(?:volume up|turn (?:it |the volume |the sound )?up|louder|(?:raise|increase|up) (?:the )?(?:volume|sound)|(?:more|increase) volume|volume increase|make it louder)$")
    private val volumeDown = Regex("^(?:volume down|turn (?:it |the volume |the sound )?down|quieter|softer|lower|(?:lower|decrease|reduce|down) (?:the )?(?:volume|sound)|(?:less|decrease|reduce) volume|volume decrease|make it quieter)$")

    // --- call someone ---------------------------------------------------------------------------
    private val call = Regex(
        "^(?:(?:make|give|place|do) (?:a |an )?(?:phone |voice |video )?call(?: up)?(?: to)?|call(?: up)?|dial|ring(?: up)?|phone|video call)\\s+(.+)$"
    )

    // --- directions -----------------------------------------------------------------------------
    private val nav = listOf(
        Regex("^(?:get |give |show |find |tell )?(?:me )?(?:the )?(?:directions?|route|way|path|navigation)(?: to| for| towards)\\s+(.+)$"),
        Regex("^(?:start |begin )?(?:navigat\\w*|guide me|guidance)(?: me)?(?: to| towards| for)?\\s+(.+)$"),
        Regex("^(?:take|bring|drive|ride|walk|lead|guide)(?: me)?(?: to| towards| over to)?\\s+(.+)$"),
        Regex("^(?:go|head|drive|ride|walk|travel|reach|get)(?: over)? (?:to|towards|at)\\s+(.+)$"),
        Regex("^how (?:do|can|should|would) (?:i|we) (?:get|go|reach|drive|walk|ride)(?: to| at)?\\s+(.+)$"),
        Regex("^how to (?:get to|go to|reach|get|drive to|walk to)\\s+(.+)$"),
        Regex("^(?:i )?(?:need|want|have) to (?:go|get|be|reach)(?: to| at)?\\s+(.+)$"),
        Regex("^where(?:'s| is) (?:the )?(?:way|route) to\\s+(.+)$"),
    )

    // --- open an app ----------------------------------------------------------------------------
    private val open = Regex("^(?:open|launch|start|run|kholo|khol|switch to|bring up|pull up)\\s+(?:the )?(?:my )?(.+?)(?:\\s+app(?:lication)?)?$")

    // --- play music -----------------------------------------------------------------------------
    private val play = Regex("^(?:play|put on|listen to|hear|stream|chalao|bajao|start playing|shuffle|queue)\\s+(.+)$")

    private fun tidy(raw: String): String =
        raw.lowercase().replace('’', '\'').replace(Regex("[^a-z0-9' ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun repair(text: String): String {
        val first = text.substringBefore(' ')
        if (first.length < 4 || first in knownFirstWords) return text
        val best = repairable.filter { it.length >= 4 }.minByOrNull { Text.editDistance(first, it) } ?: return text
        val limit = if (best.length >= 7) 2 else 1
        return if (Text.editDistance(first, best) <= limit) best + text.substring(first.length) else text
    }

    /** Maps spoken vehicle words to a Google Maps navigation mode. */
    fun vehicleMode(s: String): Char? = when {
        Regex("\\b(bicycle|cycle|cycling)\\b").containsMatchIn(s) -> 'b'
        Regex("\\b(two wheeler|2 wheeler|two wheelers|bike|motorcycle|motorbike|scooter|scooty|moped|ride|riding)\\b").containsMatchIn(s) -> 'l'
        Regex("\\b(car|cab|taxi|auto|drive|driving|four wheeler|4 wheeler|jeep|suv)\\b").containsMatchIn(s) -> 'd'
        Regex("\\b(walk|walking|foot|pedestrian)\\b").containsMatchIn(s) -> 'w'
        else -> null
    }

    fun parse(raw: String, profile: Profile? = null): Command {
        val heard = profile?.normalize(raw) ?: raw
        var text = tidy(heard)
        text = text.replace(leadFillers, "").replace(tailFillers, "").trim()
        text = repair(text)
        if (text.isEmpty()) return Command.Unknown(raw)

        if (cancel.matches(text)) return Command.Cancel
        if (answer.matches(text)) return Command.AnswerCall
        if (decline.matches(text)) return Command.DeclineCall
        if (silence.matches(text)) return Command.SilenceCall

        if (pause.matches(text)) return Command.Media(MediaAction.PAUSE)
        if (next.matches(text)) return Command.Media(MediaAction.NEXT)
        if (previous.matches(text)) return Command.Media(MediaAction.PREVIOUS)
        if (resume.matches(text)) return Command.Media(MediaAction.RESUME)
        if (volumeUp.matches(text)) return Command.Volume(true)
        if (volumeDown.matches(text)) return Command.Volume(false)

        call.find(text)?.let { m ->
            val who = m.groupValues[1].replace(Regex("\\s+on\\s+(?:his |her |their |the )?(?:phone|mobile|cell|number)$"), "").trim()
            if (who.isNotEmpty()) return Command.Call(who)
        }

        // Directions: a vehicle can come with the request ("... by car", "walk to ...").
        var navText = text
        var mode: Char? = null
        modeTail.find(navText)?.let { mode = vehicleMode(it.groupValues[1]); navText = navText.removeRange(it.range).trim() }
        for (p in nav) {
            val m = p.find(navText) ?: continue
            if (mode == null) {
                mode = when (navText.substringBefore(' ')) {
                    "drive" -> 'd'; "walk" -> 'w'; "ride" -> 'l'; else -> null
                }
            }
            val place = m.groupValues[1].trim()
            if (place.isNotEmpty()) return Command.Directions(place, mode)
        }

        open.find(text)?.let { return Command.OpenApp(it.groupValues[1].trim()) }

        play.find(text)?.let { m -> return parsePlay(m.groupValues[1]) }

        return Command.Unknown(raw)
    }

    /** "some songs by arijit singh" -> artist; "album dark side" -> album; "tum hi ho by arijit" -> song + artist. */
    private fun parsePlay(rest: String): Command {
        var q = rest.replace(Regex("\\s+(?:on|in|using|with|from)\\s+(?:spotify|youtube music|youtube|yt music)$"), "").trim()
        q = q.replace(Regex("^(?:me )?(?:(?:some|the|my|a|an|any)\\s+)+"), "").trim()
        if (q.isEmpty() || q == "something" || q == "music") return Command.Media(MediaAction.RESUME)

        Regex("^(?:something|songs?|music|tracks?|hits?|tunes?|numbers?)(?: by| from| of| for)\\s+(.+)$").find(q)
            ?.let { return Command.PlaySong(it.groupValues[1], "artist") }
        Regex("^(?:the )?(album|playlist|artist|singer|band|song|track)\\s+(.+)$").find(q)?.let {
            val kind = when (it.groupValues[1]) { "singer", "band" -> "artist"; "track" -> "song"; else -> it.groupValues[1] }
            return Command.PlaySong(it.groupValues[2], kind)
        }
        Regex("^(.+?)\\s+(album|playlist)$").find(q)?.let { return Command.PlaySong(it.groupValues[1], it.groupValues[2]) }
        Regex("^(.+?)\\s+(?:songs|music|hits|tracks|tunes)$").find(q)?.let { return Command.PlaySong(it.groupValues[1], "artist") }
        Regex("^(.+?)\\s+by\\s+(.+)$").find(q)?.let { return Command.PlaySong(it.groupValues[1], "song", it.groupValues[2]) }
        return Command.PlaySong(q)
    }
}

/** Understands short spoken answers to the assistant's questions. */
object Replies {
    enum class YesNo { YES, NO, UNSURE }

    private val yes = Regex("\\b(yes|yeah|yep|yup|yea|sure|ok|okay|correct|right|haan|ha|confirm|go ahead|do it|proceed|absolutely|definitely)\\b")
    private val no = Regex("\\b(no|nope|nah|nothing|cancel|stop|wrong|nahi|never mind|nevermind|don't|do not|negative)\\b")

    fun yesNo(candidates: List<String>): YesNo {
        for (c in candidates) {
            val t = c.lowercase()
            if (no.containsMatchIn(t)) return YesNo.NO
            if (yes.containsMatchIn(t)) return YesNo.YES
        }
        return YesNo.UNSURE
    }

    fun vehicle(candidates: List<String>): Char? = candidates.firstNotNullOfOrNull { CommandParser.vehicleMode(it.lowercase()) }

    fun cancelled(candidates: List<String>) = candidates.any { Regex("\\b(cancel|nothing|never mind|nevermind|stop|forget it)\\b").containsMatchIn(it.lowercase()) }
}
