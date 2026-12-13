package app.codingsachet.runtime

import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import app.codingsachet.core.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.security.MessageDigest

class RuntimeInstallerTest {
    private fun selectedPreparedArchiveAbis(value: String?): List<String> {
        val supported = listOf("arm64-v8a", "x86_64")
        if (value.isNullOrBlank()) return supported
        val selected = value.split(',').map(String::trim)
        require(selected.isNotEmpty() && selected.distinct().size == selected.size && selected.all { it in supported })
        return selected
    }
    @Test fun preparedArchiveAbiSelectionCanTargetAvailableAbi() {
        assertEquals(listOf("arm64-v8a"), selectedPreparedArchiveAbis("arm64-v8a"))
        assertEquals(listOf("arm64-v8a", "x86_64"), selectedPreparedArchiveAbis(null))
        assertFails { selectedPreparedArchiveAbis("arm64-v8a,invalid") }
    }
    @Test fun preparedArchivesExtractWithRealLinksAndExpansionLimits() = fixture { root ->
        val prepared = System.getProperty("runtimeArchiveTestDirectory")?.takeIf { it.isNotBlank() } ?: return@fixture
        for (abi in selectedPreparedArchiveAbis(System.getProperty("runtimeArchiveTestAbis"))) {
            val directory = File(prepared, abi)
            val manifest = RuntimeManifest.parse(File(directory, "shared/assets/runtime/manifest.json").readText(), abi)
            for (resource in manifest.resources) {
                val destination = File(root, "$abi-${resource.name}")
                SafeRuntimeArchive.extract(File(directory, "standalone/assets/runtime/${resource.name}"), destination, resource.expandedBytes)
                println("REAL_ARCHIVE_EXTRACTED $abi ${resource.name}")
                if (resource.name == "rootfs.bin") {
                    assertTrue(File(destination, "usr/bin/node").canExecute())
                    assertTrue(validNpmScripts(destination))
                    File(destination, "usr/bin/npm").writeText("#!/bin/sh\nexit 0")
                    assertFalse(validNpmScripts(destination))
                    assertTrue(File(destination, "bin/sh").canExecute())
                    assertTrue(File(destination, "var/lock").isDirectory)
                    assertTrue(File(destination, "etc/ssl/certs/ca-certificates.crt").length() > 0)
                }
            }
        }
    }
    private data class Entry(val name: String, val data: String = "", val link: String? = null, val hard: Boolean = false)
    private fun fixture(test: suspend (File) -> Unit) = runBlocking {
        val temp = Files.createTempDirectory("runtime-install-").toFile()
        try { test(temp) } finally { temp.deleteRecursively() }
    }
    private fun archive(root: File, entries: List<Entry>): File = File(root, "input.gz").also { file ->
        TarArchiveOutputStream(GZIPOutputStream(file.outputStream())).use { tar ->
            entries.forEach { item ->
                val entry = if (item.link == null) TarArchiveEntry(item.name, true) else TarArchiveEntry(item.name,
                    if (item.hard) TarConstants.LF_LINK else TarConstants.LF_SYMLINK)
                entry.mode = 493
                if (item.link == null) entry.size = item.data.toByteArray().size.toLong() else entry.linkName = item.link
                tar.putArchiveEntry(entry)
                if (item.link == null) tar.write(item.data.toByteArray())
                tar.closeArchiveEntry()
            }
        }
    }
    @Test fun extractionKeepsGuestAbsoluteLinksInsideGuestAndCopiesHardlinks() = fixture { root ->
        val dest = File(root, "guest")
        SafeRuntimeArchive.extract(archive(root, listOf(Entry("usr/bin/tool", "payload"),
            Entry("bin", link = "/usr/bin"), Entry("usr/bin/copy", link = "usr/bin/tool", hard = true))), dest, 100)
        assertEquals("payload", File(dest, "bin/tool").readText())
        assertEquals("payload", File(dest, "usr/bin/copy").readText())
        assertTrue(File(dest, "bin").canonicalPath.startsWith(dest.canonicalPath + "/"))
        assertTrue(File(dest, "usr/bin/tool").canExecute())
    }
    @Test fun extractionRejectsTraversalDuplicatesLinkParentsAndExpansionOverflow() = fixture { root ->
        val cases = listOf(
            listOf(Entry("../outside", "bad")), listOf(Entry("/absolute", "bad")),
            listOf(Entry("a", link = "../../outside")), listOf(Entry("a", link = "../outside", hard = true)),
            listOf(Entry("a", "one"), Entry("a", "two")),
            listOf(Entry("a", link = "dir"), Entry("a/child", "bad")),
            listOf(Entry("a/child", "bad"), Entry("a", link = "dir")),
            listOf(Entry("a", link = "b"), Entry("b", link = "a")),
            listOf(Entry("a", link = "b", hard = true), Entry("b", link = "a", hard = true)),
            listOf(Entry("large", "123456")))
        cases.forEachIndexed { index, entries ->
            assertFails("case $index") { SafeRuntimeArchive.extract(archive(root, entries), File(root, "guest-$index"), 5) }
        }
        assertFalse(File(root, "outside").exists())
    }
    @Test fun interruptedRecoveryKeepsAlreadyRestoredTreeAndStamp() = fixture { home ->
        for (boundary in 0..4) {
            val run = File(home, "boundary-$boundary").apply { mkdir() }
            val previous = File(run, "previous").apply { mkdir() }
            File(previous, "rootfs").mkdir(); File(previous, "rootfs/old").writeText("old")
            File(previous, "READY").writeText("old-stamp")
            File(previous, "ACTIVATING").writeText("1")
            File(previous, "RECOVERING").writeText("root=true\nstamp=true")
            if (boundary > 0) check(File(previous, "rootfs").renameTo(File(run, "rootfs")))
            if (boundary > 1) check(File(previous, "READY").renameTo(File(run, "READY")))
            if (boundary > 2) check(previous.renameTo(File(run, "retired")))
            if (boundary > 3) File(run, "retired/RECOVERING").delete()
            recoverRuntime(run)
            recoverRuntime(run)
            assertEquals("old", File(run, "rootfs/old").readText())
            assertEquals("old-stamp", File(run, "READY").readText())
            assertFalse(previous.exists())
        }
    }
    @Test fun activationFailureRestoresPreviousTreeAndStamp() = fixture { home ->
        File(home, "rootfs").mkdir(); File(home, "rootfs/old").writeText("old")
        File(home, "READY").writeText("old-stamp")
        assertFails { activateRuntime(home, File(home, "missing-guest"), "new-stamp") }
        assertEquals("old", File(home, "rootfs/old").readText())
        assertEquals("old-stamp", File(home, "READY").readText())
        assertFalse(File(home, "previous").exists())
    }
    private fun digest(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    private fun bundle(root: File): Pair<RuntimeManifest, Map<String, File>> {
        val payloads = listOf("rootfs.bin" to "usr/bin/git", "codex.bin" to "codex-aarch64-unknown-linux-musl",
            "code-mode-host.bin" to "codex-code-mode-host-aarch64-unknown-linux-musl").associate { (name, path) ->
            name to archive(root, listOf(Entry(path, "payload")) + if (name == "rootfs.bin") listOf(Entry("etc/placeholder", "config")) else emptyList()).copyTo(File(root, name), true)
        }
        val natives = listOf("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so").associateWith { "1".repeat(64) }
        val identity = buildJsonObject {
            put("abi", "arm64-v8a"); put("nativeLibraries", buildJsonObject { natives.toSortedMap().forEach { put(it.key, it.value) } })
            put("recipeVersion", "configured-rootfs-v2")
            put("resources", buildJsonObject { payloads.toSortedMap().forEach { put(it.key, digest(it.value)) } })
        }.toString()
        val id = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        return RuntimeManifest(2, "arm64-v8a", "configured-rootfs-v2", "codex-aarch64-unknown-linux-musl",
            payloads.map { (name, file) -> RuntimeResource(name, digest(file), file.length(), 100, "https://example.com/$name") },
            natives.map { RuntimeNativeLibrary(it.key, it.value) },
            listOf("usr/bin/git", "usr/bin/curl", "usr/bin/python3", "usr/bin/rg", "usr/bin/patch", "usr/bin/bwrap",
                "usr/bin/env", "usr/bin/node", "usr/bin/npm", "usr/bin/npx", "usr/lib/node_modules/npm/package.json",
                "usr/share/doc/node/LICENSE", "usr/lib/coding-sachet/probe.py", "usr/lib/coding-sachet/mcp/research.py", "usr/lib/coding-sachet/mcp/browser.py",
                "etc/ssl/certs/ca-certificates.crt", "usr/share/coding-sachet/packages.json", "var/lib/dpkg/status"), id) to payloads
    }
    @Test fun acquisitionCountsPreparedArchivesOnce() = fixture { root ->
        val (manifest, payloads) = bundle(root)
        val lastResource = manifest.resources.last()
        val store = object : RuntimeResourceStore {
            override suspend fun acquire(resource: RuntimeResource, progress: (Long, Long) -> Unit): File {
                if (resource == lastResource) {
                    progress(0L, resource.sizeBytes)
                    progress(resource.sizeBytes / 2, resource.sizeBytes)
                }
                progress(resource.sizeBytes, resource.sizeBytes)
                return payloads.getValue(resource.name)
            }
        }
        val installer = RuntimeInstallation(File(root, "runtime"), manifest, store, { Long.MAX_VALUE }, { true }) {
            RuntimeHealth(true, false, frontendReady = true)
        }
        val events = mutableListOf<RuntimeSetupProgress>()
        installer.install({ events += it })
        val acquisitions = events.filter { it.stage == RuntimeSetupStage.Acquiring }
        val sizes = manifest.resources.map { it.sizeBytes }
        val cached = sizes.take(2).sum()
        assertEquals(listOf(sizes.first(), cached, cached, cached + sizes.last() / 2, sizes.sum()),
            acquisitions.map { it.bytesDone })
        assertTrue(acquisitions.all { it.totalBytes == sizes.sum() })
    }

    @Test fun installationUsesEitherSourceWithoutProjectAndWritesReadyOnlyAfterProbe() = fixture { root ->
        val (manifest, payloads) = bundle(root)
        for (source in listOf("standalone", "minimal")) {
            val home = File(root, source)
            var calls = 0
            val store = object : RuntimeResourceStore {
                override suspend fun acquire(resource: RuntimeResource, progress: (Long, Long) -> Unit): File {
                    calls++; progress(resource.sizeBytes, resource.sizeBytes); return payloads.getValue(resource.name)
                }
            }
            val install = RuntimeInstallation(home, manifest, store, { Long.MAX_VALUE }, { true }) { guest ->
                assertFalse(File(home, "READY").exists())
                assertEquals("payload", File(guest, "usr/local/bin/codex").readText())
                assertFalse(File(home, "staging/codex.bin-unpacked/codex-aarch64-unknown-linux-musl").exists(), "Do not retain a second expanded payload alongside the guest")
                RuntimeHealth(true, false, frontendReady = true)
            }
            val stages = mutableListOf<RuntimeSetupProgress>()
            install.install({ stages += it })
            assertTrue(install.ready)
            assertEquals(3, calls)
            assertEquals(RuntimeSetupStage.Ready, stages.last().stage)
            assertTrue(stages.any { it.stage == RuntimeSetupStage.CheckingTools })
            install.install({ }); assertEquals(3, calls)
            assertFalse(File(home, "staging").exists())
        }
    }
    @Test fun failureCancelStorageAndLegacyStampPreserveOldRuntime() = fixture { root ->
        val (manifest, payloads) = bundle(root)
        for (failure in listOf("download", "probe", "frontend", "cancel", "storage", "extract")) {
            val home = File(root, failure).apply { mkdir() }
            File(home, "rootfs").mkdir(); File(home, "rootfs/old").writeText("old")
            File(home, "READY").writeText("legacy-stamp")
            val store = object : RuntimeResourceStore {
                override suspend fun acquire(resource: RuntimeResource, progress: (Long, Long) -> Unit): File {
                    when (failure) {
                        "download" -> throw java.io.IOException("offline")
                        "cancel" -> throw CancellationException("cancel")
                        "extract" -> return File(root, "bad").apply { writeText("bad archive") }
                    }
                    return payloads.getValue(resource.name)
                }
            }
            val install = RuntimeInstallation(home, manifest, store, { if (failure == "storage") 1 else Long.MAX_VALUE }, { true }) {
                if (failure == "frontend") RuntimeHealth(true, true, frontendReady = false, frontendReason = "npm gagal")
                else RuntimeHealth(false, false)
            }
            assertFalse(install.ready)
            val stages = mutableListOf<RuntimeSetupProgress>()
            assertFails { install.install({ stages += it }) }
            if (failure == "frontend") assertEquals("npm gagal", stages.last().reason)
            assertEquals("legacy-stamp", File(home, "READY").readText())
            assertEquals("old", File(home, "rootfs/old").readText())
            assertFalse(File(home, "staging").exists())
            assertEquals(if (failure == "cancel") RuntimeSetupStage.Cancelled else RuntimeSetupStage.Failed, stages.last().stage)
        }
    }
    @Test fun realSourcesInstallOfflineAndRepairReusesVerifiedCache() = fixture { root ->
        val (original, payloads) = bundle(root)
        val manifest = original.copy(resources = original.resources.map { it.copy(url = "https://127.0.0.1:1/${it.name}") })
        for (source in listOf("standalone", "minimal")) {
            val files = File(root, "source-$source").apply { mkdirs() }
            val home = File(files, "runtime")
            val cache = File(home, "resources/${manifest.abi}/${manifest.bundleId}")
            var assetReads = 0
            val store = if (source == "standalone") AssetResourceStore(files, manifest.abi, manifest.bundleId) {
                assetReads++; payloads.getValue(it.substringAfterLast('/')).inputStream()
            } else DownloadResourceStore(files, manifest.abi, manifest.bundleId)
            val installation = RuntimeInstallation(home, manifest, store, { Long.MAX_VALUE }, { true }) { RuntimeHealth(true, false, frontendReady = true) }
            if (source == "minimal") {
                assertFails { installation.install({}) }
                assertFalse(File(home, "READY").exists())
                cache.mkdirs(); payloads.forEach { (name, file) -> file.copyTo(File(cache, name)) }
            }
            installation.install({})
            assertTrue(installation.ready)
            File(home, "rootfs/usr/local/bin/codex").writeText("damaged")
            installation.install({}, repair = true)
            assertEquals("payload", File(home, "rootfs/usr/local/bin/codex").readText())
            assertEquals(if (source == "standalone") 3 else 0, assetReads)
            assertTrue(cache.listFiles()!!.size == 3)
        }
    }
}
