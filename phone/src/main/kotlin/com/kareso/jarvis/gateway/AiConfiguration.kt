package com.kareso.jarvis.gateway

internal object AiConfiguration {
    const val FIREBASE_AI_LOGIC = "firebase-ai-logic"
    const val GEMINI_API_KEY = "gemini-api-key"

    /** Gemini Developer API with the user's own AI Studio key, stored encrypted on the phone. */
    const val PROVIDER = GEMINI_API_KEY
    const val MODEL_NAME = "gemini-4-hydrogen"
}
