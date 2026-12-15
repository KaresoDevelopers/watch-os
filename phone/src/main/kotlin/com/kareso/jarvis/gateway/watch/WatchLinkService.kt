package com.kareso.jarvis.gateway.watch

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
import com.kareso.jarvis.gateway.PhoneMainActivity
import com.kareso.jarvis.gateway.VoiceLauncher

/**
 * Keeps Compadre's link to the Oraimo Watch 6N open in the background.
 *  - Find phone on the watch -> opens the Compadre voice screen (listens through the watch).
 *  - Replies are shown on the watch screen through [send].
 */
class WatchLinkService : Service(), OraimoWatchLink.Listener {
    private var link: OraimoWatchLink? = null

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
        startInForeground("Connecting to your watch…")
        if (!hasConnectPermission()) {
            status = "Bluetooth permission needed. Open Compadre and tap Start watch link."
            updateNotification(status)
            stopSelf()
            return START_NOT_STICKY
        }
        if (link == null) {
            link = OraimoWatchLink(this, this).also { it.connect() }
        }
        intent?.getStringExtra(EXTRA_SEND_TEXT)?.let { text ->
            if (link?.state == OraimoWatchLink.State.READY) link?.sendMessage(TITLE, text) else pendingTest = text
        }
        return START_STICKY
    }

    override fun onDestroy() {
        link?.close()
        link = null
        instance = null
        status = "Watch link off"
        super.onDestroy()
    }

    // ---------- OraimoWatchLink.Listener ----------

    override fun onStateChanged(state: OraimoWatchLink.State, detail: String) {
        status = detail
        updateNotification(detail)
        if (state == OraimoWatchLink.State.READY) {
            pendingTest?.let {
                pendingTest = null
                link?.sendMessage(TITLE, it)
            }
        }
    }

    override fun onFindPhonePressed() {
        VoiceLauncher.open(this)
    }

    // ---------- notifications ----------

    private fun startInForeground(text: String) {
        createChannels()
        val n = statusNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(STATUS_NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(STATUS_NOTIFICATION_ID, n)
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(STATUS_NOTIFICATION_ID, statusNotification(text))
    }

    private fun statusNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, PhoneMainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, WatchLinkService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return builder(STATUS_CHANNEL)
            .setContentTitle("Compadre watch link")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun builder(channel: String): Notification.Builder =
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, channel) else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL, "Compadre watch link", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val TITLE = "Compadre"
        const val EXTRA_SEND_TEXT = "send_text"
        private const val ACTION_STOP = "com.kareso.jarvis.action.STOP_WATCH_LINK"
        private const val STATUS_CHANNEL = "compadre_watch_link"
        private const val STATUS_NOTIFICATION_ID = 7420

        @Volatile private var instance: WatchLinkService? = null
        @Volatile var status: String = "Watch link off"
            private set
        @Volatile private var pendingTest: String? = null

        fun start(context: Context, testMessage: String? = null) {
            val intent = Intent(context, WatchLinkService::class.java)
            testMessage?.let { intent.putExtra(EXTRA_SEND_TEXT, it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, WatchLinkService::class.java).setAction(ACTION_STOP))
        }

        /** Shows text on the watch screen if the link is up. Returns false otherwise. */
        fun send(text: String): Boolean = instance?.link?.sendMessage(TITLE, text) ?: false

        fun isRunning(): Boolean = instance != null
    }
}
