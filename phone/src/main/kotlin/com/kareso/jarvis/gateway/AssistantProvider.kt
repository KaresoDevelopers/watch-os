package com.kareso.jarvis.gateway

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal interface AssistantProvider {
    /** [webSearch]: let the model look things up with Google Search, where the provider supports it. */
    suspend fun answer(question: String, webSearch: Boolean = false): String
}

internal object AssistantProviderFactory {
    fun create(context: Context): AssistantProvider =
        when (AiConfiguration.PROVIDER) {
            AiConfiguration.GEMINI_API_KEY -> GeminiApiKeyProvider(
                GeminiKeyStore.load(context) ?: throw IllegalStateException("No Gemini API key saved"),
            )
            AiConfiguration.FIREBASE_AI_LOGIC -> FirebaseGeminiProvider()
            else -> throw IllegalStateException("Unsupported assistant provider")
        }
}

private class FirebaseGeminiProvider : AssistantProvider {
    override suspend fun answer(question: String, webSearch: Boolean): String {
        val model = Firebase.ai(backend = GenerativeBackend.googleAI())
            .generativeModel(AiConfiguration.MODEL_NAME)
        val text = model.generateContent(question).text?.trim()
        return text?.takeIf(String::isNotEmpty)
            ?: throw IllegalStateException("Gemini returned an empty response")
    }
}

/**
 * Gemini Developer API with the user's own key (created in Google AI Studio and pasted into the
 * phone app). The key travels only in the x-goog-api-key header over HTTPS to Google.
 */
private class GeminiApiKeyProvider(private val apiKey: String) : AssistantProvider {
    override suspend fun answer(question: String, webSearch: Boolean): String = withContext(Dispatchers.IO) {
        if (!webSearch) return@withContext request(question, search = false)
        try {
            request(question, search = true)
        } catch (error: GeminiHttpException) {
            // Some models or keys don't allow the search tool (HTTP 400/403): answer without it.
            if (error.code == 400 || error.code == 403) request(question, search = false) else throw error
        }
    }

    private fun request(question: String, search: Boolean): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${AiConfiguration.MODEL_NAME}:generateContent")
        val body = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", question))),
            ),
        )
        if (search) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 60_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                // Status + Google's error text only; the key is never included.
                val message = runCatching { JSONObject(response).getJSONObject("error").optString("message") }.getOrNull()
                throw GeminiHttpException(code, "Gemini HTTP $code: ${message.orEmpty().take(300)}")
            }
            val parts = JSONObject(response)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
            val text = buildString {
                for (i in 0 until (parts?.length() ?: 0)) append(parts!!.optJSONObject(i)?.optString("text").orEmpty())
            }.trim()
            return text.ifEmpty { throw IllegalStateException("Gemini returned an empty response") }
        } finally {
            conn.disconnect()
        }
    }
}

private class GeminiHttpException(val code: Int, message: String) : IOException(message)
