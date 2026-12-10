package app.codingsachet.diagnostics

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import app.codingsachet.BuildConfig
import app.codingsachet.core.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

data class CaptureState(val label: String = "Memulai Logcat…", val recording: Boolean = false, val error: String? = null, val session: String = "")

/** Process lifetime recorder: created before the engine, independent of Activity recreation. */
object AppDiagnostics {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(CaptureState())
    val state = mutable.asStateFlow()
    private var directory: File? = null
    private var log: DiagnosticLog? = null
    private var process: java.lang.Process? = null
    private var started = false
    private var session = ""
    private val redactor = DiagnosticRedactor()
    fun registerSecret(secret: String) = redactor.register(secret)
    @Synchronized fun start(context: Context) {
        if (started) return
        started = true
        val time = System.currentTimeMillis()
        session = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(time)) + "-" + UUID.randomUUID().toString().take(8)
        directory = File(context.filesDir, "diagnostics")
        mutable.value = CaptureState(session = session)
        scope.launch {
            try {
                log = DiagnosticLog(directory!!, session, """
                    Coding Sachet app-only Logcat
                    version=${BuildConfig.VERSION_NAME} build=${BuildConfig.VERSION_CODE} revision=${BuildConfig.BUILD_REVISION}
                    android=${Build.VERSION.SDK_INT} abi=${BuildConfig.RUNTIME_ABI} codex=0.174.0
                    startedAt=$time session=$session uid=${Process.myUid()} pid=${Process.myPid()}
                    scope=application-uid-including-runtime-children buffers=main,system,crash priorities=all
                    bodies=diagnostic-messages; known-credentials=redacted; protocol-bodies=excluded
                """.trimIndent())
                val policy = LogcatPolicy(Process.myUid(), Process.myPid(), time, session, redactor)
                val child = ProcessBuilder("/system/bin/logcat", "-b", "main", "-b", "system", "-b", "crash",
                    "--uid=${Process.myUid()}", "-T", String.format(Locale.US, "%.6f", time / 1000.0),
                    "-v", "threadtime,epoch,uid,usec,printable", "*:V").start()
                process = child
                val errors = scope.launch {
                    readDiagnosticLines(child.errorStream) { line ->
                        runCatching { log?.append("[logcat stderr] ${redactor.redact(line)}") }
                    }
                }
                event("app_start")
                val handshake = scope.launch {
                    delay(6000)
                    if (!state.value.recording && state.value.error == null) fail("Logcat tidak mengonfirmasi awal sesi", "stage=logcat; handshake=timeout")
                }
                val flusher = scope.launch {
                    while (isActive && state.value.error == null) {
                        delay(500)
                        try { log?.flush() } catch (e: Exception) { fail("Penyimpanan Logcat gagal", "stage=storage; type=${e.javaClass.simpleName}") }
                    }
                }
                try {
                    child.inputStream.bufferedReader().use { reader ->
                        val chunk = CharArray(4096); val line = StringBuilder(); var dropped = false
                        while (isActive) {
                            val count = reader.read(chunk); if (count < 0) break
                            for (i in 0 until count) {
                                val c = chunk[i]
                                if (c == '\n') {
                                    if (!dropped) policy.accept(line.toString())?.let { safe ->
                                        log?.append(safe)
                                        if (safe.contains("\"event\":\"app_start\"")) {
                                            mutable.update { if (it.error == null) CaptureState("Merekam Logcat APK", true, session = session) else it }
                                        }
                                    }
                                    line.setLength(0); dropped = false
                                } else if (line.length < 16_384) line.append(c) else dropped = true
                            }
                        }
                    }
                    if (state.value.error == null) fail("Pembaca Logcat berhenti", "stage=logcat; exit=${child.waitFor()}")
                } finally { handshake.cancel(); flusher.cancel(); child.destroy(); errors.cancel(); log?.flush() }
            } catch (e: Exception) { fail("Logcat APK tidak dapat direkam", "stage=logcat; type=${e.javaClass.simpleName}") }
        }
    }
    private fun fail(message: String, debug: String) {
        mutable.value = CaptureState("Logcat gagal", error = "$message\n$debug", session = session)
        process?.destroy()
        runCatching { log?.append("[capture_error: $debug]"); log?.flush() }
    }
    fun event(name: String, stage: String? = null, method: String? = null, code: Int? = null, durationMs: Long? = null, screen: String? = null, count: Int? = null) {
        if (name !in LogcatPolicy.EVENTS) return
        Log.i("SachetEvent", buildJsonObject {
            put("session", session); put("event", name)
            stage?.takeIf { it in LogcatPolicy.STAGES }?.let { put("stage", it) }
            method?.takeIf { it in LogcatPolicy.METHODS }?.let { put("method", it) }
            code?.let { put("code", it) }; durationMs?.let { put("durationMs", it) }
            screen?.takeIf { it in LogcatPolicy.SCREENS }?.let { put("screen", it) }; count?.let { put("count", it) }
        }.toString())
    }
    fun turnEvent(metadata: JsonObject) {
        // Apply the same allowlist before writing to Logcat as when exporting to disk.
        val payload = JsonObject(metadata + ("session" to JsonPrimitive(session)))
        val policy = LogcatPolicy(Process.myUid(), Process.myPid(), 0, session)
        val body = policy.sanitize(payload) ?: return
        Log.i("SachetEvent", JsonObject(body + ("session" to JsonPrimitive(session))).toString())
    }
    fun error(error: Throwable, stage: String = "native") {
        event("operation_error", stage, (error as? RpcFailure)?.method, (error as? RpcFailure)?.code)
        diagnosticExceptionLines(error, redactor).forEach { Log.e("SachetCrash", it) }
    }
    fun runtimeLine(line: String) {
        // Redact before Android's per-record size limit can split a credential.
        val safe = redactor.redact(line)
        diagnosticUtf8Chunks(safe).forEach { Log.i("SachetRuntime", it) }
    }
    fun files(): List<File> = directory?.listFiles().orEmpty().filter { it.extension == "log" }.sortedByDescending { it.name }
    suspend fun read(file: File): String = withContext(Dispatchers.IO) {
        require(file in files()); log?.flush(); redactor.redact(file.readText())
    }
    suspend fun shareFile(file: File): File = withContext(Dispatchers.IO) {
        val text = read(file)
        val shared = File(directory, "shared").apply { check(isDirectory || mkdirs()) }
        File(shared, "coding-sachet.log").apply { writeText(text) }
    }
    suspend fun flush() = withContext(Dispatchers.IO) { log?.flush() }
}

class SachetApplication : Application() {
    override fun onCreate() { super.onCreate(); AppDiagnostics.start(this) }
}
