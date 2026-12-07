package app.codingsachet.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object SessionCodec {
    const val MAX_BYTES = 8 * 1024 * 1024
    // Completion hashes live in the snapshot; this reserve is for session flags
    // and the accepted thread ID, rather than an unbounded file-path map.
    const val STREAM_BYTES = 7 * 1024 * 1024
    fun encode(session: ChatSession): ByteArray = Json.encodeToString(session).toByteArray(Charsets.UTF_8).also {
        require(it.size <= MAX_BYTES) { "Sesi melebihi 8 MiB; buat chat baru" }
    }
    fun fitsStream(session: ChatSession): Boolean = runCatching { encode(session).size <= STREAM_BYTES }.getOrDefault(false)
}
