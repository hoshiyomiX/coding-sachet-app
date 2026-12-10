package app.codingsachet.core

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import kotlinx.serialization.json.*

/** Accept only this process's new Logcat records. Arbitrary log bodies are never persisted. */
class LogcatPolicy(private val uid: Int, private val pid: Int, private val startedAt: Long, private val session: String) {
    private val record = Regex("^\\s*(\\d+\\.\\d+)\\s+(\\S+)\\s+(\\d+)\\s+\\d+\\s+([VDIWEF])\\s+([^:]+):\\s?(.*)$")
    fun accept(line: String): String? {
        if (line.length > 16_384) return null
        val m = record.matchEntire(line) ?: return null
        val time = m.groupValues[1].toDoubleOrNull() ?: return null
        val logUid = m.groupValues[2].toIntOrNull() ?: Regex("u(\\d+)_a(\\d+)").matchEntire(m.groupValues[2])?.let {
            it.groupValues[1].toInt() * 100_000 + 10_000 + it.groupValues[2].toInt()
        }
        if (logUid != uid || m.groupValues[3].toIntOrNull() != pid || time * 1000 < startedAt) return null
        val tag = m.groupValues[5].trim(); val body = m.groupValues[6]
        val safe = when (tag) {
            "SachetEvent" -> structured(body) ?: return null
            "AndroidRuntime", "SachetCrash" -> crash(body) ?: return null
            else -> return null
        }
        return "${m.groupValues[1]} ${m.groupValues[4]} $tag $safe"
    }
    private fun structured(body: String): String? {
        val value = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        return sanitize(value)?.toString()
    }
    fun sanitize(value: JsonObject): JsonObject? {
        fun text(key: String) = (value[key] as? JsonPrimitive)?.contentOrNull
        if (text("session") != session || text("event") !in EVENTS) return null
        return buildJsonObject {
            put("event", text("event")!!)
            text("method")?.takeIf { it in METHODS }?.let { put("method", it) }
            text("screen")?.takeIf { it in SCREENS }?.let { put("screen", it) }
            text("stage")?.takeIf { it in STAGES }?.let { put("stage", it) }
            text("status")?.takeIf { it in TURN_STATUSES }?.let { put("status", it) }
            for (key in listOf("turnSequence", "elapsedMs", "firstDeltaMs", "deltaCount")) {
                (value[key] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }?.let { put(key, it) }
            }
            (value["code"] as? JsonPrimitive)?.intOrNull?.let { put("code", it) }
            (value["durationMs"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 0..86_400_000 }?.let { put("durationMs", it) }
            (value["count"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..100_000 }?.let { put("count", it) }
        }
    }
    private fun crash(body: String): String? {
        val text = body.trim()
        if (text.startsWith("FATAL EXCEPTION:")) return "FATAL EXCEPTION [message omitted]"
        val exception = Regex("^(?:Caused by: )?((?:java|javax|android|androidx|kotlin|kotlinx|app\\.codingsachet)\\.[A-Za-z0-9_.$]*(?:Exception|Error))(?:[: ].*)?$").matchEntire(text)
        if (exception != null) return exception.groupValues[1]
        return text.takeIf { Regex("^at (?:app\\.codingsachet|java|javax|android|androidx|kotlin|kotlinx|okhttp3|okio)\\.[A-Za-z0-9_.$]+\\((?:[A-Za-z0-9_.$]+\\.(?:kt|java):\\d+|Native Method|Unknown Source)\\)$").matches(it) }
    }
    companion object {
        val TURN_STATUSES = setOf("completed", "failed", "interrupted", "disconnected", "unknown")
        val EVENTS = setOf("app_start", "app_resume", "app_pause", "navigation", "rpc_start", "rpc_end", "rpc_error", "provider_catalog", "provider_check", "provider_save", "operation_error", "runtime_start", "runtime_end", "runtime_error", "draft_saved", "capture_error", "turn_begin", "turn_first_delta", "turn_complete", "turn_error", "turn_interrupt")
        val SCREENS = setOf("chat", "files", "changes", "drawer", "projects", "settings", "provider", "runtime", "appearance", "storage", "diagnostics")
        val STAGES = setOf("native", "provider", "storage", "runtime", "navigation", "logcat")
        val METHODS = NativeThreads.METHODS + setOf("initialize", "model/list", "collaborationMode/list", "thread/start", "thread/resume", "thread/compact/start", "turn/start", "turn/interrupt")
    }
}

/** Bounded UTF-8 startup header plus recent records; three completed/current sessions. */
class DiagnosticLog(directory: File, session: String, header: String, private val maxBytes: Int = 2 * 1024 * 1024) {
    val file: File
    private val startup = utf8Prefix(header, maxBytes / 4).trimEnd() + "\n"
    private val records = ArrayDeque<String>()
    private var bytes = 0
    private var truncated = false
    private var previous: String? = null
    private var repeats = 0
    private var repeatedUntil: String? = null
    private var dirty = true
    init {
        require(session.matches(Regex("[A-Za-z0-9_-]{1,100}")) && maxBytes >= 512)
        check(directory.isDirectory || directory.mkdirs())
        file = File(directory, "$session.log")
        require(!file.exists()) { "Diagnostic session already exists" }
        // A killed atomic write must not leave uncounted files behind after restart.
        directory.listFiles().orEmpty().filter { it.name.matches(Regex("[A-Za-z0-9_-]{1,100}\\.log\\.new")) }
            .forEach { check(it.delete()) { "Diagnostic temporary cleanup failed" } }
        sessions().filter { it.length() > maxBytes }.forEach { check(it.delete()) }
        sessions()
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            .drop(2).forEach { check(it.delete()) }
        flush()
    }
    @Synchronized fun append(line: String) {
        val safe = utf8Prefix(line.replace('\n', ' ').replace('\r', ' '), maxBytes / 2)
        val identity = safe.replaceFirst(Regex("^\\d+\\.\\d+ (?=[VDIWEF] )"), "")
        if (identity == previous) { repeats++; repeatedUntil = safe.substringBefore(' ').takeIf { identity != safe }; dirty = true; return }
        repeatSummary(); previous = identity; add(safe)
    }
    private fun add(line: String) {
        val record = "$line\n"; records.addLast(record); bytes += record.toByteArray().size; dirty = true
        while (bytes + startup.toByteArray().size + 64 > maxBytes && records.isNotEmpty()) {
            bytes -= records.removeFirst().toByteArray().size; truncated = true
        }
    }
    private fun repeatSummary() { if (repeats > 0) { add("[repeated=$repeats${repeatedUntil?.let { " until=$it" }.orEmpty()}]"); repeats = 0; repeatedUntil = null } }
    private fun sessions() = file.parentFile.listFiles().orEmpty().filter { it.extension == "log" }
    private fun reserveWriteSpace(pendingBytes: Long) {
        val existing = sessions()
        var diskBytes = existing.sumOf { it.length() }
        val budget = 3L * maxBytes
        for (old in existing.filter { it != file }.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })) {
            if (diskBytes + pendingBytes <= budget) break
            val size = old.length(); check(old.delete()) { "Diagnostic retention failed" }; diskBytes -= size
        }
        check(diskBytes + pendingBytes <= budget) { "Diagnostic storage budget exceeded" }
    }
    @Synchronized fun flush() {
        if (!dirty) return
        repeatSummary()
        val pending = File(file.path + ".new")
        val marker = if (truncated) "[truncated: older records removed]\n" else ""
        reserveWriteSpace(startup.toByteArray().size.toLong() + marker.toByteArray().size + bytes)
        try {
            FileOutputStream(pending).use { out ->
                out.write(startup.toByteArray())
                out.write(marker.toByteArray())
                records.forEach { out.write(it.toByteArray()) }; out.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            dirty = false
        } finally { pending.delete() }
    }
}

private fun utf8Prefix(text: String, limit: Int): String {
    val raw = text.toByteArray(Charsets.UTF_8)
    if (raw.size <= limit) return text
    var end = limit
    while (end > 0 && raw[end].toInt() and 0xC0 == 0x80) end--
    return String(raw, 0, end, Charsets.UTF_8)
}
