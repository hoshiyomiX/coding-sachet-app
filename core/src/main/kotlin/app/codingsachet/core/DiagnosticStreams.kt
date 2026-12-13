package app.codingsachet.core

import java.io.InputStream
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.*

/** Android Log payload limits are bytes, so retain complete Unicode code points. */
fun diagnosticUtf8Chunks(text: String): List<String> {
    val chunks = mutableListOf<String>()
    var start = 0; var position = 0; var bytes = 0
    while (position < text.length) {
        val point = text.codePointAt(position)
        val size = when { point <= 0x7f -> 1; point <= 0x7ff -> 2; point <= 0xffff -> 3; else -> 4 }
        if (bytes + size > 3000) { chunks += text.substring(start, position); start = position; bytes = 0 }
        bytes += size; position += Character.charCount(point)
    }
    if (start < text.length) chunks += text.substring(start)
    return chunks
}

/** Drain while waiting: full pipes must not block a probe or hide its failure reason. */
suspend fun inspectRuntimeProcess(process: Process, onLine: (String) -> Unit,
    terminate: (Process) -> Unit, timeoutMillis: Long = 30_000): RuntimeHealth = coroutineScope {
    val output = StringBuilder()
    var toolsReady = false
    var frontendReady = false
    var sandboxReady = false
    val reader = async(Dispatchers.IO) {
        readDiagnosticLines(process.inputStream) { line ->
            onLine(line)
            if (line == "TOOLS_READY") toolsReady = true
            if (line == "FRONTEND_READY") frontendReady = true
            if (line == "SANDBOX_READY") sandboxReady = true
            val limit = when (line) {
                "FRONTEND_CHECK" -> 2000
                "SANDBOX_CHECK" -> 4100
                else -> 64 * 1024
            }
            if (output.length > limit) {
                output.setLength(limit)
                output.appendLine()
            }
            if (output.length < 64 * 1024) output.appendLine(line.take(4000))
        }
    }
    try {
        val exited = withContext(Dispatchers.IO) { process.waitFor(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS) }
        if (!exited) withContext(Dispatchers.IO) { terminate(process) }
        reader.await()
        check(exited) { "Pemeriksaan tools/sandbox timeout" }
        check(process.exitValue() == 0) { "Pemeriksaan runtime gagal: exit=${process.exitValue()}" }
        val health = RuntimeHealth.parse(output.toString())
        health.copy(toolsReady = toolsReady, sandboxReady = sandboxReady, frontendReady = frontendReady,
            frontendReason = if (frontendReady) null else health.frontendReason,
            toolsReason = if (toolsReady) null else health.toolsReason,
            sandboxReason = if (sandboxReady) null else health.sandboxReason)
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { terminate(process); runCatching { process.inputStream.close() } }
        reader.cancel()
    }
}

/** Discard an oversized record whole: splitting it could bypass credential redaction. */
fun readDiagnosticLines(input: InputStream, onLine: (String) -> Unit) {
    input.bufferedReader().use { reader ->
        val chunk = CharArray(4096)
        val line = StringBuilder()
        var dropped = false
        fun emit() {
            if (dropped) onLine("[diagnostic line omitted: exceeds 16384 characters]")
            else if (line.isNotEmpty()) onLine(line.toString().trimEnd('\r'))
            line.setLength(0); dropped = false
        }
        while (true) {
            val count = reader.read(chunk)
            if (count < 0) break
            for (i in 0 until count) {
                val c = chunk[i]
                if (c == '\n') emit()
                else if (line.length < 16_384) line.append(c) else dropped = true
            }
        }
        if (line.isNotEmpty() || dropped) emit()
    }
}

/** Retain exception details without unbounded/cyclic chains or passing raw Throwables to Log. */
fun diagnosticExceptionLines(error: Throwable, redactor: DiagnosticRedactor): List<String> {
    val lines = mutableListOf<String>()
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    fun visit(current: Throwable, prefix: String) {
        if (lines.size >= 255) return
        if (seen.size >= 16 || !seen.add(current)) { lines += "[exception chain truncated or circular]"; return }
        redactor.redact("$prefix${current.javaClass.name}: ${current.message.orEmpty()}")
            .lineSequence().take(16).forEach { text -> diagnosticUtf8Chunks(text).forEach { if (lines.size < 255) lines += it } }
        current.stackTrace.take(48).forEach { frame -> diagnosticUtf8Chunks(redactor.redact("\tat $frame")).forEach { if (lines.size < 255) lines += it } }
        current.suppressed.take(8).forEach { visit(it, "Suppressed: ") }
        current.cause?.let { visit(it, "Caused by: ") }
    }
    visit(error, "")
    if (lines.size >= 255) lines += "[exception output truncated]"
    return lines
}
