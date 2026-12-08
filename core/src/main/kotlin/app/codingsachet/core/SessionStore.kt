package app.codingsachet.core

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Session policy shared by Android AtomicFile storage and JVM regression tests. */
class SessionStore(private val directory: File,
    private val readFile: (File) -> ByteArray = { it.readBytes() },
    private val writeFile: (File, ByteArray) -> Unit = { file, bytes ->
        val pending = File(file.path + ".new")
        try {
            FileOutputStream(pending).use { it.write(bytes); it.fd.sync() }
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(pending.toPath()) }
    }) {
    private val json = Json { ignoreUnknownKeys = true }
    init { check(directory.isDirectory || directory.mkdirs()) }
    private fun file(id: String): File {
        require(id.matches(Regex("[a-zA-Z0-9-]{1,100}"))) { "ID sesi tidak valid" }
        require(directory.canonicalFile == directory.absoluteFile) { "Symlink penyimpanan tidak diizinkan" }
        return File(directory, "$id.json").also { base ->
            listOf(base, File(base.path + ".bak"), File(base.path + ".new")).forEach {
                require(!Files.isSymbolicLink(it.toPath()) && !it.isDirectory) { "Path sesi tidak valid" }
            }
        }
    }
    private fun files(): List<File> = (directory.listFiles() ?: error("Penyimpanan sesi tidak dapat dibaca"))
        .mapNotNull { when { it.name.endsWith(".json") -> it.name.removeSuffix(".json")
            it.name.endsWith(".json.bak") -> it.name.removeSuffix(".json.bak"); else -> null } }
        .distinct().map { file(it) }.sortedByDescending { it.lastModified() }
    private fun read(file: File): ChatSession {
        require(file.length() <= SessionCodec.MAX_BYTES && File(file.path + ".bak").length() <= SessionCodec.MAX_BYTES)
        val bytes = readFile(file); require(bytes.size <= SessionCodec.MAX_BYTES)
        return json.decodeFromString<ChatSession>(bytes.toString(Charsets.UTF_8)).also { require(it.id == file.nameWithoutExtension) }
    }
    @Synchronized fun save(session: ChatSession) {
        val target = file(session.id); val encoded = SessionCodec.encode(session)
        val existing = files()
        require(existing.any { it == target } || existing.size < 100) { "Batas 100 sesi tercapai; hapus chat lama melalui riwayat" }
        writeFile(target, encoded)
    }
    @Synchronized fun history(): List<ChatSession> = files().mapNotNull { source -> runCatching {
        read(source).let { if (it.lastActivityAt == 0L) it.copy(lastActivityAt = source.lastModified()) else it }
    }.getOrNull() }.sortedByDescending { it.lastActivityAt }
    /** Migration is deliberately strict; unreadable records must not silently disappear. */
    @Synchronized fun migrateEach(import: (ChatSession) -> Unit) { files().forEach { source ->
        import(read(source).let { if (it.lastActivityAt == 0L) it.copy(lastActivityAt = source.lastModified()) else it })
    } }
    @Synchronized fun delete(id: String) {
        val target = file(id)
        listOf(target, File(target.path + ".bak"), File(target.path + ".new")).forEach { Files.deleteIfExists(it.toPath()) }
    }
    @Synchronized fun snapshotReferences(): Set<String> = files().mapNotNull {
        try { read(it).snapshot } catch (_: Exception) { error("Sesi ${it.nameWithoutExtension} tidak dapat dibaca; cleanup snapshot dibatalkan") }
    }.toSet()
}
