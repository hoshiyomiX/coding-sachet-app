package app.codingsachet.core

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.io.ByteArrayOutputStream

class CoreTest {
    private fun archive(vararg names: String): ByteArray = ByteArrayOutputStream().also { buffer ->
        ZipOutputStream(buffer).use { zip -> names.forEach { name ->
            zip.putNextEntry(ZipEntry(name)); zip.write("replacement".toByteArray()); zip.closeEntry()
        } }
    }.toByteArray()
    @Test fun zipRejectsHiddenExistingDataWithoutOverwritingIt() = workspace { w, _ ->
        val config = File(w.project("demo"), ".git/config").apply { parentFile!!.mkdirs(); writeText("original") }
        assertFails { w.importZip("demo", archive(".git/config", "../escape").inputStream()) }
        assertTrue(config.isFile); assertEquals("original", config.readText())
    }
    @Test fun zipRejectsDuplicateNormalizedPaths() = workspace { w, _ ->
        assertFails { w.importZip("demo", archive("src/a", "src/./a").inputStream()) }
        assertTrue(w.project("demo").listFiles()!!.isEmpty())
    }
    @Test fun failedZipLeavesNoPartialDirectories() = workspace { w, _ ->
        assertFails { w.importZip("demo", archive("src/deep/a", "../escape").inputStream()) }
        assertTrue(w.project("demo").listFiles()!!.isEmpty())
    }
    @Test fun brokenInputLeavesEmptyProject() = workspace { w, _ ->
        val bytes = archive("src/a", "src/b")
        val input = object : java.io.InputStream() {
            var i = 0
            override fun read(): Int { if (i >= 70) throw java.io.IOException("read failed"); return bytes[i++].toInt() and 255 }
        }
        assertFails { w.importZip("demo", input) }
        assertTrue(w.project("demo").listFiles()!!.isEmpty())
    }
    @Test fun restorePreservesExecutableAndRefusesModeConflicts() = workspace { w, _ ->
        val script = File(w.project("demo"), "run.sh").apply { writeText("echo before"); setExecutable(true, false) }
        val snap = w.snapshot("demo")
        script.writeText("echo after"); script.setExecutable(false, false)
        val after = w.hashes("demo")
        script.setExecutable(true, false)
        assertFails { w.restore("demo", snap, after) }
        script.setExecutable(false, false)
        w.restore("demo", snap, after)
        assertTrue(script.canExecute()); assertEquals("echo before", script.readText())
    }
    @Test fun restoreRejectsDirectoryConflictsBeforeWriting() = workspace { w, _ ->
        val dir = w.project("demo")
        File(dir, "a").writeText("before"); File(dir, "z").writeText("before")
        val snap = w.snapshot("demo")
        File(dir, "a").writeText("agent"); File(dir, "z").delete(); File(dir, "z").mkdir()
        assertFails { w.restore("demo", snap, w.hashes("demo")) }
        assertEquals("agent", File(dir, "a").readText())
    }
    @Test fun restoreReplacesAgentDirectoryWithOriginalFile() = workspace { w, _ ->
        val path = File(w.project("demo"), "entry").apply { writeText("original") }
        val snap = w.snapshot("demo")
        path.delete(); File(path, "nested/child").apply { parentFile!!.mkdirs(); writeText("agent") }
        w.restore("demo", snap, w.hashes("demo"))
        assertTrue(path.isFile); assertEquals("original", path.readText())
    }
    @Test fun restoreReplacesAgentFileWithOriginalDirectory() = workspace { w, _ ->
        val path = File(w.project("demo"), "entry")
        File(path, "child").apply { parentFile!!.mkdirs(); writeText("original") }
        val snap = w.snapshot("demo")
        path.deleteRecursively(); path.writeText("agent")
        w.restore("demo", snap, w.hashes("demo"))
        assertTrue(path.isDirectory); assertEquals("original", File(path, "child").readText())
    }
    @Test fun restoreCannotDeleteIgnoredGitOrSymlinkInsideAReplacementDirectory() = workspace { w, tmp ->
        val path = File(w.project("demo"), "entry").apply { writeText("original") }
        val snap = w.snapshot("demo")
        path.delete(); path.mkdir(); File(path, "agent").writeText("agent")
        val outside = File(tmp, "outside").apply { writeText("private") }
        Files.createSymbolicLink(File(path, "link").toPath(), outside.toPath())
        File(path, ".git/config").apply { parentFile!!.mkdirs(); writeText("manual") }
        assertFails { w.restore("demo", snap, w.hashes("demo")) }
        assertEquals("manual", File(path, ".git/config").readText()); assertEquals("private", outside.readText())
    }
    @Test fun modeOnlyDiffExplainsExecutableChange() = workspace { w, _ ->
        val path = File(w.project("demo"), "run.sh").apply { writeText("echo hi"); setExecutable(false, false) }
        val snap = w.snapshot("demo"); path.setExecutable(true, false)
        val diff = w.changes("demo", snap).single().display()
        assertTrue(diff.contains("old mode 100644")); assertTrue(diff.contains("new mode 100755"))
    }
    @Test fun endpointPreservesExplicitPath() {
        assertEquals("https://api.xingchiapi.com", Provider().validated().baseUrl)
        assertEquals("https://example.com/custom/v1/models", Provider(" https://example.com/custom/v1/ ").modelsUrl)
    }
    @Test fun endpointRejectsCredentialsAndInsecureSchemes() {
        listOf("http://example.com", "https://key@example.com", "https://example.com?q=key", "https://example.com#key", "file:///tmp/a").forEach {
            assertFails { Provider(it).validated() }
        }
    }
    @Test fun configContainsNoSecretAndRejectsModelInjection() {
        val config = Provider(model = "provider/model").config()
        assertTrue(config.contains("env_key = \"SACHET_API_KEY\"")); assertTrue(config.contains("wire_api = \"responses\""))
        assertFails { Provider(model = "bad\"\nsetting=true").config() }
    }
    private fun workspace(block: (Workspace, File) -> Unit) {
        val tmp = Files.createTempDirectory("sachet-test").toFile()
        try { block(Workspace(File(tmp, "projects"), File(tmp, "snapshots")), tmp) } finally { tmp.deleteRecursively() }
    }
    @Test fun traversalAndProjectNameAreRejected() = workspace { w, _ ->
        assertFails { w.project("../escape") }; assertFails { w.resolve("demo", "../../escape") }
    }
    @Test fun snapshotTracksNewModifiedDeletedAndRestores() = workspace { w, _ ->
        val dir = w.project("demo"); File(dir, "a").writeText("before"); File(dir, "deleted").writeText("keep")
        val snap = w.snapshot("demo")
        File(dir, "a").writeText("after"); File(dir, "new").writeText("new"); File(dir, "deleted").delete()
        val changes = w.changes("demo", snap)
        assertEquals(listOf("a", "deleted", "new"), changes.map { it.path })
        assertTrue(changes.first().display().contains("+after"))
        w.restore("demo", snap, w.hashes("demo"))
        assertEquals("before", File(dir, "a").readText()); assertFalse(File(dir, "new").exists()); assertTrue(File(dir, "deleted").exists())
    }
    @Test fun restoreRefusesManualChangesWithoutPartialWrites() = workspace { w, _ ->
        val a = File(w.project("demo"), "a").apply { writeText("before") }; val snap = w.snapshot("demo")
        a.writeText("agent"); val after = w.hashes("demo"); a.writeText("manual")
        assertFails { w.restore("demo", snap, after) }; assertEquals("manual", a.readText())
    }
    @Test fun symlinksOutsideWorkspaceAreNeverRead() = workspace { w, tmp ->
        val outside = File(tmp, "secret").apply { writeText("private") }
        Files.createSymbolicLink(File(w.project("demo"), "link").toPath(), outside.toPath())
        assertTrue(w.files("demo").isEmpty()); assertFails { w.read("demo", "link") }
    }
    private fun zip(name: String): ByteArray = ByteArrayOutputStream().also { buffer ->
        ZipOutputStream(buffer).use { it.putNextEntry(ZipEntry(name)); it.write("hello".toByteArray()); it.closeEntry() }
    }.toByteArray()
    @Test fun zipTraversalCannotEscape() = workspace { w, tmp ->
        assertFails { w.importZip("demo", zip("../../escaped").inputStream()) }
        assertFalse(File(tmp, "escaped").exists())
    }
    @Test fun zipImportAndBinarySnapshot() = workspace { w, _ ->
        w.importZip("demo", zip("src/main.kt").inputStream()); assertEquals("hello", w.read("demo", "src/main.kt"))
        val binary = File(w.project("demo"), "image.bin").apply { writeBytes(byteArrayOf(0, -1, 7)) }
        val snap = w.snapshot("demo"); binary.writeBytes(byteArrayOf(3)); val after = w.hashes("demo")
        w.restore("demo", snap, after); assertContentEquals(byteArrayOf(0, -1, 7), binary.readBytes())
    }
    private class Fake : LineTransport {
        val sent = mutableListOf<String>(); var closed = false
        override suspend fun send(line: String) { sent += line }
        override suspend fun close() { closed = true }
    }
    @Test fun rpcRoutesOutOfOrderResponsesAndServerRequests() = runTest {
        val transport = Fake(); val rpc = RpcClient(transport)
        val a = async { rpc.request("a") }; val b = async { rpc.request("b") }; yield()
        rpc.accept("""{"id":"2","result":{"ok":"b"}}"""); rpc.accept("""{"id":"1","result":{"ok":"a"}}""")
        assertEquals("a", a.await().jsonObject["ok"]!!.jsonPrimitive.content)
        assertEquals("b", b.await().jsonObject["ok"]!!.jsonPrimitive.content)
        val event = async(start = CoroutineStart.UNDISPATCHED) { rpc.events.first() }
        rpc.accept("""{"id":10,"method":"item/commandExecution/requestApproval","params":{}}""")
        assertEquals("10", event.await()["id"]!!.jsonPrimitive.content)
        rpc.answer(JsonPrimitive(10), buildJsonObject { put("decision", "decline") })
        assertTrue(transport.sent.last().contains("decline"))
    }
    @Test fun rpcDisconnectFailsPendingCalls() = runTest {
        val transport = Fake(); val rpc = RpcClient(transport)
        val result = async { runCatching { rpc.request("wait") } }; yield(); rpc.disconnected()
        assertTrue(result.await().exceptionOrNull() is RpcFailure)
    }
    @Test fun rpcErrorAndTimeoutAreVisible() = runTest {
        val rpc = RpcClient(Fake(), timeoutMs = 10)
        val error = async { runCatching { rpc.request("bad") } }; yield()
        rpc.accept("""{"id":"1","error":{"message":"bad request"}}""")
        assertTrue(error.await().exceptionOrNull() is RpcFailure)
        assertTrue(assertFailsWith<RpcFailure> { rpc.request("never") }.message.orEmpty().contains("timeout"))
    }
}
