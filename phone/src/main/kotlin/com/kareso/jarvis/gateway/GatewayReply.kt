package com.kareso.jarvis.gateway

import org.json.JSONObject

internal data class GatewayReply(
    val kind: String,
    val text: String,
) {
    fun encode(): ByteArray =
        JSONObject()
            .put("kind", kind)
            .put("text", text)
            .toString()
            .toByteArray(Charsets.UTF_8)
}
