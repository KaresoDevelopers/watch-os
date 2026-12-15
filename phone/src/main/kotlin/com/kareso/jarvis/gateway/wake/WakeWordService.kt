package com.kareso.jarvis.gateway.wake

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.kareso.jarvis.gateway.PhoneMainActivity
import com.kareso.jarvis.gateway.VoiceLauncher
import com.kareso.jarvis.gateway.watch.WatchLinkService
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService

/**
 * Always-on wake word on the phone: "hola compadre", "hey compadre" or "oye compadre".
 *
 * Runs Vosk fully offline with a tiny grammar, so the only thing it can recognise is the wake
 * phrase (everything else becomes "[unk]"). Audio never leaves the phone and is never saved.
 * On a match it releases the mic, buzzes the watch and opens the Compadre voice screen; the
 * voice screen calls [resume] when it closes.
 */
class WakeWordService : Service(), RecognitionListener {
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speech: SpeechService? = null
    private var paused = false
    private var ignoreUntil = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status = "Microphone permission needed"
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground("Getting ready…")
        if (model == null) loadModel()
        return START_STICKY
    }

    override fun onDestroy() {
        speech?.shutdown()
        speech = null
        recognizer?.close()
        recognizer = null
        model?.close()
        model = null
        instance = null
        status = "Off"
        super.onDestroy()
    }

    private fun loadModel() {
        setStatus("Loading wake word model…")
        StorageService.unpack(
            this, MODEL_ASSET, "model",
            { loaded ->
                if (instance !== this) { loaded.close(); return@unpack }
                model = loaded
                recognizer = Recognizer(loaded, SAMPLE_RATE, GRAMMAR)
                speech = SpeechService(recognizer, SAMPLE_RATE)
                if (!paused) listen()
            },
            { error ->
                Log.w(TAG, "model load failed", error)
                setStatus("Couldn't load the wake word model")
                stopSelf()
            },
        )
    }

    private fun listen() {
        val s = speech ?: return
        recognizer?.reset()
        ignoreUntil = SystemClock.elapsedRealtime() + COOLDOWN_MS
        s.startListening(this)
        setStatus("Listening for \"hey compadre\" or \"hola compadre\"")
    }

    private fun pauseListening(reason: String) {
        paused = true
        speech?.stop()
        setStatus(reason)
    }

    private fun resumeListening() {
        if (!paused) return
        paused = false
        listen()
    }

    private fun onWake(phrase: String) {
        if (paused || SystemClock.elapsedRealtime() < ignoreUntil) return
        Log.i(TAG, "wake word heard")
        pauseListening("Heard \"$phrase\". Talking…")
        WatchLinkService.send("Listening…")  // buzzes the watch, if linked
        VoiceLauncher.open(this, fromWakeWord = true)
        // Safety net: if the voice screen never opens (e.g. a notification left untapped), listen again.
        speechHandler.postDelayed({ if (paused && !voiceScreenOpen) resumeListening() }, RESUME_FALLBACK_MS)
    }

    private val speechHandler by lazy { android.os.Handler(mainLooper) }

    private fun match(json: String?, key: String): String? {
        val text = runCatching { JSONObject(json ?: return null).optString(key) }.getOrNull()?.trim().orEmpty()
        return PHRASES.firstOrNull { text.endsWith(it) }
    }

    // ---------- Vosk RecognitionListener ----------

    override fun onPartialResult(hypothesis: String?) {
        match(hypothesis, "partial")?.let(::onWake)
    }

    override fun onResult(hypothesis: String?) {
        match(hypothesis, "text")?.let(::onWake)
    }

    override fun onFinalResult(hypothesis: String?) = Unit

    override fun onError(exception: Exception?) {
        Log.w(TAG, "listening error", exception)
        setStatus("Microphone busy or unavailable. Will retry.")
        speechHandler.postDelayed({ if (!paused) listen() }, RETRY_MS)
    }

    override fun onTimeout() {
        if (!paused) listen()
    }

    // ---------- notification ----------

    private fun setStatus(text: String) {
        status = text
        if (instance === this) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
        }
    }

    private fun startInForeground(text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Compadre wake word", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val n = notification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, PhoneMainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 3, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Compadre is listening for its name")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop listening", stop).build())
            .build()
    }

    companion object {
        private const val TAG = "CompadreWake"
        private const val MODEL_ASSET = "model-es"
        private const val SAMPLE_RATE = 16_000f
        private const val CHANNEL = "compadre_wake_word"
        private const val NOTIFICATION_ID = 7430
        private const val ACTION_STOP = "com.kareso.jarvis.action.STOP_WAKE_WORD"
        private const val COOLDOWN_MS = 1_500L
        private const val RETRY_MS = 3_000L
        private const val RESUME_FALLBACK_MS = 60_000L

        private val PHRASES = listOf("hola compadre", "hey compadre", "oye compadre")
        // "[unk]" soaks up all other speech, so ordinary talk can't match the wake phrases.
        private val GRAMMAR = (PHRASES + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }

        @Volatile private var instance: WakeWordService? = null
        @Volatile private var voiceScreenOpen = false
        @Volatile var status: String = "Off"
            private set

        fun isRunning(): Boolean = instance != null

        fun start(context: Context) {
            val intent = Intent(context, WakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, WakeWordService::class.java).setAction(ACTION_STOP))
        }

        /** Called by the voice screen when it opens: frees the mic for the conversation. Main thread. */
        fun pauseForConversation() {
            voiceScreenOpen = true
            instance?.pauseListening("Paused while you talk to Compadre")
        }

        /** Called by the voice screen when it closes. Main thread. */
        fun resume() {
            voiceScreenOpen = false
            instance?.resumeListening()
        }
    }
}
