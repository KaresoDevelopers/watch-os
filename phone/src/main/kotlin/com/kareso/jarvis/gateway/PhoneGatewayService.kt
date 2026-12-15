package com.kareso.jarvis.gateway

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class PhoneGatewayService : WearableListenerService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == STATUS_PATH) {
            sendReply(event.sourceNodeId, GatewayReply("status", GatewayRequestHandler.gatewayStatus(this)))
            return
        }
        if (event.path != ASK_PATH) return

        val question = event.data.toString(Charsets.UTF_8).trim()
        serviceScope.launch {
            val reply = GatewayRequestHandler.createReply(this@PhoneGatewayService, question)
            sendReply(event.sourceNodeId, reply)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun sendReply(nodeId: String, reply: GatewayReply) {
        Wearable.getMessageClient(this)
            .sendMessage(nodeId, REPLY_PATH, reply.encode())
    }

    private companion object {
        const val ASK_PATH = "/jarvis/ask"
        const val STATUS_PATH = "/jarvis/status"
        const val REPLY_PATH = "/jarvis/reply"
    }
}
