package app.codingsachet.core

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class CapacityTest {
    private fun fixture(test: (File, SessionStore, Workspace) -> Unit) {
        val root = Files.createTempDirectory("capacity-test").toFile()
        try { test(root, SessionStore(File(root, "sessions")), Workspace(File(root, "projects"), File(root, "snapshots"))) }
        finally { root.deleteRecursively() }
    }
    @Test fun deletingASessionRecoversCapacityWithoutLosingOtherHistory() = fixture { _, store, _ ->
        repeat(100) { store.save(ChatSession("session-$it", "demo")) }
        assertFails { store.save(ChatSession("session-100", "demo")) }
        store.save(ChatSession("session-1", "demo", messages = listOf(Message("user", "retained"))))
        store.delete("session-0"); store.save(ChatSession("session-100", "demo"))
        assertEquals(100, store.history().size)
        assertEquals("retained", store.history().single { it.id == "session-1" }.messages.single().text)
    }
    @Test fun sessionDeletionRejectsUnsafeIdsAndRemovesRecoveryCompanions() = fixture { root, store, _ ->
        store.save(ChatSession("keep", "demo"))
        for (id in listOf("../keep", "", ".", "/keep", "keep.json")) assertFails { store.delete(id) }
        File(root, "sessions/keep.json.bak").writeText("old backup")
        File(root, "sessions/keep.json.new").writeText("pending write")
        store.delete("keep")
        assertTrue(File(root, "sessions").listFiles()!!.isEmpty())
    }
    @Test fun cleanupKeepsSnapshotsSharedByRemainingSessions() = fixture { root, store, workspace ->
        File(workspace.project("demo"), "a").writeText("original")
        val shared = workspace.snapshot("demo"); val unused = workspace.snapshot("demo")
        store.save(ChatSession("one", "demo", snapshot = shared)); store.save(ChatSession("two", "demo", snapshot = shared))
        store.delete("one")
        assertEquals(1, workspace.cleanupSnapshots(store.snapshotReferences()))
        assertTrue(File(root, "snapshots/$shared").isDirectory); assertFalse(File(root, "snapshots/$unused").exists())
        assertEquals("original", File(workspace.project("demo"), "a").readText())
        store.delete("two"); assertEquals(1, workspace.cleanupSnapshots(store.snapshotReferences()))
    }
    @Test fun unreadableSessionBlocksCleanupInsteadOfDroppingItsUnknownReferences() = fixture { root, store, workspace ->
        val id = workspace.snapshot("demo")
        File(root, "sessions/broken.json").writeText("{broken")
        assertFails { workspace.cleanupSnapshots(store.snapshotReferences()) }
        assertTrue(File(root, "snapshots/$id").exists())
    }
    @Test fun snapshotCleanupRejectsUnsafeIdsAndNeverTraversesDirectoryLinks() = fixture { root, _, workspace ->
        val id = workspace.snapshot("demo")
        assertFails { workspace.cleanupSnapshots(setOf("../../outside")) }
        val outside = File(root, "outside").apply { mkdir() }; File(outside, "keep").writeText("private")
        Files.createSymbolicLink(File(root, "snapshots/00000000-0000-0000-0000-000000000001").toPath(), outside.toPath())
        assertFails { workspace.cleanupSnapshots(emptySet()) }
        assertTrue(File(root, "snapshots/$id").exists()); assertEquals("private", File(outside, "keep").readText())
    }
    @Test fun wakeLockRenewsAfterIdleAndNeverAccumulatesReferences() {
        var held = false; var acquisitions = 0; var releases = 0
        val lock = ActiveWorkLock({ held }, { timeout -> assertEquals(16 * 60 * 1000L, timeout); held = true; acquisitions++ }, { held = false; releases++ })
        lock.update(true); lock.update(true)
        assertEquals(1, acquisitions)
        lock.update(false); lock.update(false); assertEquals(1, releases)
        lock.update(true); assertEquals(2, acquisitions)
        held = false; lock.update(true); assertEquals(3, acquisitions)
    }
    @Test fun activeWakeLockCanRenewItsLeaseWithoutTogglingWorkState() {
        var held = false; var acquisitions = 0; var releases = 0
        val lock = ActiveWorkLock({ held }, { held = true; acquisitions++ }, { held = false; releases++ })
        lock.update(true)
        lock.renew()
        lock.update(true)
        assertEquals(2, acquisitions)
        assertEquals(1, releases)
        lock.update(false)
        lock.renew()
        assertEquals(2, acquisitions)
        assertEquals(2, releases)
    }
}
