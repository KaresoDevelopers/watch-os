package com.kareso.jarvis.gateway

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/**
 * Opens the Compadre voice screen hands-free (from the watch's Find phone button or the wake word).
 * Android lets a background app open a screen only if it may draw over other apps; otherwise a
 * high-priority notification opens it on tap or over the lock screen.
 */
internal object VoiceLauncher {
    private const val CHANNEL = "compadre_watch_trigger"
    private const val NOTIFICATION_ID = 7421

    /** [fromWakeWord]: the phone heard "hey compadre", so listen with the phone mic straight away. */
    fun open(context: Context, fromWakeWord: Boolean = false) {
        val voice = Intent(context, WatchVoiceActivity::class.java)
            .putExtra(WatchVoiceActivity.EXTRA_HANDS_FREE, true)
            .putExtra(WatchVoiceActivity.EXTRA_FROM_WAKE_WORD, fromWakeWord)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context)) {
            context.startActivity(voice)
            return
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Compadre watch button", NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val pi = PendingIntent.getActivity(
            context, 1, voice, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val n = builder
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Compadre")
            .setContentText("Tap to talk.")
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID, n)
    }
}
