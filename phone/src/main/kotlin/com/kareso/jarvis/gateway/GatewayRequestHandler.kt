package com.kareso.jarvis.gateway

import android.content.Context
import com.google.firebase.FirebaseApp
import com.kareso.jarvis.gateway.memory.MemoryAssistant
import com.kareso.jarvis.gateway.memory.MemoryStore
import kotlinx.coroutines.CancellationException

/**
 * The one place that decides how a question is answered: memory commands, mock, quota pause,
 * setup checks, explicit Gemini opt-in, then Gemini with related memories as context.
 * Shared by the Wear OS Data Layer service and the Oraimo watch voice screen.
 */
internal object GatewayRequestHandler {
    const val MAX_QUESTION_LENGTH = 2_000
    const val QUOTA_MESSAGE =
        "Gemini free-tier quota may be unavailable or exhausted. Cloud requests are paused. Review the phone app and choose Resume before trying again."

    suspend fun createReply(context: Context, rawQuestion: String): GatewayReply {
        // "Hey compadre, who is …" -> "who is …"
        val question = CompadreCommands.stripWakeWord(rawQuestion)
        if (question.isBlank() && rawQuestion.isNotBlank()) {
            return GatewayReply("error", "I'm here. Say hey compadre and your question.")
        }
        if (question.isBlank()) {
            return GatewayReply("error", "Enter a question and try again.")
        }
        if (question.length > MAX_QUESTION_LENGTH) {
            return GatewayReply("error", "That message is too long. Keep it under 2,000 characters.")
        }

        val memory = MemoryStore.get(context)
        localReply(context, memory, CompadreCommands.parse(question))?.let { return it }

        val related = MemoryAssistant.related(memory, question)
        if (GatewaySettings.isMockModeEnabled(context)) {
            return GatewayReply(
                "mock",
                "Mock reply: the watch-to-phone connection works. No AI or cloud request was used. " +
                    MemoryAssistant.describeForMock(related),
            )
        }
        if (GatewaySettings.isQuotaPaused(context)) {
            return GatewayReply("quota", QUOTA_MESSAGE)
        }
        setupProblem(context)?.let { return GatewayReply("error", it) }
        if (!GatewaySettings.isGeminiEnabled(context)) {
            return GatewayReply(
                "error",
                "Gemini cloud is off. Check your free-tier limits in Google AI Studio, then enable Gemini in the Compadre phone app.",
            )
        }

        return try {
            val webSearch = GatewaySettings.isWebSearchEnabled(context)
            val prompt = MemoryAssistant.buildPrompt(question, related, webSearch)
            val answer = AssistantProviderFactory.create(context).answer(prompt, webSearch)
            memory.addExchange(question, answer)
            GatewayReply("gemini", answer)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (error.isQuotaFailure()) {
                GatewaySettings.pauseForQuota(context)
                GatewayReply("quota", QUOTA_MESSAGE)
            } else {
                // Include Google's reason (HTTP status and message; never the key) so problems can be fixed.
                val reason = generateSequence(error as Throwable) { it.cause }
                    .mapNotNull { it.message?.takeIf(String::isNotBlank) }
                    .firstOrNull()
                    ?.take(200)
                    ?: error.javaClass.simpleName
                GatewayReply(
                    "error",
                    "Gemini could not answer: $reason. Check the internet connection, your API key, and model access.",
                )
            }
        }
    }

    /** Commands answered on the phone with no cloud request. Null means "ask Gemini". */
    private fun localReply(context: Context, memory: MemoryStore, command: CompadreCommands.Local?): GatewayReply? {
        val text = when (command) {
            null -> return null
            is CompadreCommands.Local.Remember -> {
                memory.addNote(command.note)
                "Got it. I'll remember: ${command.note}"
            }
            CompadreCommands.Local.ForgetLast ->
                memory.forgetLastNote()?.let { "Forgotten: $it" } ?: "There's no saved note to forget."
            CompadreCommands.Local.ListNotes -> {
                val notes = memory.recentNotes(5)
                if (notes.isEmpty()) "I don't have any notes yet. Say remember, then what to save."
                else "Your latest notes: " + notes.joinToString("; ") { it.text }
            }
            CompadreCommands.Local.Time ->
                "It's " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date()) + "."
            CompadreCommands.Local.Date ->
                "Today is " + java.text.SimpleDateFormat("EEEE, d MMMM yyyy", java.util.Locale.getDefault()).format(java.util.Date()) + "."
            CompadreCommands.Local.StopListening -> {
                com.kareso.jarvis.gateway.wake.WakeWordService.stop(context)
                "Okay, I've stopped listening for hey compadre. Turn it back on in the Compadre app."
            }
            CompadreCommands.Local.Help -> CompadreCommands.spokenHelp()
        }
        return GatewayReply("local", text)
    }

    fun gatewayStatus(context: Context): String =
        when {
            GatewaySettings.isMockModeEnabled(context) -> "mock"
            GatewaySettings.isQuotaPaused(context) -> "quota_paused"
            setupProblem(context) != null -> "setup_required"
            !GatewaySettings.isGeminiEnabled(context) -> "cloud_disabled"
            else -> "ready"
        }

    /** Null when the configured provider is set up, otherwise what's missing. */
    fun setupProblem(context: Context): String? =
        when (AiConfiguration.PROVIDER) {
            AiConfiguration.GEMINI_API_KEY ->
                if (GeminiKeyStore.hasKey(context)) null
                else "No Gemini API key yet. Create a free key in Google AI Studio and paste it into the Compadre phone app."
            else ->
                if (FirebaseApp.getApps(context).isNotEmpty()) null
                else "Firebase is not configured. Add the companion app to Firebase and install google-services.json."
        }

    private fun Throwable.isQuotaFailure(): Boolean {
        var current: Throwable? = this
        while (current != null) {
            val details = current.message.orEmpty().lowercase()
            if (
                "quota" in details ||
                "resource_exhausted" in details ||
                "429" in details ||
                "free-tier" in details ||
                "free tier" in details ||
                "billing account" in details
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }
}
