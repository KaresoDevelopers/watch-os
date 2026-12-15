package com.kareso.jarvis.watch

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.MaterialTheme
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

class MainActivity : androidx.activity.ComponentActivity() {
    private var uiState by mutableStateOf(AssistantUiState())
    private var speechRecognizer: SpeechRecognizer? = null
    private var isReplyReceiverRegistered = false
    private var pendingRequestId: String? = null
    private var timeoutRunnable: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var textToSpeech: TextToSpeech? = null
    private var textToSpeechReady = false

    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startListening()
            } else {
                showError("Microphone permission is needed only for press-to-talk.")
            }
        }

    private val replyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val payload = intent.getStringExtra(WatchReplyService.EXTRA_REPLY)
                ?: return showError("The phone returned an empty reply.")
            handleReply(payload)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        textToSpeech = TextToSpeech(this) { result ->
            textToSpeechReady = result == TextToSpeech.SUCCESS
            if (textToSpeechReady) textToSpeech?.language = Locale.getDefault()
        }
        textToSpeech?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                runOnUiThread {
                    if (uiState.phase != AssistantPhase.ERROR) {
                        uiState = uiState.copy(phase = AssistantPhase.SPEAKING)
                    }
                }
            }

            override fun onDone(utteranceId: String?) {
                runOnUiThread {
                    if (uiState.phase == AssistantPhase.SPEAKING) {
                        uiState = uiState.copy(phase = readyPhase())
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                runOnUiThread {
                    if (uiState.phase == AssistantPhase.SPEAKING) {
                        uiState = uiState.copy(phase = readyPhase())
                    }
                }
            }
        })

        setContent {
            MaterialTheme {
                JarvisScreen(
                    state = uiState,
                    onTalk = ::onTalkPressed,
                    onSubmitQuestion = ::submitQuestion,
                    onClearActivity = {
                        uiState = uiState.copy(activity = emptyList())
                    },
                    onToggleSpeech = {
                        uiState = uiState.copy(speechEnabled = !uiState.speechEnabled)
                        if (!uiState.speechEnabled) textToSpeech?.stop()
                    },
                )
            }
        }
        refreshPhoneConnection()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(WatchReplyService.ACTION_REPLY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(replyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(replyReceiver, filter)
        }
        isReplyReceiverRegistered = true
        refreshPhoneConnection()
    }

    override fun onStop() {
        if (isReplyReceiverRegistered) {
            unregisterReceiver(replyReceiver)
            isReplyReceiverRegistered = false
        }
        super.onStop()
    }

    override fun onPause() {
        if (uiState.phase == AssistantPhase.LISTENING) {
            releaseSpeechRecognizer(cancel = true)
            uiState = uiState.copy(phase = readyPhase(), partialTranscript = "")
        }
        super.onPause()
    }

    override fun onDestroy() {
        timeoutRunnable?.let(mainHandler::removeCallbacks)
        releaseSpeechRecognizer(cancel = true)
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        super.onDestroy()
    }

    private fun onTalkPressed() {
        if (uiState.phase == AssistantPhase.LISTENING) {
            speechRecognizer?.stopListening()
            uiState = uiState.copy(phase = AssistantPhase.THINKING)
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startListening()
        } else {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showError("Speech recognition is not available on this watch.")
            return
        }

        try {
            releaseSpeechRecognizer(cancel = true)
            uiState = uiState.copy(
                phase = AssistantPhase.LISTENING,
                answer = "Listening now. Tap the microphone button to stop.",
                partialTranscript = "",
            )
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        uiState = uiState.copy(phase = AssistantPhase.LISTENING)
                    }

                    override fun onBeginningOfSpeech() {
                        uiState = uiState.copy(phase = AssistantPhase.LISTENING)
                    }

                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() {
                        uiState = uiState.copy(phase = AssistantPhase.THINKING)
                    }

                    override fun onError(error: Int) {
                        releaseSpeechRecognizer(cancel = false)
                        showError(speechErrorMessage(error))
                    }

                    override fun onResults(results: Bundle?) {
                        val recognized = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                        releaseSpeechRecognizer(cancel = false)
                        if (recognized.isNullOrEmpty()) {
                            showError("I didn't catch that. Tap to try again.")
                        } else {
                            submitQuestion(recognized)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            .orEmpty()
                        uiState = uiState.copy(partialTranscript = partial)
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })
                startListening(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                        )
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
                )
            }
        } catch (error: SecurityException) {
            releaseSpeechRecognizer(cancel = true)
            showError("The speech service could not access the microphone.")
        } catch (error: IllegalStateException) {
            releaseSpeechRecognizer(cancel = true)
            showError("Speech recognition could not start. Try again.")
        }
    }

    private fun submitQuestion(question: String) {
        val cleanQuestion = question.trim()
        if (cleanQuestion.isEmpty()) return
        if (cleanQuestion.length > MAX_QUESTION_LENGTH) {
            showError("Keep questions under 2,000 characters.")
            return
        }
        if (!uiState.phoneConnected) {
            uiState = uiState.copy(
                phase = AssistantPhase.DISCONNECTED,
                answer = "Phone not connected. Open the Compadre companion and connect a Wear OS phone.",
            )
            return
        }

        timeoutRunnable?.let(mainHandler::removeCallbacks)
        val requestId = UUID.randomUUID().toString()
        pendingRequestId = requestId
        uiState = uiState.copy(
            phase = AssistantPhase.THINKING,
            latestQuestion = cleanQuestion,
            partialTranscript = "",
            answer = "Sending to your phone, then Gemini…",
        )

        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (pendingRequestId != requestId) return@addOnSuccessListener
                val phone = nodes.firstOrNull()
                if (phone == null) {
                    uiState = uiState.copy(
                        phoneConnected = false,
                        phase = AssistantPhase.DISCONNECTED,
                        answer = "Phone not connected. Cloud answers are unavailable.",
                    )
                    pendingRequestId = null
                    return@addOnSuccessListener
                }
                Wearable.getMessageClient(this)
                    .sendMessage(phone.id, ASK_PATH, cleanQuestion.toByteArray(Charsets.UTF_8))
                    .addOnSuccessListener {
                        if (pendingRequestId == requestId) {
                            val timeout = Runnable {
                                if (pendingRequestId == requestId) {
                                    pendingRequestId = null
                                    showError("No reply from the phone. Check its connection and Firebase setup.")
                                }
                            }
                            timeoutRunnable = timeout
                            mainHandler.postDelayed(timeout, RESPONSE_TIMEOUT_MS)
                        }
                    }
                    .addOnFailureListener {
                        if (pendingRequestId == requestId) {
                            pendingRequestId = null
                            showError("Couldn't send to the phone. Check the Wear OS connection.")
                        }
                    }
            }
            .addOnFailureListener {
                if (pendingRequestId == requestId) {
                    pendingRequestId = null
                    uiState = uiState.copy(
                        phase = AssistantPhase.DISCONNECTED,
                        answer = "Couldn't check the phone connection. Try again.",
                    )
                }
            }
    }

    private fun handleReply(payload: String) {
        val reply = try {
            JSONObject(payload)
        } catch (error: org.json.JSONException) {
            showError("The phone returned a reply in an unreadable format.")
            return
        }
        val kind = reply.optString("kind", "error")
        val text = reply.optString("text").trim()
        if (text.isEmpty()) {
            showError("The phone returned an empty reply.")
            return
        }
        if (kind == "status") {
            uiState = uiState.copy(gatewayStatus = text)
            return
        }
        timeoutRunnable?.let(mainHandler::removeCallbacks)
        timeoutRunnable = null
        pendingRequestId = null
        if (kind == "error" || kind == "quota") {
            showError(text)
            return
        }

        val isMock = kind == "mock"
        val visibleText = if (isMock) "MOCK REPLY — NOT GEMINI\n$text" else text
        val entry = ActivityEntry(uiState.latestQuestion, text, isMock)
        uiState = uiState.copy(
            phase = readyPhase(),
            answer = visibleText,
            activity = (listOf(entry) + uiState.activity).take(MAX_ACTIVITY_ITEMS),
        )
        if (uiState.speechEnabled && textToSpeechReady) {
            textToSpeech?.speak(
                if (isMock) "Mock reply. $text" else text,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "jarvis-reply",
            )
        }
    }

    private fun refreshPhoneConnection() {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                val isConnected = nodes.isNotEmpty()
                uiState = uiState.copy(
                    phoneConnected = isConnected,
                    phase = when {
                        uiState.phase in setOf(
                            AssistantPhase.LISTENING,
                            AssistantPhase.THINKING,
                            AssistantPhase.SPEAKING,
                            AssistantPhase.ERROR,
                        ) -> uiState.phase
                        isConnected -> AssistantPhase.READY
                        else -> AssistantPhase.DISCONNECTED
                    },
                )
                nodes.firstOrNull()?.let { phone ->
                    Wearable.getMessageClient(this)
                        .sendMessage(phone.id, STATUS_PATH, ByteArray(0))
                        .addOnFailureListener {
                            uiState = uiState.copy(gatewayStatus = null)
                        }
                }
            }
            .addOnFailureListener {
                uiState = uiState.copy(
                    phoneConnected = false,
                    phase = AssistantPhase.DISCONNECTED,
                )
            }
    }

    private fun readyPhase() =
        if (uiState.phoneConnected) AssistantPhase.READY else AssistantPhase.DISCONNECTED

    private fun showError(message: String) {
        uiState = uiState.copy(phase = AssistantPhase.ERROR, answer = message)
    }

    private fun speechErrorMessage(error: Int): String =
        when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Microphone audio failed. Try again."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission was denied."
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            -> "Speech recognition needs a network connection or an available speech service."
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            -> "I didn't catch that. Tap to try again."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognition is busy. Try again in a moment."
            else -> "Speech recognition failed. Check the speech service and try again."
        }

    private fun releaseSpeechRecognizer(cancel: Boolean) {
        speechRecognizer?.let { recognizer ->
            if (cancel) recognizer.cancel()
            recognizer.destroy()
        }
        speechRecognizer = null
    }

    private companion object {
        const val ASK_PATH = "/jarvis/ask"
        const val STATUS_PATH = "/jarvis/status"
        const val MAX_QUESTION_LENGTH = 2_000
        const val MAX_ACTIVITY_ITEMS = 10
        const val RESPONSE_TIMEOUT_MS = 60_000L
    }
}
