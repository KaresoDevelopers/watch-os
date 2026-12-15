package com.kareso.jarvis.watch

import android.content.Intent
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

class WatchReplyService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != REPLY_PATH) return
        sendBroadcast(
            Intent(ACTION_REPLY)
                .setPackage(packageName)
                .putExtra(EXTRA_REPLY, event.data.toString(Charsets.UTF_8)),
        )
    }

    companion object {
        const val ACTION_REPLY = "com.kareso.jarvis.action.ASSISTANT_REPLY"
        const val EXTRA_REPLY = "reply"
        private const val REPLY_PATH = "/jarvis/reply"
    }
}
