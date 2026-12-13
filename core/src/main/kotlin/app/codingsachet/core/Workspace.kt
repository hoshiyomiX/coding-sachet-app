package app.codingsachet.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

open class Workspace(private val root: File, private val snapshots: File) {
    init { root.mkdirs(); snapshots.mkdirs() }
    fun projects(): List<String> = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith('.') }?.map { it.name }?.sorted().orEmpty()
    fun project(name: String): File {
        require(name.matches(Regex("[a-zA-Z0-9_-]{1,64}"))) { "Nama proyek: huruf, angka, - atau _" }
        return File(root, name).also { require(it.canonicalFile == it.absoluteFile) { "Symlink proyek tidak diizinkan" }; it.mkdirs() }
    }
    fun resolve(project: String, path: String): File {
        val base = project(project).canonicalFile
        val f = File(base, path).canonicalFile
        require(f == base || f.path.startsWith(base.path + File.separator)) { "Path keluar dari workspace" }
        return f
    }
    fun files(project: String): List<String> = inventory(project).keys.sorted()
    fun read(project: String, path: String): String {
        val f = resolve(project, path); require(f.length() <= 1_048_576) { "Viewer dibatasi 1 MiB" }
        return f.readText()
    }
    private fun inventory(project: String): Map<String, File> {
        val base = project(project).canonicalFile
        val result = linkedMapOf<String, File>()
        fun walk(dir: File) {
            dir.listFiles()?.sortedBy { it.name }?.forEach { file ->
                if (file.name == ".git") return@forEach
                // Do not follow symlinks, including links back into this tree.
                if (file.canonicalFile != file.absoluteFile) return@forEach
                if (file.isDirectory) {
                    if (file.name != "node_modules") walk(file)
                } else if (file.isFile) result[file.relativeTo(base).invariantSeparatorsPath] = file
            }
        }
        walk(base); require(result.size <= 20_000) { "Terlalu banyak file" }; return result
    }
    fun importZip(project: String, input: java.io.InputStream) {
        val destination = project(project)
        fun requireEmpty() { require(destination.listFiles()?.isEmpty() == true) { "Impor hanya ke proyek kosong (termasuk file tersembunyi)" } }
        requireEmpty()
        val staging = File(root, ".import-${UUID.randomUUID()}")
        check(staging.mkdir()) { "Gagal membuat staging ZIP" }
        try {
            ZipInputStream(input).use { zip ->
                var count = 0; var bytes = 0L
                val seen = mutableSetOf<String>()
                while (true) {
                    val e = zip.nextEntry ?: break
                    require(++count <= 20_000) { "ZIP terlalu banyak entry" }
                    require(!e.name.startsWith('/') && !e.name.contains('\\')) { "Path ZIP tidak valid" }
                    require(e.name.split('/').none { it == ".." }) { "Path ZIP tidak valid" }
                    val out = File(staging, e.name).canonicalFile
                    require(out.path.startsWith(staging.path + File.separator)) { "Entry ZIP tidak valid" }
                    require(seen.add(out.path)) { "Entry ZIP duplikat: ${e.name}" }
                    if (e.isDirectory) check(out.isDirectory || out.mkdirs()) else {
                        check(out.parentFile!!.isDirectory || out.parentFile!!.mkdirs())
                        check(out.createNewFile()) { "Entry ZIP bentrok: ${e.name}" }
                        out.outputStream().use { stream ->
                            val buffer = ByteArray(8192)
                            while (true) { val n = zip.read(buffer); if (n < 0) break
                                bytes += n; require(bytes <= 100L * 1024 * 1024) { "ZIP melebihi 100 MiB" }; stream.write(buffer, 0, n)
                            }
                        }
                    }
                }
            }
            requireEmpty()
            // Same-filesystem rename replaces only an empty directory. A failed
            // rename leaves the original destination and all its data intact.
            java.nio.file.Files.move(staging.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } finally { staging.deleteRecursively() }
    }
    open fun snapshot(project: String): String {
        val files = inventory(project)
        require(files.values.sumOf { it.length() } <= 100L * 1024 * 1024) { "Snapshot dibatasi 100 MiB" }
        val bytes = files.values.sumOf { it.length() }
        require(snapshots.walkTopDown().filter { it.isFile }.sumOf { it.length() } + bytes <= 512L * 1024 * 1024) { "Batas total snapshot 512 MiB tercapai. Ekspor data atau hapus snapshot lama secara manual sebelum melanjutkan." }
        require(root.usableSpace >= bytes + 100L * 1024 * 1024) { "Storage tidak cukup untuk snapshot" }
        val id = UUID.randomUUID().toString(); val dir = File(snapshots, id).apply { mkdirs() }
        try {
            files.forEach { (path, source) -> File(dir, "files/$path").also { it.parentFile!!.mkdirs(); source.copyTo(it); it.setExecutable(source.canExecute(), false) } }
            File(dir, "modes.json").writeText(Json.encodeToString(files.mapValues { it.value.canExecute() }))
            File(dir, "project").writeText(project)
            File(dir, "rules-version").writeText("2")
            File(dir, "manifest.json").writeText(Json.encodeToString(files.keys.toList()))
            return id
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
    }
    private fun snapshotDir(id: String, project: String): File {
        require(id.matches(Regex("[a-fA-F0-9-]{36}")))
        return File(snapshots, id).also { require(File(it, "project").readText() == project) }
    }
    fun saveBaseline(project: String, id: String, hashes: Map<String, String?>) {
        val directory = snapshotDir(id, project)
        require(snapshots.canonicalFile == snapshots.absoluteFile && directory.canonicalFile == directory.absoluteFile) { "Symlink snapshot tidak diizinkan" }
        val bytes = Json.encodeToString(hashes).toByteArray(Charsets.UTF_8)
        require(bytes.size <= 100 * 1024 * 1024) { "Metadata snapshot melebihi 100 MiB" }
        val pending = File(directory, ".after-${UUID.randomUUID()}.new")
        try {
            java.io.FileOutputStream(pending).use { it.write(bytes); it.fd.sync() }
            java.nio.file.Files.move(pending.toPath(), File(directory, "after.json").toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { java.nio.file.Files.deleteIfExists(pending.toPath()) }
    }
    fun loadBaseline(project: String, id: String): Map<String, String?> {
        val directory = snapshotDir(id, project)
        val file = File(directory, "after.json")
        require(snapshots.canonicalFile == snapshots.absoluteFile && file.canonicalFile == file.absoluteFile) { "Symlink snapshot tidak diizinkan" }
        require(file.length() <= 100 * 1024 * 1024) { "Metadata snapshot melebihi 100 MiB" }
        return Json.decodeFromString(file.readText(Charsets.UTF_8))
    }
    fun cleanupSnapshots(referenced: Set<String>): Int {
        val pattern = Regex("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}")
        require(referenced.all { it.matches(pattern) }) { "Referensi snapshot tidak valid" }
        require(snapshots.canonicalFile == snapshots.absoluteFile) { "Symlink penyimpanan snapshot tidak diizinkan" }
        val candidates = (snapshots.listFiles() ?: error("Snapshot tidak dapat dibaca"))
            .filter { it.name.matches(pattern) && it.name !in referenced }
        require(candidates.all { it.isDirectory && !java.nio.file.Files.isSymbolicLink(it.toPath()) }) { "Path snapshot tidak valid" }
        candidates.forEach { directory ->
            java.nio.file.Files.walkFileTree(directory.toPath(), object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                override fun visitFile(file: java.nio.file.Path, attributes: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                    java.nio.file.Files.delete(file); return java.nio.file.FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: java.nio.file.Path, error: java.io.IOException?): java.nio.file.FileVisitResult {
                    if (error != null) throw error
                    java.nio.file.Files.delete(dir); return java.nio.file.FileVisitResult.CONTINUE
                }
            })
        }
        return candidates.size
    }
    fun hashes(project: String): Map<String, String?> = inventory(project).mapValues { hash(it.value) }
    private fun hash(file: File): String = MessageDigest.getInstance("SHA-256").let { d ->
        file.inputStream().use { input -> val b = ByteArray(8192); while (true) { val n = input.read(b); if (n < 0) break; d.update(b, 0, n) } }
        d.digest().joinToString("") { "%02x".format(it) } + if (file.canExecute()) ":x" else ":-"
    }
    // A regular file named node_modules is tracked. Only directory components are excluded.
    private fun dependencyPath(path: String) = path.startsWith("node_modules/") || "/node_modules/" in path

    private fun snapshotPaths(dir: File, after: Map<String, String?>? = null): List<String> {
        val version = File(dir, "rules-version")
        val paths = Json.decodeFromString<List<String>>(File(dir, "manifest.json").readText())
        if (!version.exists()) {
            // Unversioned snapshots could track dependencies on either side of a task.
            if (after == null) return paths.filterNot(::dependencyPath)
        } else {
            require(version.readText() == "2") { "Konflik: versi aturan snapshot tidak didukung." }
        }
        require(paths.none(::dependencyPath) && after?.keys?.any(::dependencyPath) != true) {
            "Konflik: snapshot mencakup node_modules. Restore dibatalkan untuk menjaga dependensi."
        }
        return paths
    }

    fun changes(project: String, id: String): List<FileDelta> {
        val dir = snapshotDir(id, project)
        val original = snapshotPaths(dir)
        val current = inventory(project)
        var remaining = 1_048_576L
        fun preview(file: File): String {
            if (file.length() > 65_536 || file.length() > remaining) return "[preview dibatasi; ${file.length()} bytes; SHA256 ${hash(file)}]"
            remaining -= file.length()
            val bytes = file.readBytes()
            return if (bytes.any { it == 0.toByte() }) "[binary; ${bytes.size} bytes; SHA256 ${hash(file)}]" else bytes.toString(Charsets.UTF_8)
        }
        return (original + current.keys).distinct().sorted().mapNotNull { path ->
            val before = File(dir, "files/$path").takeIf { it.isFile }
            val after = current[path]
            if (before != null && after != null && hash(before) == hash(after)) null
            else FileDelta(path, before?.let { preview(it) }, after?.let { preview(it) }, before?.canExecute(), after?.canExecute())
        }
    }
    fun restore(project: String, id: String, after: Map<String, String?>) {
        val dir = snapshotDir(id, project)
        val original = snapshotPaths(dir, after)
        val current = hashes(project)
        require(current == after) { "Konflik: proyek berubah setelah task. Restore dibatalkan." }
        val modes = Json.decodeFromString<Map<String, Boolean>>(File(dir, "modes.json").readText())
        val base = this.project(project)
        val removals = current.keys - original.toSet()
        val directories = mutableSetOf<File>()
        fun validateDirectory(directory: File) {
            require(directory.name != "node_modules") { "Konflik: restore akan menghapus node_modules." }
            val children = directory.listFiles() ?: error("Direktori tidak dapat dibaca")
            require(children.isNotEmpty()) { "Konflik direktori kosong: ${directory.relativeTo(base)}" }
            children.forEach { child ->
                require(child.name != ".git" && !java.nio.file.Files.isSymbolicLink(child.toPath())) { "Konflik path tersembunyi/symlink" }
                if (child.isDirectory) validateDirectory(child)
                else require(child.relativeTo(base).invariantSeparatorsPath in removals) { "Konflik file: ${child.name}" }
            }
            directories += directory
        }
        // Validate every destination before any mutation.
        (original + current.keys).forEach { path ->
            val destination = resolve(project, path)
            require(File(base, path).absoluteFile == destination && !java.nio.file.Files.isSymbolicLink(destination.toPath())) { "Konflik symlink: $path" }
            if (destination.isDirectory && path in original) validateDirectory(destination)
            var parent = destination.parentFile
            while (parent != null && parent != base) {
                require(!parent.isFile || parent.relativeTo(base).invariantSeparatorsPath in removals) { "Konflik parent: $path" }; parent = parent.parentFile
            }
        }
        removals.sortedByDescending { it.length }.forEach { check(resolve(project, it).delete()) { "Gagal menghapus file task: $it" } }
        directories.sortedByDescending { it.path.length }.forEach { check(it.delete()) { "Gagal menghapus direktori task: ${it.name}" } }
        original.forEach { path -> val f = resolve(project, path); f.parentFile!!.mkdirs(); File(dir, "files/$path").copyTo(f, overwrite = true); f.setExecutable(modes[path] == true, false) }
    }
}
