package com.kareso.jarvis.gateway

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.kareso.jarvis.gateway.memory.MemoryStore
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.kareso.jarvis.gateway.wake.WakeWordService
import com.kareso.jarvis.gateway.watch.WatchLinkService

class PhoneMainActivity : Activity() {
    private companion object {
        const val NOTIFICATION_CHANNEL_ID = "compadre_watch_bridge"
        const val NOTIFICATION_ID = 7401
        const val NOTIFICATION_PERMISSION_REQUEST = 7402
        const val BLUETOOTH_PERMISSION_REQUEST = 7403
        const val MIC_PERMISSION_REQUEST = 7404
        const val TEST_MESSAGE = "Hello from Compadre"
    }

    private lateinit var askInput: android.widget.EditText
    private lateinit var askButton: Button
    private lateinit var askAnswer: TextView
    private lateinit var webSearchButton: Button
    private val scope = kotlinx.coroutines.MainScope()

    private fun askTyped() {
        val question = askInput.text.toString().trim()
        if (question.isEmpty()) return
        askButton.isEnabled = false
        askAnswer.text = "Thinking…"
        scope.launch {
            val reply = try {
                GatewayRequestHandler.createReply(this@PhoneMainActivity, question)
            } finally {
                askButton.isEnabled = true
            }
            val shown = if (reply.kind == "mock") "MOCK REPLY — NOT GEMINI\n${reply.text}" else reply.text
            askAnswer.text = shown
            WatchLinkService.send(shown)  // also on the watch screen, if the link is on
            askInput.setText("")
            refreshStatus()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private lateinit var wakeStatus: TextView
    private lateinit var wakeButton: Button
    private var afterMicPermission: (() -> Unit)? = null

    private fun withMicPermission(action: () -> Unit) {
        val needed = buildList {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                add(android.Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) add(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) {
            action()
            wakeStatus.postDelayed({ refreshStatus() }, 2000)
        } else {
            afterMicPermission = action
            requestPermissions(needed.toTypedArray(), MIC_PERMISSION_REQUEST)
        }
    }

    private lateinit var apiKeyButton: Button
    private lateinit var memoryText: TextView

    private fun showApiKeyDialog() {
        val input = android.widget.EditText(this).apply {
            hint = "Paste your Gemini API key"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Gemini API key")
            .setMessage(
                "Create a free key at aistudio.google.com (Get API key), then paste it here. " +
                    "It's stored encrypted on this phone only and sent only to Google's Gemini API.",
            )
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val key = input.text.toString().trim()
                if (key.isNotEmpty()) GeminiKeyStore.save(this, key)
                refreshStatus()
            }
        if (GeminiKeyStore.hasKey(this)) {
            builder.setNeutralButton("Remove key") { _, _ ->
                GeminiKeyStore.clear(this)
                GatewaySettings.setGeminiEnabled(this, false)
                refreshStatus()
            }
        }
        builder.show()
    }

    private fun showMemories() {
        val entries = MemoryStore.get(this).recent(30)
        val format = java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault())
        val text = if (entries.isEmpty()) {
            "No memories yet. Say \"remember …\" to Compadre."
        } else {
            entries.joinToString("\n\n") { e ->
                val time = format.format(java.util.Date(e.time))
                when (e.kind) {
                    MemoryStore.Kind.NOTE -> "$time · Note\n${e.text}"
                    MemoryStore.Kind.EXCHANGE -> "$time · You: ${e.text}\nCompadre: ${e.answer.orEmpty()}"
                }
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Recent memories")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .show()
    }

    private lateinit var watchLinkStatus: TextView
    private lateinit var watchLinkButton: Button
    private var afterBluetoothPermission: (() -> Unit)? = null

    private fun withBluetoothPermission(action: () -> Unit) {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) add(android.Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) add(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) {
            action()
            watchLinkStatus.postDelayed({ refreshStatus() }, 1500)
        } else {
            afterBluetoothPermission = action
            requestPermissions(needed.toTypedArray(), BLUETOOTH_PERMISSION_REQUEST)
        }
    }

    private lateinit var statusText: TextView
    private lateinit var mockButton: Button
    private lateinit var cloudButton: Button
    private lateinit var quotaButton: Button
    private lateinit var notificationTestButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val padding = (20 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        content.addView(
            TextView(this).apply {
                text = "Compadre companion"
                textSize = 26f
            },
            matchWidth(),
        )
        statusText = TextView(this).apply {
            textSize = 16f
            setPadding(0, padding, 0, padding)
        }
        content.addView(statusText, matchWidth())

        // ---- Type to Compadre: same commands and answers as voice ----
        askInput = android.widget.EditText(this).apply {
            hint = "Type to Compadre, e.g. who is the president of Kenya?"
            setSingleLine(false)
            maxLines = 4
        }
        content.addView(askInput, matchWidth())
        askButton = Button(this).apply {
            text = "Ask Compadre"
            setOnClickListener { askTyped() }
        }
        content.addView(askButton, matchWidth())
        askAnswer = TextView(this).apply {
            textSize = 16f
            setTextIsSelectable(true)
            setPadding(0, padding / 4, 0, padding / 2)
        }
        content.addView(askAnswer, matchWidth())

        content.addView(
            TextView(this).apply {
                text = "What you can say"
                textSize = 20f
                setPadding(0, padding / 2, 0, padding / 4)
            },
            matchWidth(),
        )
        content.addView(
            TextView(this).apply {
                textSize = 14f
                text = android.text.SpannableStringBuilder().apply {
                    CompadreCommands.HELP.forEach { h ->
                        val start = length
                        append("“").append(h.say).append("”")
                        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, length, 0)
                        append("\n").append(h.does).append("\n\n")
                    }
                }
            },
            matchWidth(),
        )

        apiKeyButton = Button(this).apply { setOnClickListener { showApiKeyDialog() } }
        content.addView(apiKeyButton, matchWidth())

        mockButton = Button(this)
        mockButton.setOnClickListener {
            val enabled = !GatewaySettings.isMockModeEnabled(this)
            GatewaySettings.setMockModeEnabled(this, enabled)
            refreshStatus()
        }
        content.addView(mockButton, matchWidth())

        cloudButton = Button(this)
        cloudButton.setOnClickListener {
            val enabled = GatewaySettings.isGeminiEnabled(this)
            AlertDialog.Builder(this)
                .setTitle(if (enabled) "Disable Gemini cloud?" else "Enable Gemini cloud?")
                .setMessage(
                    if (enabled) {
                        "This stops real Gemini requests from the watch."
                    } else {
                        "Compadre will send your questions, plus related saved memories, to the Gemini API with your key. " +
                            "Keys from a Google AI Studio project without billing use the free tier, which has rate limits; " +
                            "if billing is turned on for that project, requests may be charged. Free-tier content may be used by Google to improve its products. " +
                            "This app can't see your billing settings and never changes them."
                    },
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton(if (enabled) "Disable" else "I confirmed; enable") { _, _ ->
                    GatewaySettings.setGeminiEnabled(this, !enabled)
                    refreshStatus()
                }
                .show()
        }
        content.addView(cloudButton, matchWidth())

        webSearchButton = Button(this).apply {
            setOnClickListener {
                GatewaySettings.setWebSearchEnabled(this@PhoneMainActivity, !GatewaySettings.isWebSearchEnabled(this@PhoneMainActivity))
                refreshStatus()
            }
        }
        content.addView(webSearchButton, matchWidth())

        quotaButton = Button(this)
        quotaButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Resume Gemini requests?")
                .setMessage(
                    "This clears the local quota pause and allows another cloud request. " +
                        "Only continue if you have checked your free-tier availability. " +
                        "No billing will be enabled by this app.",
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Resume") { _, _ ->
                    GatewaySettings.resumeAfterUserChoice(this)
                    refreshStatus()
                }
                .show()
        }
        content.addView(quotaButton, matchWidth())

        memoryText = TextView(this).apply {
            textSize = 15f
            setPadding(0, padding, 0, padding / 4)
        }
        content.addView(memoryText, matchWidth())
        content.addView(
            Button(this).apply {
                text = "View memories"
                setOnClickListener { showMemories() }
            },
            matchWidth(),
        )
        content.addView(
            Button(this).apply {
                text = "Delete all memories"
                setOnClickListener {
                    AlertDialog.Builder(this@PhoneMainActivity)
                        .setTitle("Delete all memories?")
                        .setMessage("This permanently deletes every saved note and past conversation from this phone. It can't be undone.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete all") { _, _ ->
                            MemoryStore.get(this@PhoneMainActivity).deleteAll()
                            refreshStatus()
                        }
                        .show()
                }
            },
            matchWidth(),
        )
        content.addView(
            TextView(this).apply {
                text = "Say \"remember …\" to save a note and \"forget that\" to delete the last one. Memories stay on this phone; related ones are sent with a question only when Gemini is on."
                textSize = 14f
                setPadding(0, padding / 2, 0, padding / 2)
            },
            matchWidth(),
        )

        watchLinkStatus = TextView(this).apply {
            textSize = 15f
            setPadding(0, padding / 2, 0, padding / 4)
        }
        content.addView(watchLinkStatus, matchWidth())
        watchLinkButton = Button(this).apply {
            setOnClickListener {
                if (WatchLinkService.isRunning()) {
                    WatchLinkService.stop(this@PhoneMainActivity)
                    watchLinkStatus.postDelayed({ refreshStatus() }, 500)
                } else {
                    withBluetoothPermission { WatchLinkService.start(this@PhoneMainActivity) }
                }
            }
        }
        content.addView(watchLinkButton, matchWidth())
        content.addView(
            Button(this).apply {
                text = "Send test message to watch"
                setOnClickListener {
                    withBluetoothPermission {
                        WatchLinkService.start(this@PhoneMainActivity, TEST_MESSAGE)
                    }
                }
            },
            matchWidth(),
        )
        content.addView(
            Button(this).apply {
                text = "Let the watch's Find phone button open Compadre"
                setOnClickListener {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:$packageName"),
                            ),
                        )
                    }
                }
            },
            matchWidth(),
        )
        content.addView(
            TextView(this).apply {
                text = "The watch link runs next to oraimo Health. Compadre shows its replies on the watch screen, and pressing Find phone on the watch opens Compadre to listen. It sends only on-screen messages; it doesn't change watch settings or install anything."
                textSize = 14f
                setPadding(0, padding / 2, 0, padding)
            },
            matchWidth(),
        )

        wakeStatus = TextView(this).apply {
            textSize = 15f
            setPadding(0, padding / 2, 0, padding / 4)
        }
        content.addView(wakeStatus, matchWidth())
        wakeButton = Button(this).apply {
            setOnClickListener {
                if (WakeWordService.isRunning()) {
                    WakeWordService.stop(this@PhoneMainActivity)
                    wakeStatus.postDelayed({ refreshStatus() }, 500)
                } else {
                    withMicPermission { WakeWordService.start(this@PhoneMainActivity) }
                }
            }
        }
        content.addView(wakeButton, matchWidth())
        content.addView(
            TextView(this).apply {
                text = "Say \"hey compadre\", \"hola compadre\" or \"oye compadre\" near the phone: the watch buzzes and Compadre listens through it. Wake word detection runs offline on this phone; no audio is sent or saved until you're talking to Compadre. Keep the phone within earshot. Uses extra battery."
                textSize = 14f
                setPadding(0, padding / 2, 0, padding)
            },
            matchWidth(),
        )

        content.addView(
            Button(this).apply {
                text = "Talk through Oraimo watch (headset mode)"
                setOnClickListener {
                    startActivity(android.content.Intent(this@PhoneMainActivity, WatchVoiceActivity::class.java))
                }
            },
            matchWidth(),
        )
        content.addView(
            TextView(this).apply {
                text = "Uses the Watch 6N's Bluetooth calling mic and speaker. Pair the watch for calls in Android Bluetooth settings first. Nothing is installed on the watch."
                textSize = 14f
                setPadding(0, padding / 2, 0, padding)
            },
            matchWidth(),
        )

        notificationTestButton = Button(this).apply {
            text = "Send Compadre watch notification test"
            setOnClickListener { requestNotificationPermissionOrSend() }
        }
        content.addView(notificationTestButton, matchWidth())

        content.addView(
            TextView(this).apply {
                text = "This sends one local sample notification only. If Oraimo Health is allowed to mirror Compadre notifications, it may appear on the Watch 6N. It does not install an app on the watch or contact Gemini."
                textSize = 14f
                setPadding(0, padding / 2, 0, padding)
            },
            matchWidth(),
        )

        content.addView(
            TextView(this).apply {
                text = "Questions and replies pass from the watch through this phone to the Gemini API, with related saved memories as context. Notes and past conversations are saved only on this phone; raw audio is never saved. Free-tier Gemini content may be used by Google to improve its products. Android speech recognition may send voice audio to its recognition service."
                textSize = 14f
                setPadding(0, padding, 0, 0)
            },
            matchWidth(),
        )
        setContentView(ScrollView(this).apply { addView(content) })
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        if (::statusText.isInitialized) refreshStatus()
    }

    private fun refreshStatus() {
        val setupProblem = GatewayRequestHandler.setupProblem(this)
        val mockEnabled = GatewaySettings.isMockModeEnabled(this)
        val geminiEnabled = GatewaySettings.isGeminiEnabled(this)
        val quotaPaused = GatewaySettings.isQuotaPaused(this)
        val hasKey = GeminiKeyStore.hasKey(this)
        statusText.text = buildString {
            appendLine("Gemini API key: ${if (hasKey) "saved (encrypted on this phone)" else "not added yet"}")
            appendLine("Model: ${AiConfiguration.MODEL_NAME}")
            appendLine("Gemini cloud: ${when {
                mockEnabled -> "mock mode is ON; no cloud requests"
                quotaPaused -> "paused after quota response"
                setupProblem != null -> "add your API key first"
                !geminiEnabled -> "off until you turn it on"
                else -> "ON: questions go to Gemini"
            }}")
        }
        apiKeyButton.text = if (hasKey) "Change or remove Gemini API key" else "Add Gemini API key"
        memoryText.text = "Memories saved on this phone: ${MemoryStore.get(this).count()}"
        mockButton.text = if (mockEnabled) "Disable explicit mock replies" else "Enable explicit mock replies"
        webSearchButton.text = if (GatewaySettings.isWebSearchEnabled(this)) "Web search: ON (tap to turn off)" else "Web search: OFF (tap to turn on)"
        cloudButton.text = if (geminiEnabled) "Disable real Gemini cloud requests" else "Enable Gemini after free-tier check"
        quotaButton.text = if (quotaPaused) "Review quota and resume Gemini" else "No quota pause to clear"
        quotaButton.isEnabled = quotaPaused
        watchLinkStatus.text = "Watch link: ${WatchLinkService.status}"
        wakeStatus.text = "Wake word: ${WakeWordService.status}"
        wakeButton.text = if (WakeWordService.isRunning()) "Stop listening for \"hey compadre\"" else "Listen for \"hey compadre\""
        watchLinkButton.text = if (WatchLinkService.isRunning()) "Stop watch link" else "Start watch link"
    }

    private fun requestNotificationPermissionOrSend() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                NOTIFICATION_PERMISSION_REQUEST,
            )
            return
        }
        postWatchNotificationTest()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MIC_PERMISSION_REQUEST) {
            val action = afterMicPermission
            afterMicPermission = null
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && action != null) {
                action()
                wakeStatus.postDelayed({ refreshStatus() }, 2000)
            } else {
                wakeStatus.text = "Wake word: microphone permission is needed."
            }
            return
        }
        if (requestCode == BLUETOOTH_PERMISSION_REQUEST) {
            val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            val action = afterBluetoothPermission
            afterBluetoothPermission = null
            if (granted && action != null) {
                action()
                watchLinkStatus.postDelayed({ refreshStatus() }, 1500)
            } else {
                watchLinkStatus.text = "Watch link: Bluetooth permission is needed to reach the watch."
            }
            return
        }
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST &&
            grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        ) {
            postWatchNotificationTest()
        }
    }

    private fun postWatchNotificationTest() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "Compadre watch bridge",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Assistant replies that may be mirrored by a connected smartwatch."
                },
            )
        }

        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Compadre watch link test")
            .setContentText("If watch notifications are mirrored, this sample should appear on your Oraimo Watch 6N.")
            .setAutoCancel(true)
            .build()

        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun matchWidth() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
