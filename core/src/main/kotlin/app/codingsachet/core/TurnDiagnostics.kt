package app.codingsachet.core

import kotlinx.serialization.json.*

/** Monotonic timing and local sequences; never accepts conversation bodies or native IDs. */
class TurnDiagnostics(private val emit: (JsonObject) -> Unit, private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var sequence = 0L
    private var started: Long? = null
    private var deltas = 0L
    private var firstDelta: Long? = null
    fun start() {
        finish("disconnected")
        sequence++; started = clock(); deltas = 0; firstDelta = null
        record("turn_begin")
    }
    fun delta() {
        if (started == null) return
        deltas++
        if (firstDelta == null) { firstDelta = elapsed(); record("turn_first_delta") }
    }
    fun error(code: Int?) { if (started != null) record("turn_error", code = code) }
    fun interrupt() { if (started != null) record("turn_interrupt") }
    fun finish(status: String) {
        if (started == null) return
        record("turn_complete", status = status.takeIf { it in LogcatPolicy.TURN_STATUSES } ?: "unknown")
        started = null
    }
    private fun elapsed() = (clock() - started!!).coerceAtLeast(0)
    private fun record(event: String, status: String? = null, code: Int? = null) = emit(buildJsonObject {
        put("event", event); put("turnSequence", sequence); put("elapsedMs", elapsed()); put("deltaCount", deltas)
        firstDelta?.let { put("firstDeltaMs", it) }
        status?.let { put("status", it) }; code?.let { put("code", it) }
    })
}
