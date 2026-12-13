package app.codingsachet.runtime

import java.io.FileOutputStream
import java.io.File

/** Mutable guest home/temp and host PRoot scratch are independent of installed payloads. */
internal class RuntimeWritablePaths(filesDirectory: File) {
    private val base = File(filesDirectory, "runtime-writable")
    val home = File(base, "home")
    val temporary = File(base, "tmp")
    val proot = File(base, "proot")
    val roots = listOf(home, temporary, proot)
    val bindArguments get() = listOf("-b", "${home.path}:/root", "-b", "${temporary.path}:/tmp")

    fun prepare() {
        roots.forEach { check(it.isDirectory || it.mkdirs()) { "Direktori runtime writable tidak tersedia" } }
    }
}

internal object RootRecoveryWait {
    fun await(process: Process, timeoutMs: Long) {
        if (!process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
            error("Recovery root timeout")
        }
        check(process.exitValue() == 0) { "Recovery root gagal" }
    }
}

/** Builds a root-only, credential-free helper for the APK's fixed managed paths. */
internal object RuntimeOwnership {
    fun helperScript(managedRoots: List<File>, appUid: Int, appGid: Int, helper: File = File("/unavailable/libsachet_ownership.so")): String {
        require(managedRoots.isNotEmpty()) { "Tidak ada direktori terkelola" }
        require(appUid > 0 && appGid > 0) { "UID/GID aplikasi tidak valid" }
        val roots = managedRoots.map { root ->
            require(root.isAbsolute) { "Path relatif ditolak" }
            val path = root.absolutePath
            require(path.startsWith("/data/user/") || path.startsWith("/data/data/")) { "Path di luar data aplikasi ditolak" }
            require(path == root.normalizeAbsolutePath() && path != "/data" && !path.contains("/../") && !path.endsWith("/..")) {
                "Path terkelola tidak kanonis"
            }
            require(!path.startsWith("/host/") && path != "/host" && path != "/") { "Host/root path tidak boleh dikelola" }
            RuntimeLaunchSpec.shellQuote(path)
        }.distinct()
        require(roots.size == managedRoots.size) { "Path terkelola duplikat" }
        return buildString {
            appendLine("#!/system/bin/sh")
            appendLine("set -eu")
            val executable = RuntimeLaunchSpec.shellQuote(helper.absolutePath)
            appendLine("[ -f $executable ] && [ -x $executable ] || exit 1")
            appendLine("exec $executable $appUid $appGid ${roots.joinToString(" ")}")
        }
    }

    private fun File.normalizeAbsolutePath(): String {
        val path = absolutePath
        require(path.startsWith("/") && path.drop(1).split('/').all { it.isNotEmpty() && it != "." && it != ".." }) {
            "Komponen path tidak valid"
        }
        return absolutePath
    }
}

data class RootSessionRecord(
    val token: String,
    val appPid: Long,
    val appStart: Long,
    val managedRoots: List<File>,
    val childPid: Long? = null,
    val childStart: Long? = null,
)

/** Durable identity only; credentials and guest payload data never enter this journal. */
class RootSessionJournal(private val directory: File, private val record: RootSessionRecord) {
    val file: File get() = File(directory, "journal")

    fun write() {
        validate(record)
        require(directory.exists() || directory.mkdirs()) { "Direktori journal tidak tersedia" }
        val temporary = File(directory, "journal.new")
        FileOutputStream(temporary).use { output ->
            output.write(serialize(record).toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        check(temporary.renameTo(file)) { "Journal root tidak dapat diaktifkan" }
    }

    fun clear() {
        if (file.exists()) check(file.delete()) { "Journal root tidak dapat dihapus" }
        File(directory, "journal.new").delete()
    }

    companion object {
        private val tokenPattern = Regex("[0-9a-fA-F-]{36}")

        fun read(file: File): RootSessionRecord {
            val values = linkedMapOf<String, MutableList<String>>()
            file.readLines(Charsets.UTF_8).forEach { line ->
                val separator = line.indexOf('=')
                require(separator > 0 && line.indexOf('=', separator + 1) < 0) { "Journal root rusak" }
                val key = line.substring(0, separator)
                require(key in setOf("version", "token", "appPid", "appStart", "managedRoot", "childPid", "childStart")) { "Field journal root tidak dikenal" }
                values.getOrPut(key) { mutableListOf() }.add(line.substring(separator + 1))
            }
            require(values["version"] == listOf("1")) { "Versi journal root tidak didukung" }
            val token = values.single("token").also { require(tokenPattern.matches(it)) { "Token journal root tidak valid" } }
            val appPid = values.single("appPid").toLongOrNull()?.takeIf { it > 1 } ?: error("PID APK pada journal tidak valid")
            val appStart = values.single("appStart").toLongOrNull()?.takeIf { it > 0 } ?: error("Start APK pada journal tidak valid")
            val roots = values["managedRoot"].orEmpty().map { File(it).also { root -> validateRoot(root) } }
            require(roots.isNotEmpty() && roots.distinct().size == roots.size) { "Root terkelola pada journal tidak valid" }
            val childPid = values.optionalSingle("childPid")?.toLongOrNull()?.takeIf { it > 1 }
            val childStart = values.optionalSingle("childStart")?.toLongOrNull()?.takeIf { it > 0 }
            require((childPid == null) == (childStart == null)) { "Identitas child journal tidak lengkap" }
            return RootSessionRecord(token, appPid, appStart, roots, childPid, childStart)
        }

        private fun serialize(record: RootSessionRecord) = buildString {
            appendLine("version=1")
            appendLine("token=${record.token}")
            appendLine("appPid=${record.appPid}")
            appendLine("appStart=${record.appStart}")
            record.managedRoots.forEach { appendLine("managedRoot=${it.absolutePath}") }
            record.childPid?.let { appendLine("childPid=$it") }
            record.childStart?.let { appendLine("childStart=$it") }
        }

        fun recoveryScript(record: RootSessionRecord, appUid: Int, appGid: Int, executable: File = File("/unavailable/libsachet_ownership.so")): String {
            validate(record)
            val token = RuntimeLaunchSpec.shellQuote(record.token)
            val pid = record.childPid ?: -1L
            val start = record.childStart ?: -1L
            val helper = RuntimeOwnership.helperScript(record.managedRoots, appUid, appGid, executable)
            return buildString {
                appendLine("#!/system/bin/sh")
                appendLine("set -eu")
                appendLine("pid=$pid")
                appendLine("expected_start=$start")
                appendLine("app_pid=${record.appPid}")
                appendLine("token=$token")
                appendLine("proc_start() {")
                appendLine("  [ -r \"/proc/\$1/stat\" ] || return 1")
                appendLine("  stat=\$(/system/bin/cat \"/proc/\$1/stat\") || return 1")
                appendLine("  rest=\${stat##*) }")
                appendLine("  set -- \$rest")
                appendLine("  printf '%s' \"\${20-}\"")
                appendLine("}")
                appendLine("stop_tagged() {")
                appendLine("  candidate=\$1")
                appendLine("  signal=\$2")
                appendLine("  before=\$(proc_start \"\$candidate\" 2>/dev/null || true)")
                appendLine("  [ -n \"\$before\" ] || return 0")
                appendLine("  env=\$(/system/bin/tr '\\000' '\\n' < \"/proc/\$candidate/environ\" 2>/dev/null || true)")
                appendLine("  case \"\n\$env\n\" in *\"\nSACHET_PROCESS_TOKEN=\$token\n\"*) ;; *) return 0;; esac")
                appendLine("  after=\$(proc_start \"\$candidate\" 2>/dev/null || true)")
                appendLine("  [ \"\$before\" = \"\$after\" ] || return 0")
                appendLine("  /system/bin/kill -\"\$signal\" \"\$candidate\" 2>/dev/null || true")
                appendLine("}")
                appendLine("for signal in TERM KILL; do")
                appendLine("if [ \"\$pid\" -gt 1 ] && [ \"\$(proc_start \"\$pid\" 2>/dev/null || true)\" = \"\$expected_start\" ]; then stop_tagged \"\$pid\" \"\$signal\"; fi")
                appendLine("for proc in /proc/[0-9]*; do")
                appendLine("  candidate=\${proc##*/}")
                appendLine("  [ \"\$candidate\" = \"\$app_pid\" ] && continue")
                appendLine("  stop_tagged \"\$candidate\" \"\$signal\"")
                appendLine("done")
                appendLine("[ \"\$signal\" != TERM ] || /system/bin/sleep 1")
                appendLine("done")
                appendLine("has_survivors() {")
                appendLine("  for proc in /proc/[0-9]*; do")
                appendLine("    candidate=\${proc##*/}")
                appendLine("    [ \"\$candidate\" = \"\$app_pid\" ] && continue")
                appendLine("    before=\$(proc_start \"\$candidate\" 2>/dev/null || true)")
                appendLine("    [ -n \"\$before\" ] || continue")
                appendLine("    env=\$(/system/bin/tr '\\000' '\\n' < \"\$proc/environ\" 2>/dev/null || true)")
                appendLine("    case \"\n\$env\n\" in *\"\nSACHET_PROCESS_TOKEN=\$token\n\"*) ;; *) continue;; esac")
                appendLine("    stat=\$(/system/bin/cat \"\$proc/stat\" 2>/dev/null) || continue")
                appendLine("    rest=\${stat##*) }; state=\${rest%% *}")
                appendLine("    after=\$(proc_start \"\$candidate\" 2>/dev/null || true)")
                appendLine("    [ \"\$before\" = \"\$after\" ] || continue")
                appendLine("    case \"\$state\" in Z|X) continue;; esac")
                appendLine("    return 0")
                appendLine("  done")
                appendLine("  return 1")
                appendLine("}")
                appendLine("attempts=0")
                appendLine("while has_survivors; do")
                appendLine("  attempts=\$((attempts + 1))")
                appendLine("  [ \"\$attempts\" -lt 5 ] || exit 125")
                appendLine("  /system/bin/sleep 0.1")
                appendLine("done")
                append(helper)
            }
        }

        private fun validate(record: RootSessionRecord) {
            require(tokenPattern.matches(record.token)) { "Token journal root tidak valid" }
            require(record.appPid > 1 && record.appStart > 0) { "Identitas APK tidak valid" }
            require(record.managedRoots.isNotEmpty() && record.managedRoots.distinct().size == record.managedRoots.size)
            record.managedRoots.forEach(::validateRoot)
            require((record.childPid == null) == (record.childStart == null))
            require(record.childPid == null || record.childPid > 1)
            require(record.childStart == null || record.childStart > 0)
        }

        private fun validateRoot(root: File) {
            val path = root.absolutePath
            require(root.isAbsolute && path == root.normalizeAbsolutePath()) { "Root journal bukan path absolut kanonis" }
            require(path.startsWith("/data/user/") || path.startsWith("/data/data/")) { "Root journal di luar data aplikasi" }
            require(path != "/data" && path != "/" && path != "/host" && !path.startsWith("/host/"))
            require(path.none { it == '\u0000' || it == '\r' || it == '\n' })
        }

        private fun File.normalizeAbsolutePath(): String {
            require(absolutePath.split('/').drop(1).all { it.isNotEmpty() && it != "." && it != ".." })
            return absolutePath
        }

        private fun Map<String, List<String>>.single(key: String): String {
            return get(key)?.singleOrNull() ?: error("Field journal root hilang atau duplikat: $key")
        }

        private fun Map<String, List<String>>.optionalSingle(key: String): String? {
            return get(key)?.singleOrNull() ?: if (key !in this) null else error("Field journal root duplikat: $key")
        }
    }
}
