package com.kareso.jarvis.watch

internal enum class AssistantPhase {
    READY,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR,
    DISCONNECTED,
}

internal enum class AssistantPanel {
    HOME,
    REMINDER,
    RECENT,
}

internal data class ActivityEntry(
    val question: String,
    val answer: String,
    val isMock: Boolean,
)

internal data class AssistantUiState(
    val phase: AssistantPhase = AssistantPhase.DISCONNECTED,
    val answer: String = "Pair the Compadre phone companion to send a question to Gemini.",
    val latestQuestion: String = "",
    val partialTranscript: String = "",
    val phoneConnected: Boolean = false,
    val gatewayStatus: String? = null,
    val speechEnabled: Boolean = true,
    val activity: List<ActivityEntry> = emptyList(),
)
