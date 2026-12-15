package com.kareso.jarvis.gateway.watch

import java.util.UUID

/**
 * The MOYOUNG "FEEA" protocol spoken by the Oraimo Watch 6N (OSW-8000N, firmware 1.1.0).
 *
 * Identified from a Bluetooth HCI log of oraimo Health talking to the watch and matched
 * byte for byte with Gadgetbridge's open-source MOYOUNG support (MoyoungConstants.java,
 * MoyoungPacketOut.java, MoyoungDeviceSupport.java).
 *
 * Packet: FE EA | 0x20 + (length >> 8) | length & 0xFF | command | payload
 * (length counts the whole packet). Written to fee2 in MTU-sized pieces; replies are
 * notified on fee3 in the same format.
 *
 * Compadre only uses commands documented by Gadgetbridge and seen on this watch.
 */
internal object MoyoungProtocol {
    val SERVICE: UUID = uuid16("feea")
    val DATA_OUT: UUID = uuid16("fee2")
    val DATA_IN: UUID = uuid16("fee3")
    val CCCD: UUID = uuid16("2902")

    const val CMD_SEND_MESSAGE: Byte = 0x41        // {type, "title:text" UTF-8}
    const val CMD_FIND_MY_PHONE: Byte = 0x62       // incoming {0} = start, other = stop
    const val CMD_PHONE_OPERATION: Byte = 0x67     // incoming music/call buttons

    /** "Other app" message type: not tied to oraimo Health's per-app list. */
    const val MESSAGE_TYPE_OTHER: Byte = 0x0B

    private const val MAX_TITLE_CHARS = 32
    private const val MAX_TEXT_BYTES = 512

    fun buildPacket(command: Byte, payload: ByteArray): ByteArray {
        val length = payload.size + 5
        require(length <= 0x1FFF) { "packet too long" }
        return ByteArray(length).also {
            it[0] = 0xFE.toByte()
            it[1] = 0xEA.toByte()
            it[2] = (0x20 + (length shr 8)).toByte()
            it[3] = (length and 0xFF).toByte()
            it[4] = command
            payload.copyInto(it, 5)
        }
    }

    /**
     * A message for the watch screen. The watch splits title and text at the first ':',
     * so the title must not contain one (same rule Gadgetbridge follows).
     */
    fun messagePacket(title: String, text: String): ByteArray {
        val safeTitle = title.take(MAX_TITLE_CHARS).replace(':', ';')
        val body = truncateUtf8(text.ifBlank { " " }, MAX_TEXT_BYTES)
        val message = "$safeTitle:$body".toByteArray(Charsets.UTF_8)
        return buildPacket(CMD_SEND_MESSAGE, byteArrayOf(MESSAGE_TYPE_OTHER) + message)
    }

    fun fragments(packet: ByteArray, chunk: Int): List<ByteArray> =
        (packet.indices step chunk).map { packet.copyOfRange(it, minOf(it + chunk, packet.size)) }

    private fun truncateUtf8(text: String, maxBytes: Int): String {
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        val out = StringBuilder()
        var used = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val s = String(Character.toChars(cp))
            val n = s.toByteArray(Charsets.UTF_8).size
            if (used + n > maxBytes - 3) break
            out.append(s)
            used += n
            i += Character.charCount(cp)
        }
        return out.append("…").toString()
    }

    private fun uuid16(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")

    /** Reassembles FEEA packets from fee3 notifications. */
    class Reassembler(private val onPacket: (command: Byte, payload: ByteArray) -> Unit) {
        private var buffer = ByteArray(0)

        fun feed(chunk: ByteArray) {
            buffer += chunk
            while (buffer.size >= 4) {
                if (buffer[0] != 0xFE.toByte() || buffer[1] != 0xEA.toByte()) {
                    val next = (1 until buffer.size - 1).firstOrNull {
                        buffer[it] == 0xFE.toByte() && buffer[it + 1] == 0xEA.toByte()
                    }
                    buffer = if (next == null) ByteArray(0) else buffer.copyOfRange(next, buffer.size)
                    continue
                }
                val hi = buffer[2].toInt() and 0xFF
                val length = if (hi >= 0x20) ((hi - 0x20) shl 8) or (buffer[3].toInt() and 0xFF) else buffer[3].toInt() and 0xFF
                if (length < 5) {
                    buffer = buffer.copyOfRange(2, buffer.size)
                    continue
                }
                if (buffer.size < length) return
                val packet = buffer.copyOfRange(0, length)
                buffer = buffer.copyOfRange(length, buffer.size)
                onPacket(packet[4], packet.copyOfRange(5, packet.size))
            }
        }
    }
}
