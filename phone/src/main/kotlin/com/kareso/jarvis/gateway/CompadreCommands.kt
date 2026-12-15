package com.kareso.jarvis.gateway

/**
 * Everything Compadre understands, in one place: the phone app's "What you can say" list and
 * "what can you do?" both come from [HELP]. Commands here are handled on the phone with no cloud
 * request; anything else is a question for Gemini.
 */
internal object CompadreCommands {
    data class Help(val say: String, val does: String)

    val HELP = listOf(
        Help("Hey compadre / Hola compadre / Oye compadre", "Wakes Compadre (phone listening). You can keep talking: \"Hey compadre, who is …?\""),
        Help("Find phone button on the watch", "Starts Compadre from the watch and listens through the watch mic."),
        Help("Who is … / What is … / any question", "Asked to Gemini, which can search the web. Answer on the watch screen, spoken, and saved on the phone."),
        Help("Remember … (e.g. \"remember the gate code is 4417\")", "Saves a note on the phone. Ask about it later."),
        Help("What do you remember? / List my notes", "Reads back your latest notes."),
        Help("Forget that / Forget the last note", "Deletes the last saved note."),
        Help("What time is it? / What's the date?", "Answered on the phone instantly."),
        Help("Stop listening", "Turns off \"hey compadre\" listening until you turn it on in the app."),
        Help("What can you do? / Help", "Lists these commands."),
    )

    sealed interface Local {
        data class Remember(val note: String) : Local
        data object ForgetLast : Local
        data object ListNotes : Local
        data object Time : Local
        data object Date : Local
        data object StopListening : Local
        data object Help : Local
    }

    private val wakePrefix = Regex(
        "^\\s*(?:(?:hey|hola|oye|ok|okay|hi)[\\s,]+)?compadre\\b[\\s,.!?:-]*",
        RegexOption.IGNORE_CASE,
    )

    /** Drops a leading "hey compadre" the recogniser may have caught along with the question. */
    fun stripWakeWord(text: String): String = text.replaceFirst(wakePrefix, "").trim()

    private fun rx(pattern: String) = Regex("^(?:please\\s+)?$pattern[.!?]*$", RegexOption.IGNORE_CASE)

    private val remember = rx("(?:remember|note|take a note|make a note)(?:\\s+that)?[:,]?\\s+(.+?)")
    private val forget = rx("(?:forget|delete|remove)\\s+(?:that|it|the last (?:note|memory|thing)|my last note)")
    private val listNotes = rx("(?:what do you remember|what have you remembered|(?:list|read|show)(?: me)? my notes|what are my notes)")
    private val time = rx("(?:what(?:'s| is) the time|what time is it|tell me the time)(?: now)?")
    private val date = rx("(?:what(?:'s| is) (?:the date|today(?:'s date)?)|what day is (?:it|today))(?: today)?")
    private val stop = rx("(?:stop listening|go to sleep|stop wake word)")
    private val help = rx("(?:help|what can you do|what can i say|commands|list (?:the )?commands)")

    fun parse(text: String): Local? {
        val q = text.trim()
        return when {
            forget.matches(q) -> Local.ForgetLast
            listNotes.matches(q) -> Local.ListNotes
            time.matches(q) -> Local.Time
            date.matches(q) -> Local.Date
            stop.matches(q) -> Local.StopListening
            help.matches(q) -> Local.Help
            else -> remember.matchEntire(q)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let(Local::Remember)
        }
    }

    fun spokenHelp(): String =
        "You can say: hey compadre and a question, remember something, what do you remember, forget that, " +
            "what time is it, stop listening, or press Find phone on the watch."
}
