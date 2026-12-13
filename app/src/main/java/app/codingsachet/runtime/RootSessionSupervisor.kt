package app.codingsachet.runtime

import android.os.Process as AndroidProcess
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.codingsachet.core.RootStatus
import app.codingsachet.core.RuntimeAccess
import app.codingsachet.core.RuntimePrivilege
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit

internal object RootHandshake {
    data class Identity(val pid: Long, val startTime: Long)

    fun parse(line: String, token: String): Identity {
        val fields = line.split(':')
        if (fields.size >= 3 && fields[0] == "FAIL" && fields[1] == token) {
            throw IOException("Root preflight gagal (status ${fields[2].take(4)})")
        }
        check(fields.size == 6 && fields[0] == "HELLO" && fields[1] == token) { "Root handshake tidak cocok" }
        check(fields[2] == "0" && fields[3] == "0") { "Root launcher bukan UID/EUID 0" }
        val pid = fields[4].toLongOrNull()?.takeIf { it > 1 } ?: error("PID root child tidak valid")
        val start = fields[5].toLongOrNull()?.takeIf { it > 0 } ?: error("Start time root child tidak valid")
        return Identity(pid, start)
    }
}

internal object RootSessionTermination {
    fun stopOrRecover(stop: () -> Unit, recover: () -> Unit) {
        try { stop() } catch (failure: Throwable) {
            try { recover() } catch (recovery: Throwable) {
                failure.addSuppressed(recovery)
                throw failure
            }
        }
    }

    fun <T> finish(sync: () -> Unit, stop: () -> T): T {
        var syncFailure: Throwable? = null
        try { sync() } catch (failure: Throwable) { syncFailure = failure }
        val result = try { stop() } catch (failure: Throwable) {
            syncFailure?.let(failure::addSuppressed)
            throw failure
        }
        syncFailure?.let { throw it }
        return result
    }
}

internal class RootControlExchange {
    private val lock = Any()
    fun <T> run(action: () -> T): T = synchronized(lock) { action() }
}

/** Owns one approved `su` process per Codex session; it is never a public root command runner. */
class RootSessionSupervisor(
    private val sessionRoot: File,
    private val managedRoots: List<File>,
    private val appUid: Int,
    private val appGid: Int = appUid,
    private val ownershipHelper: File = File("/unavailable/libsachet_ownership.so"),
) {
    private data class Session(
        val process: SupervisedProcess,
        val directory: File,
        val token: String,
        val childPid: Long,
        val childStart: Long,
        val controlIn: File,
        val ownershipScript: File,
        val journal: RootSessionJournal,
        val grant: RootGrant,
        val exchange: RootControlExchange = RootControlExchange(),
    )

    private val sessions = WeakHashMap<Process, Session>()
    @Volatile private var access = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.NOT_CHECKED)

    fun start(spec: RuntimeLaunchSpec, grant: RootGrant): Process {
        require(spec.privilege == RuntimePrivilege.ROOT) { "Root supervisor membutuhkan root launch spec" }
        require(grant.hostUid == 0 && grant.suPath.isFile && grant.suPath.canExecute()) { "Root grant tidak valid" }
        val key = spec.environment[API_KEY] ?: error("Root runtime membutuhkan API key melalui stdin")
        require(key.none { it == '\u0000' || it == '\r' || it == '\n' }) { "API key tidak boleh memuat kontrol baris" }
        val appStart = procStartTime(AndroidProcess.myPid().toLong()) ?: error("Identitas proses APK tidak tersedia")
        recoverPending(grant)
        val directory = createSessionDirectory()
        val token = UUID.randomUUID().toString()
        val controlIn = File(directory, "control.in")
        val controlOut = File(directory, "control.out")
        val rpcOut = File(directory, "rpc.out")
        val script = File(directory, "launch.sh")
        val ownershipScript = File(directory, "sync-ownership.sh")
        val journal = RootSessionJournal(directory, RootSessionRecord(token, AndroidProcess.myPid().toLong(), appStart, managedRoots))
        var journalWritten = false
        var cleanupConfirmed = false
        try {
            createFifo(controlIn)
            createFifo(controlOut)
            createFifo(rpcOut)
            // Hold the FIFO open across bootstrap. The child must never block before it can
            // publish HELLO; the dummy writer is closed immediately after a real reader is open.
            val rpcBootstrapFd = Os.open(rpcOut.absolutePath, OsConstants.O_RDWR or OsConstants.O_NONBLOCK, 0)
            journal.write()
            journalWritten = true
            ownershipScript.writeText(RuntimeOwnership.helperScript(managedRoots, appUid, appGid, ownershipHelper), Charsets.UTF_8)
            Os.chmod(ownershipScript.absolutePath, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
            script.writeText(bootstrapScript(spec, token, controlIn, controlOut, rpcOut, AndroidProcess.myPid(), appStart, ownershipScript), Charsets.UTF_8)
            check(Os.chmod(script.absolutePath, OsConstants.S_IRUSR or OsConstants.S_IWUSR or OsConstants.S_IXUSR) == Unit) {
                "Gagal mengunci root launcher"
            }
            val command = "SACHET_PROCESS_TOKEN=${RuntimeLaunchSpec.shellQuote(token)} /system/bin/sh ${RuntimeLaunchSpec.shellQuote(script.absolutePath)}"
            val builder = ProcessBuilder(grant.suPath.absolutePath, "-c", command)
                .redirectErrorStream(false)
                .redirectOutput(File("/dev/null")) // su banners can never enter the JSON-RPC stream.
            builder.environment().remove(API_KEY)
            builder.environment().remove(PROCESS_TOKEN)
            val launched = try { builder.start() } catch (failure: Throwable) {
                runCatching { Os.close(rpcBootstrapFd) }
                cleanupConfirmed = true // No su process exists to have launched a guest child.
                throw failure
            }
            try {
                // Secrets are sent before any JSON-RPC input, never written to the bootstrap script.
                val credentials = listOf(key) + listOfNotNull(spec.environment[SEARCH_KEY])
                launched.outputStream.write(credentials.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8))
                launched.outputStream.flush()
                val hello = readControlLine(controlOut, launched, START_TIMEOUT_MS)
                val identity = RootHandshake.parse(hello, token)
                val rpcReaderFd = Os.open(rpcOut.absolutePath, OsConstants.O_RDONLY, 0)
                Os.close(rpcBootstrapFd)
                val process = SupervisedProcess(launched, rpcReaderFd)
                val liveJournal = RootSessionJournal(directory, RootSessionRecord(token, AndroidProcess.myPid().toLong(), appStart, managedRoots, identity.pid, identity.startTime))
                // Atomically replace the bootstrap record. There must never be a window where
                // a running root child has no durable recovery identity.
                liveJournal.write()
                synchronized(sessions) {
                    sessions[process] = Session(process, directory, token, identity.pid, identity.startTime, controlIn, ownershipScript, liveJournal, grant)
                }
                access = RuntimeAccess(RuntimePrivilege.ROOT, RootStatus.GRANTED, "root supervisor aktif")
                return process
            } catch (failure: Throwable) {
                runCatching { Os.close(rpcBootstrapFd) }
                // A partial bootstrap has not been exposed to the engine and therefore cannot
                // have received a user turn. Ask its private control channel to clean up first.
                val stopped = runCatching {
                    writeControl(controlIn, "STOP:$token")
                    readControlLine(controlOut, launched, TERMINATE_TIMEOUT_MS) == "STOPPED:$token"
                }.getOrDefault(false)
                val exited = runCatching { launched.waitFor(TERMINATE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
                cleanupConfirmed = stopped && exited
                throw failure
            }
        } catch (failure: Throwable) {
            if (!journalWritten || cleanupConfirmed) directory.deleteRecursively()
            access = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.INCOMPATIBLE, "root launcher tidak kompatibel")
            throw failure
        }
    }

    /** Waits for the task-5 ownership helper to acknowledge a completed synchronization. */
    fun syncOwnership(process: Process) {
        val session = synchronized(sessions) { sessions[process] }
            ?: error("Root session tidak terdaftar")
        session.exchange.run {
        check(session.process === process && process.isAlive) { "Root session tidak aktif" }
        writeControl(session.controlIn, "SYNC_OWNERSHIP:${session.token}")
        when (readControlLine(File(session.directory, "control.out"), process, TERMINATE_TIMEOUT_MS)) {
            "OWNERSHIP_SYNCED:${session.token}" -> Unit
            "OWNERSHIP_FAILED:${session.token}" -> throw IOException("Sinkronisasi ownership gagal; file aplikasi tidak dibuka")
            else -> throw IOException("Respons sinkronisasi ownership tidak cocok")
        }
        }
    }

    fun terminate(process: Process) {
        val session = synchronized(sessions) { sessions[process] }
            ?: error("Root session tidak terdaftar")
        session.exchange.run {
        try {
            RootSessionTermination.stopOrRecover(
                stop = {
                    writeControl(session.controlIn, "STOP:${session.token}")
                    check(readControlLine(File(session.directory, "control.out"), process, TERMINATE_TIMEOUT_MS) == "STOPPED:${session.token}") {
                        "Root supervisor tidak mengonfirmasi penghentian sesi"
                    }
                    check(process.waitFor(TERMINATE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        "Root supervisor tidak mengonfirmasi penghentian sesi"
                    }
                    session.process.closeRpcInput()
                },
                recover = {
                    recoverPending(session.grant)
                    check(process.waitFor(TERMINATE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        "Root recovery belum menghentikan launcher"
                    }
                    session.process.closeRpcInput()
                },
            )
            session.journal.clear()
            check(session.directory.deleteRecursively()) { "Direktori root session tidak dapat dibersihkan" }
            access = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.GRANTED, "izin root tersedia; sesi tidak aktif")
        } catch (failure: Throwable) {
            // Keep the journal/FIFOs available to the app-death watchdog; deleting them here could
            // strand root descendants with no remaining control channel.
            access = RuntimeAccess(RuntimePrivilege.APP_UID, RootStatus.REVOKED, "pembersihan root session gagal")
            throw failure
        } finally {
            synchronized(sessions) { sessions.remove(process) }
        }
        }
    }

    fun currentAccess(): RuntimeAccess = access

    private fun createSessionDirectory(): File {
        check(sessionRoot.exists() || sessionRoot.mkdirs()) { "Direktori root session tidak tersedia" }
        val directory = File(sessionRoot, UUID.randomUUID().toString())
        check(directory.mkdir()) { "Gagal membuat direktori root session" }
        Os.chmod(directory.absolutePath, OsConstants.S_IRUSR or OsConstants.S_IWUSR or OsConstants.S_IXUSR)
        return directory
    }

    fun hasPendingRecovery(): Boolean {
        if (!sessionRoot.exists()) return false
        check(sessionRoot.isDirectory && !java.nio.file.Files.isSymbolicLink(sessionRoot.toPath())) {
            "Direktori pemulihan root tidak valid"
        }
        val entries = sessionRoot.listFiles() ?: error("Direktori pemulihan root tidak dapat dibaca")
        return entries.any { File(it, "journal").exists() }
    }

    fun recoverPending(grant: RootGrant) {
        if (!sessionRoot.exists()) return
        check(sessionRoot.isDirectory && !java.nio.file.Files.isSymbolicLink(sessionRoot.toPath())) {
            "Direktori pemulihan root tidak valid"
        }
        val entries = sessionRoot.listFiles() ?: error("Direktori pemulihan root tidak dapat dibaca")
        entries.filter { it.isDirectory }.forEach { directory ->
            val journalFile = File(directory, "journal")
            if (!journalFile.isFile) return@forEach
            val record = RootSessionJournal.read(journalFile)
            val script = File(directory, "recover.sh")
            check(record.managedRoots == managedRoots) { "Root journal tidak sesuai direktori aplikasi" }
            script.writeText(RootSessionJournal.recoveryScript(record, appUid, appGid, ownershipHelper), Charsets.UTF_8)
            Os.chmod(script.absolutePath, OsConstants.S_IRUSR or OsConstants.S_IWUSR or OsConstants.S_IXUSR)
            val process = ProcessBuilder(grant.suPath.absolutePath, "-c", "/system/bin/sh ${RuntimeLaunchSpec.shellQuote(script.absolutePath)}")
                .redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
            RootRecoveryWait.await(process, TERMINATE_TIMEOUT_MS)
            check(journalFile.delete()) { "Journal root tidak dapat dihapus" }
            check(directory.deleteRecursively()) { "Recovery root tidak dapat dibersihkan" }
        }
    }

    private fun createFifo(file: File) {
        Os.mkfifo(file.absolutePath, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        Os.chmod(file.absolutePath, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
    }

    private fun readControlLine(file: File, process: Process, timeoutMs: Long): String {
        val fd = Os.open(file.absolutePath, OsConstants.O_RDWR or OsConstants.O_NONBLOCK, 0)
        val bytes = ByteArray(512)
        val line = StringBuilder()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        try {
            while (System.nanoTime() < deadline) {
                try {
                    val count = Os.read(fd, bytes, 0, bytes.size)
                    for (index in 0 until count) {
                        val value = bytes[index].toInt() and 0xff
                        if (value == '\n'.code) return line.toString()
                        if (value !in 0x20..0x7e || line.length >= 500) throw IOException("Handshake root tidak valid")
                        line.append(value.toChar())
                    }
                } catch (error: ErrnoException) {
                    if (error.errno != OsConstants.EAGAIN) throw error
                }
                RootControlRead.completed(line.toString(), process.isAlive)?.let { return it }
                Thread.sleep(10)
            }
            throw IOException("Root handshake timeout")
        } finally {
            Os.close(fd)
        }
    }

    private fun writeControl(file: File, message: String) {
        require(message.matches(Regex("(?:STOP|SYNC_OWNERSHIP):[0-9a-fA-F-]{36}"))) { "Perintah kontrol tidak valid" }
        val fd = Os.open(file.absolutePath, OsConstants.O_WRONLY or OsConstants.O_NONBLOCK, 0)
        try { Os.write(fd, (message + "\n").toByteArray(Charsets.US_ASCII), 0, message.length + 1) }
        finally { Os.close(fd) }
    }

    private fun procStartTime(pid: Long): Long? = runCatching {
        val stat = File("/proc/$pid/stat").readText()
        val fieldsAfterComm = stat.substringAfterLast(") ").trim().split(Regex("\\s+"))
        fieldsAfterComm[19].toLong()
    }.getOrNull()

        private class SupervisedProcess(private val root: Process, private val rpcReaderFd: FileDescriptor) : Process() {
            @Volatile private var input: FileInputStream? = null
            override fun getOutputStream(): OutputStream = root.outputStream
            override fun getInputStream(): FileInputStream = input ?: synchronized(this) {
                input ?: FileInputStream(rpcReaderFd).also { input = it }
            }
        override fun getErrorStream() = root.errorStream
        override fun waitFor(): Int = root.waitFor()
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = root.waitFor(timeout, unit)
        override fun exitValue(): Int = root.exitValue()
        override fun destroy() { root.destroy() }
        override fun destroyForcibly(): Process { root.destroyForcibly(); return this }
        override fun isAlive(): Boolean = root.isAlive
        fun closeRpcInput() { runCatching { input?.close() }; input = null }
    }

    companion object {
        private const val API_KEY = "SACHET_API_KEY"
        private const val SEARCH_KEY = "BRAVE_API_KEY"
        private const val PROCESS_TOKEN = "SACHET_PROCESS_TOKEN"
        private const val START_TIMEOUT_MS = 10_000L
        // Includes process scans, the TERM grace period and bounded metadata repair.
        private const val TERMINATE_TIMEOUT_MS = 30_000L

        fun rootArgv(base: List<String>, guest: File): List<String> {
            require(base.isNotEmpty())
            val args = base.toMutableList()
            val insertAt = args.indexOf("-w").takeIf { it >= 0 } ?: 0
            if (!args.windowed(2).any { it == listOf("-b", "/:/host") }) args.addAll(insertAt, listOf("-b", "/:/host"))
            listOf("system", "apex", "linkerconfig", "vendor", "product", "system_ext", "odm").forEach { name ->
                val path = File("/$name")
                if (path.exists() && !args.windowed(2).any { it == listOf("-b", "/$name") }) args.addAll(insertAt, listOf("-b", "/$name"))
            }
            return args
        }

        /** Testable script builder. Production passes all three private FIFO paths explicitly. */
        fun bootstrapScript(spec: RuntimeLaunchSpec, token: String): String = bootstrapScript(
            spec, token, File("/private/control.in"), File("/private/control.out"), File("/private/rpc.out"), 1, 1, File("/private/sync-ownership.sh"))

        internal fun bootstrapScript(
            spec: RuntimeLaunchSpec,
            token: String,
            controlIn: File,
            controlOut: File,
            rpcOut: File,
            appPid: Int,
            appStart: Long,
            ownershipScript: File,
        ): String {
            require(token.matches(Regex("[0-9a-fA-F-]{36}"))) { "Token sesi tidak valid" }
            require(spec.privilege == RuntimePrivilege.ROOT)
            val work = spec.argv.indexOf("-w")
            require(work >= 0 && work + 1 < spec.argv.size) { "Argumen PRoot tidak memiliki working directory" }
            val prefixArgs = spec.argv.take(work + 2)
            val proot = spec.argv.first()
            val env = spec.environment.filterKeys {
                it !in setOf(API_KEY, SEARCH_KEY, PROCESS_TOKEN, "SACHET_BROWSER_SOCKET", "SACHET_BROWSER_TOKEN") && !it.startsWith("GIT_CONFIG_")
            } + mapOf(
                "GIT_CONFIG_COUNT" to "2",
                "GIT_CONFIG_KEY_0" to "safe.directory", "GIT_CONFIG_VALUE_0" to "/workspace",
                "GIT_CONFIG_KEY_1" to "safe.directory", "GIT_CONFIG_VALUE_1" to "/workspace/*",
            )
            val assignments = (env + (PROCESS_TOKEN to token)).entries.joinToString(" ") { (name, value) ->
                require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")))
                "$name=${RuntimeLaunchSpec.shellQuote(value)}"
            }
            fun command(args: List<String>) = (if (assignments.isBlank()) "" else "$assignments ") +
                args.joinToString(" ") { RuntimeLaunchSpec.shellQuote(it) }
            val marker = command(prefixArgs + "/bin/true")
            val version = command(prefixArgs + "/usr/local/bin/codex" + "--version")
            val actual = command(spec.argv)
            val readSearchKey = if (SEARCH_KEY in spec.environment) {
                "IFS= read -r $SEARCH_KEY || { report_failure 125; exit 125; }\nexport $SEARCH_KEY"
            } else "unset $SEARCH_KEY"
            return """#!/system/bin/sh
set -u
token=${RuntimeLaunchSpec.shellQuote(token)}
control_in=${RuntimeLaunchSpec.shellQuote(controlIn.absolutePath)}
control_out=${RuntimeLaunchSpec.shellQuote(controlOut.absolutePath)}
rpc_out=${RuntimeLaunchSpec.shellQuote(rpcOut.absolutePath)}
ownership_script=${RuntimeLaunchSpec.shellQuote(ownershipScript.absolutePath)}
app_pid=$appPid
app_start=$appStart
owner_pid=$$
failure_sent=0
report_failure() {
  status=${'$'}1
  if [ "${'$'}failure_sent" = 0 ]; then
    failure_sent=1
    printf 'FAIL:%s:%s\n' "${'$'}token" "${'$'}status" > "${'$'}control_out" 2>/dev/null
  fi
}

uid=${'$'}(/system/bin/id -u 2>/dev/null) || { report_failure 126; exit 126; }
ruid=${'$'}(/system/bin/id -ru 2>/dev/null) || { report_failure 126; exit 126; }
[ "${'$'}uid" = 0 ] && [ "${'$'}ruid" = 0 ] || { report_failure 126; exit 126; }
IFS= read -r SACHET_API_KEY || { report_failure 125; exit 125; }
cr=${'$'}(/system/bin/printf '\r')
case "${'$'}SACHET_API_KEY" in *"${'$'}cr"*) report_failure 125; exit 125;; esac
export SACHET_API_KEY
$readSearchKey
exec 3<&0
proc_start() {
  [ -r "/proc/${'$'}1/stat" ] || return 1
  stat=${'$'}(/system/bin/cat "/proc/${'$'}1/stat" 2>/dev/null) || return 1
  rest=${'$'}{stat##*) }
  set -- ${'$'}rest
  printf '%s' "${'$'}{20-}"
}
has_token() {
  env=${'$'}(/system/bin/tr '\000' '\n' < "${'$'}1/environ" 2>/dev/null) || return 1
  case "
${'$'}env
" in *"
SACHET_PROCESS_TOKEN=${'$'}token
"*) return 0;; esac
  return 1
}
signal_session() {
  signal=${'$'}1
  for proc in /proc/[0-9]*; do
    pid=${'$'}{proc##*/}
    [ "${'$'}pid" = "${'$'}owner_pid" ] && continue
    [ "${'$'}pid" = "${'$'}{worker_pid-}" ] && continue
    [ "${'$'}pid" = "${'$'}{watchdog-}" ] && continue
    [ "${'$'}pid" = "${'$'}{controller-}" ] && continue
    before=${'$'}(proc_start "${'$'}pid") || continue
    has_token "${'$'}proc" || continue
    after=${'$'}(proc_start "${'$'}pid") || continue
    [ "${'$'}before" = "${'$'}after" ] || continue
    /system/bin/kill -"${'$'}signal" "${'$'}pid" 2>/dev/null || true
  done
}
session_has_writers() {
  for proc in /proc/[0-9]*; do
    pid=${'$'}{proc##*/}
    [ "${'$'}pid" = "${'$'}owner_pid" ] && continue
    [ "${'$'}pid" = "${'$'}{worker_pid-}" ] && continue
    [ "${'$'}pid" = "${'$'}{watchdog-}" ] && continue
    [ "${'$'}pid" = "${'$'}{controller-}" ] && continue
    before=${'$'}(proc_start "${'$'}pid") || continue
    has_token "${'$'}proc" || continue
    stat=${'$'}(/system/bin/cat "${'$'}proc/stat" 2>/dev/null) || continue
    rest=${'$'}{stat##*) }
    state=${'$'}{rest%% *}
    after=${'$'}(proc_start "${'$'}pid") || continue
    [ "${'$'}before" = "${'$'}after" ] || continue
    case "${'$'}state" in Z|X) continue;; esac
    return 0
  done
  return 1
}
confirm_stopped() {
  attempts=0
  while session_has_writers; do
    attempts=${'$'}((attempts + 1))
    [ "${'$'}attempts" -lt 5 ] || return 1
    /system/bin/sleep 0.1
  done
}
app_alive() {
  current=${'$'}(proc_start "${'$'}app_pid") || return 1
  [ "${'$'}current" = "${'$'}app_start" ]
}
watch_app() {
  worker_pid=${'$'}{BASHPID:?}
  while app_alive; do
    [ ! -f "${'$'}control_in.stopping" ] || return 0
    /system/bin/sleep 1
  done
  : > "${'$'}control_in.app-dead"
  signal_session TERM
  /system/bin/sleep 2
  signal_session KILL
  # The owner reaps this worker before running the final metadata helper.
  # Killing the owner here would interrupt that helper and orphan its children.
  return 0
}
control_loop() {
  worker_pid=${'$'}{BASHPID:?}
  while :; do
    while IFS= read -r message; do
      case "${'$'}message" in
        "STOP:${'$'}token")
          : > "${'$'}control_in.stopping"
          signal_session TERM
          /system/bin/sleep 2
          signal_session KILL
          if ! confirm_stopped; then
            printf 'CLEANUP_FAILED:%s\n' "${'$'}token" > "${'$'}control_out" 2>/dev/null
            return 125
          fi
          if ! /system/bin/sh "${'$'}ownership_script"; then
            printf 'OWNERSHIP_FAILED:%s\n' "${'$'}token" > "${'$'}control_out" 2>/dev/null
            return 125
          fi
          printf 'STOPPED:%s\n' "${'$'}token" > "${'$'}control_out" 2>/dev/null
          return 0
          ;;
        "SYNC_OWNERSHIP:${'$'}token")
          # Quiesce tagged writers before walking pinned metadata descriptors.
          # A second pass catches children forked during the first scan.
          signal_session STOP
          signal_session STOP
          if /system/bin/sh "${'$'}ownership_script"; then
            signal_session CONT
            printf 'OWNERSHIP_SYNCED:%s\n' "${'$'}token" > "${'$'}control_out" 2>/dev/null
          else
            signal_session CONT
            printf 'OWNERSHIP_FAILED:%s\n' "${'$'}token" > "${'$'}control_out" 2>/dev/null
          fi
          ;;
        *) return 125 ;;
      esac
    done < "${'$'}control_in"
  done
}
watch_app &
watchdog=${'$'}!
control_loop &
controller=${'$'}!
${version} >/dev/null || { report_failure 126; /system/bin/kill "${'$'}controller" "${'$'}watchdog" 2>/dev/null || true; exit 126; }
${marker} >/dev/null || { report_failure 126; /system/bin/kill "${'$'}controller" "${'$'}watchdog" 2>/dev/null || true; exit 126; }
${actual} <&3 > "${'$'}rpc_out" &
child=${'$'}!
start=${'$'}(proc_start "${'$'}child") || { report_failure 126; signal_session KILL; exit 126; }
if ! has_token "/proc/${'$'}child"; then report_failure 126; signal_session KILL; exit 126; fi
printf 'HELLO:%s:%s:%s:%s:%s\n' "${'$'}token" "${'$'}uid" "${'$'}ruid" "${'$'}child" "${'$'}start" > "${'$'}control_out"
wait "${'$'}child"
status=${'$'}?
if [ -f "${'$'}control_in.stopping" ]; then
  # The controller owns STOP cleanup. A second cleanup would kill its metadata
  # helper, which inherits the token, before the acknowledgement can be sent.
  wait "${'$'}controller"
  status=${'$'}?
  /system/bin/kill "${'$'}watchdog" 2>/dev/null || true
  wait "${'$'}watchdog" 2>/dev/null || true
  signal_session KILL
  confirm_stopped || status=125
  exit "${'$'}status"
fi
if [ -f "${'$'}control_in.app-dead" ]; then wait "${'$'}watchdog" 2>/dev/null || true; fi
signal_session TERM
/system/bin/sleep 2
signal_session KILL
if confirm_stopped; then
  if ! /system/bin/sh "${'$'}ownership_script"; then status=125; fi
else
  status=125
fi
/system/bin/kill "${'$'}controller" "${'$'}watchdog" 2>/dev/null || true
wait "${'$'}controller" "${'$'}watchdog" 2>/dev/null || true
signal_session KILL
confirm_stopped || status=125
exit "${'$'}status"
""".trimIndent() + "\n"
        }
    }
}

internal object RootControlRead {
    fun completed(buffer: String, processAlive: Boolean): String? {
        if ('\n' in buffer) return buffer.substringBefore('\n')
        if (!processAlive) throw IOException("su berhenti sebelum respons kontrol lengkap")
        return null
    }
}
