package app.codingsachet.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

internal object SafeRuntimeArchive {
    suspend fun extract(archive: File, destination: File, expandedLimit: Long) {
        require(expandedLimit > 0)
        check(destination.mkdirs() || destination.isDirectory)
        val base = destination.toPath().toAbsolutePath().normalize()
        require(!Files.isSymbolicLink(base) && Files.list(base).use { !it.findAny().isPresent })
        data class Link(val path: Path, val target: Path, val hard: Boolean)
        val links = mutableListOf<Link>()
        val seen = mutableSetOf<Path>()
        var expanded = 0L
        fun inside(name: String, parent: Path = base, guestAbsolute: Boolean = false): Path {
            require(name.isNotBlank() && !name.contains('\\') && !name.contains('\u0000')) { "Path arsip tidak valid" }
            require(guestAbsolute || !name.startsWith('/')) { "Path arsip absolut" }
            val path = (if (name.startsWith('/')) base.resolve(name.trimStart('/')) else parent.resolve(name)).normalize()
            require(path.startsWith(base) && path != base) { "Arsip keluar staging" }
            return path
        }
        fun parents(path: Path) {
            var parent = path.parent
            while (parent != base) {
                require(!Files.isSymbolicLink(parent)) { "Parent arsip berupa link" }
                require(links.none { it.path == parent }) { "Parent arsip berupa link" }
                parent = parent.parent
            }
        }
        TarArchiveInputStream(GZIPInputStream(archive.inputStream().buffered())).use { tar ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = tar.nextEntry ?: break
                if (entry.name.trimEnd('/') in setOf(".", "")) { require(entry.isDirectory); continue }
                val path = inside(entry.name)
                require(seen.add(path)) { "Entry arsip duplikat" }
                parents(path)
                require(!Files.exists(path, NOFOLLOW_LINKS) || entry.isDirectory && Files.isDirectory(path, NOFOLLOW_LINKS))
                when {
                    entry.isSymbolicLink || entry.isLink -> {
                        require(seen.none { it != path && it.startsWith(path) }) { "Link menimpa parent" }
                        links += Link(path, inside(entry.linkName, if (entry.isLink) base else path.parent, entry.isSymbolicLink), entry.isLink)
                    }
                    entry.isDirectory -> Files.createDirectories(path)
                    entry.isFile -> {
                        expanded = Math.addExact(expanded, entry.size)
                        require(expanded <= expandedLimit) { "Runtime melebihi ukuran manifest" }
                        Files.createDirectories(path.parent)
                        Files.newOutputStream(path).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var written = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = tar.read(buffer)
                                if (count < 0) break
                                written += count; require(written <= entry.size)
                                output.write(buffer, 0, count)
                            }
                            require(written == entry.size) { "Entry arsip terpotong" }
                        }
                        check(path.toFile().setExecutable(entry.mode and 73 != 0, false))
                    }
                    else -> error("Jenis entry arsip tidak didukung")
                }
            }
        }
        // Hardlinks must reference actual regular archive files, never another link.
        links.filter { it.hard }.forEach { link ->
            currentCoroutineContext().ensureActive()
            require(links.none { link.target == it.path || link.target.startsWith(it.path) })
            require(Files.isRegularFile(link.target, NOFOLLOW_LINKS)) { "Target hardlink tidak valid" }
            expanded = Math.addExact(expanded, Files.size(link.target)); require(expanded <= expandedLimit)
            Files.createDirectories(link.path.parent)
            Files.copy(link.target, link.path)
            check(link.path.toFile().setExecutable(link.target.toFile().canExecute(), false))
        }
        links.filterNot { it.hard }.forEach { link ->
            currentCoroutineContext().ensureActive()
            Files.createDirectories(link.path.parent)
            Files.createSymbolicLink(link.path, link.path.parent.relativize(link.target))
        }
        links.forEach { link ->
            currentCoroutineContext().ensureActive()
            val resolved = link.path.toRealPath()
            require(resolved.startsWith(base)) { "Target link keluar staging" }
        }
    }
}
