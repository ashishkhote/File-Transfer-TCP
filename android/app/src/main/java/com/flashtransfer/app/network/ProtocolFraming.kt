package com.flashtransfer.app.network

import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream

object ProtocolFraming {
    const val APP_NAME = "FlashTransfer"
    const val PROTOCOL_VERSION = 1
    const val DEFAULT_TCP_PORT = 5050
    const val DEFAULT_UDP_PORT = 5051
    const val CHUNK_SIZE = 256 * 1024
    const val SOCKET_BUFFER_BYTES = 4 * 1024 * 1024
    private const val MAX_CONTROL_FRAME_BYTES = 16 * 1024 * 1024

    fun sendJson(output: DataOutputStream, payload: JSONObject) {
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_CONTROL_FRAME_BYTES) {
            "Control frame exceeds max size (${bytes.size} bytes)"
        }
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    fun recvJson(input: DataInputStream): JSONObject {
        val length = input.readInt()
        require(length in 1..MAX_CONTROL_FRAME_BYTES) {
            "Invalid control frame length: $length"
        }
        val raw = ByteArray(length)
        input.readFully(raw)
        return JSONObject(String(raw, Charsets.UTF_8))
    }
}
