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
                    bodies=metadata-and-stack-frames; conversation-and-credentials=excluded
                """.trimIndent())
                val policy = LogcatPolicy(Process.myUid(), Process.myPid(), time, session)
                val child = ProcessBuilder("/system/bin/logcat", "-b", "main", "-b", "crash",
                    "--uid=${Process.myUid()}", "--pid=${Process.myPid()}", "-T", String.format(Locale.US, "%.6f", time / 1000.0),
                    "-v", "threadtime,epoch,uid,usec,printable", "SachetEvent:I", "SachetCrash:E", "AndroidRuntime:E", "*:S")
                    .redirectErrorStream(true).start()
                process = child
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
                } finally { handshake.cancel(); flusher.cancel(); child.destroy(); log?.flush() }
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
        // Never pass Throwable to Android Log: its message may contain credentials or transcript text.
        Log.e("SachetCrash", error.javaClass.name)
        error.stackTrace.take(32).forEach { Log.e("SachetCrash", "at $it") }
    }
    fun files(): List<File> = directory?.listFiles().orEmpty().filter { it.extension == "log" }.sortedByDescending { it.name }
    suspend fun read(file: File): String = withContext(Dispatchers.IO) {
        require(file in files()); log?.flush(); file.readText()
    }
    suspend fun flush() = withContext(Dispatchers.IO) { log?.flush() }
}

class SachetApplication : Application() {
    override fun onCreate() { super.onCreate(); AppDiagnostics.start(this) }
}
