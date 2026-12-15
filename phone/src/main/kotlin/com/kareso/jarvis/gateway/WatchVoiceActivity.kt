package com.kareso.jarvis.gateway

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Oraimo Watch 6N "headset mode" proof of concept.
 *
 * The OSW-8000N runs a proprietary RTOS with no public SDK or app loader, so nothing is
 * installed on the watch. Its Bluetooth-calling feature does expose a standard Hands-Free
 * (HFP) audio link to the phone, which Android lets any app use. This screen:
 *   1. routes call audio to the watch (Bluetooth SCO),
 *   2. listens through the watch microphone with Android speech recognition,
 *   3. answers through GatewayRequestHandler (same mock / off / Gemini rules as the Wear app),
 *   4. speaks the reply through the watch speaker, and
 *   5. posts the reply as a message-style notification in case Oraimo Health mirrors it.
 *
 * It only uses public Android audio APIs; it sends nothing to the watch's proprietary
 * Bluetooth LE services.
 *
 * It opens from the phone app, or from ACTION_VOICE_COMMAND, which Android sends when a
 * Bluetooth headset asks for voice recognition. Whether the Watch 6N ever sends that request
 * is not documented; test it on the device.
 */
class WatchVoiceActivity : Activity() {
    private val scope = MainScope()
    private var session: Job? = null
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val ttsReady = CompletableDeferred<Boolean>()
    private var routedToWatch = false
    private var handsFree = false
    private var fromWakeWord = false
    private var scoReceiver: BroadcastReceiver? = null

    private lateinit var audioManager: AudioManager
    private lateinit var statusText: TextView
    private lateinit var questionText: TextView
    private lateinit var answerText: TextView
    private lateinit var talkButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audioManager = getSystemService(AudioManager::class.java)
        // Free the mic from the wake word listener for this conversation.
        com.kareso.jarvis.gateway.wake.WakeWordService.pauseForConversation()
        handsFree = intent.getBooleanExtra(EXTRA_HANDS_FREE, false)
        fromWakeWord = intent.getBooleanExtra(EXTRA_FROM_WAKE_WORD, false)
        showOverLockScreen()
        buildLayout()

        tts = TextToSpeech(this) { result ->
            val ok = result == TextToSpeech.SUCCESS
            if (ok) {
                tts?.language = Locale.getDefault()
                // Voice-call usage so the reply plays on the SCO link, i.e. the watch speaker.
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
            }
            ttsReady.complete(ok)
        }

        startSessionWithPermissions()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Watch button or wake word while this screen is already open: ask again.
        if (intent.getBooleanExtra(EXTRA_HANDS_FREE, false)) {
            handsFree = true
            fromWakeWord = intent.getBooleanExtra(EXTRA_FROM_WAKE_WORD, false)
            startSessionWithPermissions()
        }
    }

    override fun onDestroy() {
        session?.cancel()
        releaseRecognizer()
        tts?.stop()
        tts?.shutdown()
        tts = null
        releaseWatchAudio()
        scope.cancel()
        com.kareso.jarvis.gateway.wake.WakeWordService.resume()
        super.onDestroy()
    }

    // ---------- permissions ----------

    private fun startSessionWithPermissions() {
        val needed = buildList {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isEmpty()) {
            startSession()
        } else {
            setStatus("Allow microphone access so Compadre can hear you through the watch.")
            requestPermissions(needed.toTypedArray(), PERMISSION_REQUEST)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSION_REQUEST) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startSession()
        } else {
            setStatus("Microphone permission is needed to listen through the watch.")
            talkButton.isEnabled = true
        }
    }

    // ---------- one voice exchange ----------

    private fun startSession() {
        if (session?.isActive == true) return
        talkButton.isEnabled = false
        questionText.text = ""
        answerText.text = ""
        session = scope.launch {
            try {
                runExchange()
            } finally {
                releaseWatchAudio()
                talkButton.isEnabled = true
                // Opened hands-free (wake word / watch button): close by itself so listening resumes.
                if (handsFree) talkButton.postDelayed({ if (session?.isActive != true) finish() }, HANDS_FREE_CLOSE_MS)
            }
        }
    }

    private suspend fun runExchange() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("Speech recognition is not available on this phone.")
            return
        }

        // Wake word: you're mid-sentence ("hey compadre, who is…") and the phone heard you, so
        // listen with the phone mic at once instead of waiting seconds for the watch audio link.
        val listenOnPhone = fromWakeWord
        if (!listenOnPhone) {
            setStatus("Connecting to the watch's call audio…")
            routedToWatch = routeAudioToWatch()
        }
        if (listenOnPhone) {
            setStatus("LISTENING • PHONE MIC")
        } else if (!routedToWatch) {
            setStatus(
                "Watch call audio isn't connected. In Android Bluetooth settings, make sure the Watch 6N is " +
                    "paired and connected for calls, then tap Talk again. (Listening with the phone mic instead.)",
            )
        } else {
            setStatus("LISTENING • WATCH MIC")
        }

        val question = recognizeSpeech()
        if (question == null) {
            return
        }
        questionText.text = "YOU • $question"
        setStatus("THINKING • PHONE REQUEST")

        val reply = GatewayRequestHandler.createReply(this, question)
        val visible = if (reply.kind == "mock") "MOCK REPLY — NOT GEMINI\n${reply.text}" else reply.text
        answerText.text = visible
        // Show the reply on the watch screen through Compadre's own watch link, if it's running;
        // otherwise fall back to a phone notification that oraimo Health may or may not mirror.
        if (!com.kareso.jarvis.gateway.watch.WatchLinkService.send(visible)) {
            postReplyNotification(question, visible)
        }

        val spoken = when (reply.kind) {
            "mock" -> "Mock reply. ${reply.text}"
            else -> reply.text
        }
        if (listenOnPhone) routedToWatch = routeAudioToWatch()  // speak the reply through the watch
        setStatus(if (routedToWatch) "SPEAKING • WATCH SPEAKER" else "SPEAKING")
        speak(spoken)
        setStatus(
            when (reply.kind) {
                "gemini", "mock", "local" -> "Done. Tap Talk to ask again."
                else -> "NEEDS ATTENTION • see the reply above"
            },
        )
    }

    // ---------- watch audio routing (Bluetooth HFP / SCO) ----------

    private suspend fun routeAudioToWatch(): Boolean {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            routeWithCommunicationDevice()
        } else {
            routeWithLegacySco()
        }
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.S)
    private suspend fun routeWithCommunicationDevice(): Boolean {
        val watch = audioManager.availableCommunicationDevices
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            ?: return false
        if (!audioManager.setCommunicationDevice(watch)) return false
        // The SCO link takes a moment to come up; wait until Android reports it active.
        return withTimeoutOrNull(SCO_CONNECT_TIMEOUT_MS) {
            while (audioManager.communicationDevice?.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                kotlinx.coroutines.delay(100)
            }
            kotlinx.coroutines.delay(SCO_SETTLE_MS)
            true
        } ?: false
    }

    @Suppress("DEPRECATION")
    private suspend fun routeWithLegacySco(): Boolean {
        if (!audioManager.isBluetoothScoAvailableOffCall) return false
        val connected = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)) {
                    AudioManager.SCO_AUDIO_STATE_CONNECTED -> connected.complete(true)
                    AudioManager.SCO_AUDIO_STATE_ERROR -> connected.complete(false)
                }
            }
        }
        scoReceiver = receiver
        registerReceiver(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        audioManager.startBluetoothSco()
        val ok = withTimeoutOrNull(SCO_CONNECT_TIMEOUT_MS) { connected.await() } ?: false
        if (ok) {
            audioManager.isBluetoothScoOn = true
            kotlinx.coroutines.delay(SCO_SETTLE_MS)
        }
        return ok
    }

    @Suppress("DEPRECATION")
    private fun releaseWatchAudio() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        } else {
            scoReceiver?.let { runCatching { unregisterReceiver(it) } }
            scoReceiver = null
            if (audioManager.isBluetoothScoOn) audioManager.isBluetoothScoOn = false
            audioManager.stopBluetoothSco()
        }
        audioManager.mode = AudioManager.MODE_NORMAL
        routedToWatch = false
    }

    // ---------- speech recognition ----------

    private suspend fun recognizeSpeech(): String? = suspendCancellableCoroutine { cont ->
        releaseRecognizer()
        val sr = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                setStatus("THINKING • PHONE REQUEST")
            }

            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.let { questionText.text = it }
            }

            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                releaseRecognizer()
                if (text.isNullOrEmpty()) setStatus("I didn't catch that. Tap Talk to try again.")
                if (cont.isActive) cont.resume(text?.takeIf(String::isNotEmpty))
            }

            override fun onError(error: Int) {
                releaseRecognizer()
                setStatus(speechErrorMessage(error))
                if (cont.isActive) cont.resume(null)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        cont.invokeOnCancellation { releaseRecognizer() }
        sr.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
        )
    }

    private fun releaseRecognizer() {
        recognizer?.let {
            it.cancel()
            it.destroy()
        }
        recognizer = null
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
            -> "I didn't catch that. Tap Talk to try again."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognition is busy. Try again in a moment."
            else -> "Speech recognition failed. Check the speech service and try again."
        }

    // ---------- text to speech ----------

    private suspend fun speak(text: String) {
        val engine = tts ?: return
        if (!ttsReady.await()) return
        val done = CompletableDeferred<Unit>()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                done.complete(Unit)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                done.complete(Unit)
            }
        })
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        withTimeoutOrNull(SPEECH_TIMEOUT_MS) { done.await() }
    }

    // ---------- watch notification (only shows if Oraimo Health mirrors Compadre) ----------

    private fun postReplyNotification(question: String, reply: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(REPLY_CHANNEL_ID, "Compadre replies", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Assistant replies, which a connected watch app may mirror."
                },
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, REPLY_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setPriority(Notification.PRIORITY_HIGH)
        }
        builder.setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Compadre")
            .setContentText(reply)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
        // Message-style notifications are what watch companion apps most often forward.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val you = Person.Builder().setName("You").build()
            val compadre = Person.Builder().setName("Compadre").build()
            val now = System.currentTimeMillis()
            builder.setStyle(
                Notification.MessagingStyle(you)
                    .addMessage(question, now - 1, you)
                    .addMessage(reply, now, compadre),
            )
        } else {
            builder.setStyle(Notification.BigTextStyle().bigText(reply))
        }
        manager.notify(REPLY_NOTIFICATION_ID, builder.build())
    }

    // ---------- layout ----------

    @Suppress("DEPRECATION")
    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun buildLayout() {
        val padding = (20 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(padding, padding, padding, padding)
        }
        content.addView(TextView(this).apply {
            text = "Compadre • Watch 6N voice"
            textSize = 22f
        }, matchWidth())
        statusText = TextView(this).apply {
            textSize = 15f
            setPadding(0, padding / 2, 0, padding / 2)
        }
        content.addView(statusText, matchWidth())
        questionText = TextView(this).apply { textSize = 14f }
        content.addView(questionText, matchWidth())
        answerText = TextView(this).apply {
            textSize = 17f
            setPadding(0, padding / 2, 0, padding)
        }
        content.addView(answerText, matchWidth())
        talkButton = Button(this).apply {
            text = "Talk through watch"
            isEnabled = false
            setOnClickListener { startSessionWithPermissions() }
        }
        content.addView(talkButton, matchWidth())
        content.addView(Button(this).apply {
            text = "Close"
            setOnClickListener { finish() }
        }, matchWidth())
        content.addView(TextView(this).apply {
            text = "Uses the watch's Bluetooth calling audio (mic and speaker). Android speech recognition may send " +
                "voice audio to its recognition service. Compadre does not save audio, prompts, or replies. " +
                "Gemini is only contacted if you enabled it on the main screen."
            textSize = 12f
            setPadding(0, padding, 0, 0)
        }, matchWidth())
        setContentView(ScrollView(this).apply { addView(content) })
    }

    private fun setStatus(text: String) {
        statusText.text = text
    }

    private fun matchWidth() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    companion object {
        const val EXTRA_HANDS_FREE = "hands_free"
        const val EXTRA_FROM_WAKE_WORD = "from_wake_word"
        private const val HANDS_FREE_CLOSE_MS = 2_500L
        private const val PERMISSION_REQUEST = 7410
        const val REPLY_CHANNEL_ID = "compadre_replies"
        const val REPLY_NOTIFICATION_ID = 7411
        const val UTTERANCE_ID = "compadre-watch-reply"
        const val SCO_CONNECT_TIMEOUT_MS = 5_000L
        const val SCO_SETTLE_MS = 400L
        const val SPEECH_TIMEOUT_MS = 180_000L
    }
}
