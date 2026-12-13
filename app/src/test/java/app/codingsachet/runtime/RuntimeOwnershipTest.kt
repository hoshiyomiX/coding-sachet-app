package app.codingsachet.runtime

import java.io.File
import kotlin.test.*

class RuntimeOwnershipTest {
    @Test fun recoveryDoesNotRepairMetadataOrSucceedWhenSignalsFail() {
        org.junit.Assume.assumeTrue(File("/system/bin/sh").canExecute())
        val token = java.util.UUID.randomUUID().toString()
        val child = ProcessBuilder("/system/bin/sh", "-c", "trap '' TERM; while :; do /system/bin/sleep 1; done")
            .apply { environment()["SACHET_PROCESS_TOKEN"] = token }.start()
        val directory = kotlin.io.path.createTempDirectory("recovery-survivor").toFile()
        try {
            val record = RootSessionRecord(token, File("/proc/self/stat").readText().substringBefore(' ').toLong(), 1L, roots)
            val marker = File(directory, "metadata-ran")
            val script = RootSessionJournal.recoveryScript(record, 10234, 10234)
                .substringBefore(RuntimeOwnership.helperScript(roots, 10234, 10234))
                .replace("/system/bin/kill -\"\$signal\" \"\$candidate\"", "/system/bin/false") +
                "\nprintf changed > ${RuntimeLaunchSpec.shellQuote(marker.path)}\n"
            val file = File(directory, "recover.sh").apply { writeText(script) }
            val recovery = ProcessBuilder("/system/bin/sh", file.path).start()
            try {
                assertTrue(recovery.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                assertNotEquals(0, recovery.exitValue())
                assertFalse(marker.exists())
            } finally { recovery.destroyForcibly() }
        } finally { child.destroyForcibly(); directory.deleteRecursively() }
    }
    @Test fun writableRuntimeStateStaysOutsideImmutableGuestPayloadsAndInsideRecoveryRoots() {
        val directory = kotlin.io.path.createTempDirectory("runtime-writable").toFile()
        try {
            val paths = RuntimeWritablePaths(directory)
            paths.prepare()
            assertTrue(paths.roots.all { it.isDirectory && it.parentFile == File(directory, "runtime-writable") })
            assertEquals(setOf("home", "tmp", "proot"), paths.roots.map { it.name }.toSet())
            assertEquals(listOf("-b", "${paths.home.path}:/root", "-b", "${paths.temporary.path}:/tmp"), paths.bindArguments)
            assertFalse(File(directory, "runtime/rootfs").exists())
        } finally { directory.deleteRecursively() }
    }
    @Test fun recoveryTimeoutReapsItsLauncherAndReportsFailure() {
        org.junit.Assume.assumeTrue(File("/system/bin/sleep").canExecute())
        val process = ProcessBuilder("/system/bin/sleep", "30").start()
        try {
            assertFailsWith<IllegalStateException> { RootRecoveryWait.await(process, 25) }
            assertFalse(process.isAlive, "Recovery launcher survived its timeout")
        } finally { process.destroyForcibly() }
    }
    private val roots = listOf(File("/data/user/0/app/files/projects/example"), File("/data/user/0/app/files/codex-home"))

    @Test fun recoveryUsesOneGracePeriodForAllTaggedChildren() {
        org.junit.Assume.assumeTrue(File("/system/bin/sh").canExecute())
        val token = java.util.UUID.randomUUID().toString()
        val children = (1..5).map {
            ProcessBuilder("/system/bin/sh", "-c", "trap '' TERM; while :; do /system/bin/sleep 1; done")
                .apply { environment()["SACHET_PROCESS_TOKEN"] = token }.start()
        }
        val directory = kotlin.io.path.createTempDirectory("recovery-collective").toFile()
        try {
            // Exercise the real recovery process scan/signalling independently of metadata
            // synchronization, which needs Android root and private APK directories.
            val record = RootSessionRecord(token, File("/proc/self/stat").readText().substringBefore(' ').toLong(), 1L, roots)
            val grace = File(directory, "grace-count")
            val script = RootSessionJournal.recoveryScript(record, 10234, 10234)
                .substringBefore(RuntimeOwnership.helperScript(roots, 10234, 10234))
                .replace("/system/bin/sleep 1", "{ printf 'grace\\n' >> ${RuntimeLaunchSpec.shellQuote(grace.path)}; /system/bin/sleep 1; }") + "\nexit 0\n"
            val file = File(directory, "recover.sh").apply { writeText(script) }
            val recovery = ProcessBuilder("/system/bin/sh", file.path).start()
            try {
                assertTrue(recovery.waitFor(30, java.util.concurrent.TimeUnit.SECONDS), "Recovery exceeded the production cleanup deadline")
                assertEquals(0, recovery.exitValue())
                assertEquals(listOf("grace"), grace.readLines(), "Recovery must share one grace period across all children")
                children.forEach { assertTrue(it.waitFor(1, java.util.concurrent.TimeUnit.SECONDS), "Tagged child survived recovery") }
            } finally { recovery.destroyForcibly() }
        } finally {
            children.forEach { it.destroyForcibly() }
            directory.deleteRecursively()
        }
    }

    @Test fun bootstrapRecoveryFindsTaggedChildrenWithoutRecordedChildPid() {
        val script = RootSessionJournal.recoveryScript(RootSessionRecord(
            "123e4567-e89b-12d3-a456-426614174000", 123L, 456L, roots
        ), 10234, 10234)
        assertTrue(script.contains("/proc/[0-9]*"), script)
        assertTrue(script.contains("SACHET_PROCESS_TOKEN="), script)
    }

    @Test fun unreadableOrInvalidSessionRootCannotMasqueradeAsNoRecovery() {
        val root = kotlin.io.path.createTempDirectory("session-root-file").toFile()
        val notDirectory = File(root, "not-a-directory").apply { writeText("x") }
        try {
            val supervisor = RootSessionSupervisor(notDirectory, roots, 10234)
            assertFailsWith<IllegalStateException> { supervisor.hasPendingRecovery() }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun helperUsesNoFollowTraversalAndRestoresOnlyManagedOwners() {
        val script = RuntimeOwnership.helperScript(roots, 10234, 10234)
        assertFalse(script.contains("find "), script)
        assertTrue(script.contains("exec "), script)
        assertTrue(script.contains("10234 10234"), script)
        assertFalse(script.contains("chmod 777"), script)
        assertFalse(script.contains("/host"), script)
        assertFalse(script.contains("rm -"), script)
    }

    @Test fun helperRejectsFilesystemRootsHostMountsAndRelativePaths() {
        listOf(File("/"), File("/host/data"), File("relative/path")).forEach { root ->
            assertFails { RuntimeOwnership.helperScript(listOf(root), 10234, 10234) }
        }
    }

    @Test fun helperStopsOnPartialMetadataFailureWithoutWeakeningModes() {
        val script = RuntimeOwnership.helperScript(roots, 10234, 10234)
        assertTrue(script.startsWith("#!/system/bin/sh\nset -eu"), script)
        assertTrue(script.contains("10234 10234"), script)
        assertTrue(script.contains("exit 1"), script)
        assertFalse(script.contains("chmod"), script)
    }

    @Test fun rootSessionJournalContainsOnlyRecoverableIdentityAndCanBeCleared() {
        val directory = createTempDir("root-session-journal")
        try {
            val journal = RootSessionJournal(directory, RootSessionRecord(
                token = "123e4567-e89b-12d3-a456-426614174000",
                appPid = 123L,
                appStart = 456L,
                managedRoots = roots
            ))
            journal.write()
            val parsed = RootSessionJournal.read(journal.file)
            assertEquals(123L, parsed.appPid)
            assertEquals(456L, parsed.appStart)
            assertEquals(roots.map { it.absolutePath }, parsed.managedRoots.map { it.absolutePath })
            assertFalse(journal.file.readText().contains("secret"))
            journal.clear()
            assertFalse(journal.file.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun liveChildJournalAtomicallyReplacesBootstrapIdentity() {
        val directory = kotlin.io.path.createTempDirectory("root-journal-replace").toFile()
        try {
            val token = "123e4567-e89b-12d3-a456-426614174000"
            RootSessionJournal(directory, RootSessionRecord(token, 123L, 456L, roots)).write()
            RootSessionJournal(directory, RootSessionRecord(token, 123L, 456L, roots, 789L, 1011L)).write()
            val current = RootSessionJournal.read(File(directory, "journal"))
            assertEquals(789L, current.childPid)
            assertEquals(1011L, current.childStart)
        } finally {
            directory.deleteRecursively()
        }
    }
}
