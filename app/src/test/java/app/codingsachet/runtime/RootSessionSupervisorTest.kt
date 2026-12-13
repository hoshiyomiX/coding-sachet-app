package app.codingsachet.runtime

import app.codingsachet.core.RuntimePrivilege
import java.io.File
import kotlin.test.*

class RootSessionSupervisorTest {
    @Test fun delayedSyncAndStopCannotConsumeEachOthersAcknowledgements() {
        val exchange = RootControlExchange()
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val sync = workers.submit { exchange.run {
                events += "SYNC"; entered.countDown()
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                events += "SYNCED"
            } }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val attemptingStop = java.util.concurrent.CountDownLatch(1)
            val stop = workers.submit { attemptingStop.countDown(); exchange.run { events += "STOP"; events += "STOPPED" } }
            assertTrue(attemptingStop.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertFailsWith<java.util.concurrent.TimeoutException> { stop.get(100, java.util.concurrent.TimeUnit.MILLISECONDS) }
            release.countDown()
            sync.get(5, java.util.concurrent.TimeUnit.SECONDS)
            stop.get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(listOf("SYNC", "SYNCED", "STOP", "STOPPED"), events)
        } finally { release.countDown(); workers.shutdownNow() }
    }
    @Test fun failedSignalsCannotAcknowledgeSuccessfulCleanup() {
        exerciseCleanup(appDeath = false, failSignals = true)
    }
    @Test fun failedControlShutdownUsesIndependentRecoveryBeforeReportingSuccess() {
        val calls = mutableListOf<String>()
        RootSessionTermination.stopOrRecover(
            stop = { calls += "control"; error("broken FIFO") },
            recover = { calls += "recovery" },
        )
        assertEquals(listOf("control", "recovery"), calls)
        val failure = assertFailsWith<IllegalStateException> {
            RootSessionTermination.stopOrRecover(stop = { error("control") }, recover = { error("recovery") })
        }
        assertEquals("control", failure.message)
        assertEquals("recovery", failure.suppressed.single().message)
    }
    @Test fun rootGitTrustIsLimitedToTheBoundWorkspaceAndItsRepositories() {
        val script = RootSessionSupervisor.bootstrapScript(spec(), "123e4567-e89b-12d3-a456-426614174000")
        assertTrue(script.contains("GIT_CONFIG_COUNT='2'"))
        assertTrue(script.contains("GIT_CONFIG_KEY_0='safe.directory'"))
        assertTrue(script.contains("GIT_CONFIG_VALUE_0='/workspace'"))
        assertTrue(script.contains("GIT_CONFIG_VALUE_1='/workspace/*'"))
        assertFalse(script.contains("GIT_CONFIG_VALUE_0='*'"))
    }
    @Test fun stopAcknowledgementSurvivesMainChildExitDuringSlowOwnershipSync() {
        exerciseCleanup(appDeath = false)
    }

    @Test fun appDeathRestoresOwnershipAndLeavesNoTaggedDescendants() {
        exerciseCleanup(appDeath = true)
    }

    @Test fun ownershipSyncPausesWritersUntilMetadataRepairCompletes() {
        exerciseCleanup(appDeath = false, syncBeforeStop = true)
    }

    private fun exerciseCleanup(appDeath: Boolean, syncBeforeStop: Boolean = false, failSignals: Boolean = false) {
        org.junit.Assume.assumeTrue(File("/system/bin/sh").canExecute())
        val directory = kotlin.io.path.createTempDirectory("root-stop-protocol").toFile()
        val token = java.util.UUID.randomUUID().toString()
        val executor = java.util.concurrent.Executors.newCachedThreadPool()
        var launcher: Process? = null
        var reader: Process? = null
        var appProcess: Process? = null
        try {
            val controlIn = File(directory, "control.in")
            val controlOut = File(directory, "control.out")
            val rpcOut = File(directory, "rpc.out")
            for (fifo in listOf(controlIn, controlOut, rpcOut)) {
                assertEquals(0, ProcessBuilder("/system/bin/mkfifo", fifo.path).start().waitFor())
            }
            val counter = File(directory, "counter")
            counter.writeText("0")
            val counterPath = RuntimeLaunchSpec.shellQuote(counter.path)
            val worker = File(directory, "worker.sh").apply { writeText("trap '' TERM\nn=0\nwhile :; do n=\$((n+1)); printf '%s' \"\$n\" > $counterPath; /system/bin/sleep 0.1; done\n") }
            val fakeProot = File(directory, "proot.sh").apply {
                writeText("shift 2\ncase \"\$1\" in /bin/true) exit 0;; esac\n[ \"\${2-}\" != --version ] || exit 0\nexec /system/bin/sh ${RuntimeLaunchSpec.shellQuote(worker.path)}\n")
            }
            val restored = File(directory, "restored")
            val ownership = File(directory, "ownership.sh").apply {
                writeText((if (syncBeforeStop) "before=\$(/system/bin/cat $counterPath)\n" else "") +
                    "/system/bin/sleep 4\n" +
                    (if (syncBeforeStop) "[ \"\$before\" = \"\$(/system/bin/cat $counterPath)\" ] || exit 1\n" else "") +
                    "printf done > ${RuntimeLaunchSpec.shellQuote(restored.path)}\nexit 0\n")
            }
            appProcess = ProcessBuilder("/system/bin/sh", "-c", "echo \$\$; exec /system/bin/sleep 60").start()
            val appPid = appProcess!!.inputStream.bufferedReader().readLine().toInt()
            val pid = if (appDeath) appPid else File("/proc/self/stat").readText().substringBefore(' ').toInt()
            val stat = File("/proc/$pid/stat").readText().substringAfterLast(") ").split(' ')
            val launchSpec = RuntimeLaunchSpec(listOf("/system/bin/sh", fakeProot.path, "-w", "/workspace", "/usr/local/bin/codex", "app-server"),
                mapOf("SACHET_API_KEY" to "fixture"), RuntimePrivilege.ROOT)
            // Exercise the real protocol under this test UID; this substitution is not root acceptance.
            val script = RootSessionSupervisor.bootstrapScript(launchSpec, token, controlIn, controlOut, rpcOut, pid, stat[19].toLong(), ownership)
                .replace("/system/bin/id -u", "/system/bin/printf 0")
                .replace("/system/bin/id -ru", "/system/bin/printf 0")
            val file = File(directory, "launch.sh").apply {
                writeText(if (failSignals) script.replace("/system/bin/kill -\"\$signal\" \"\$pid\"", "/system/bin/false") else script)
            }
            java.io.RandomAccessFile(rpcOut, "rw").use {
                reader = ProcessBuilder("/system/bin/cat", controlOut.path).start()
                val lines = reader!!.inputStream.bufferedReader()
                launcher = ProcessBuilder("/system/bin/sh", file.path).apply {
                    environment()["SACHET_PROCESS_TOKEN"] = token
                }.redirectError(File(directory, "stderr")).start()
                launcher!!.outputStream.write("fixture\n".toByteArray())
                launcher!!.outputStream.flush()
                val hello = executor.submit<String> { lines.readLine() }.get(10, java.util.concurrent.TimeUnit.SECONDS)
                assertTrue(hello.startsWith("HELLO:$token:"), "$hello\n${File(directory, "stderr").readText()}")
                if (appDeath) {
                    appProcess!!.destroyForcibly().waitFor()
                    assertTrue(
                        launcher!!.waitFor(30, java.util.concurrent.TimeUnit.SECONDS),
                        "App-death cleanup timed out: restored=${restored.exists()}, stderr=${File(directory, "stderr").readText()}",
                    )
                    assertEquals("done", if (restored.exists()) restored.readText() else "missing", File(directory, "stderr").readText())
                    assertTrue(app.codingsachet.core.ProcessTokenScanner.findPids(token).isEmpty(), "Tagged fixture processes survived app death")
                    return
                }
                if (syncBeforeStop) {
                    executor.submit { controlIn.writeText("SYNC_OWNERSHIP:$token\n") }.get(5, java.util.concurrent.TimeUnit.SECONDS)
                    reader!!.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                    reader = ProcessBuilder("/system/bin/cat", controlOut.path).start()
                    val synced = try {
                        executor.submit<String?> { reader!!.inputStream.bufferedReader().readLine() }
                            .get(30, java.util.concurrent.TimeUnit.SECONDS)
                    } catch (failure: java.util.concurrent.TimeoutException) {
                        throw AssertionError("SYNC timed out: ${File(directory, "stderr").readText()}; restored=${restored.exists()}; launcherAlive=${launcher!!.isAlive}", failure)
                    }
                    assertEquals("OWNERSHIP_SYNCED:$token", synced, File(directory, "stderr").readText())
                }
                executor.submit { controlIn.writeText("STOP:$token\n") }.get(5, java.util.concurrent.TimeUnit.SECONDS)
                // Each protocol response opens the FIFO separately, so read it with a fresh cat.
                reader!!.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                reader = ProcessBuilder("/system/bin/cat", controlOut.path).start()
                val stopped = executor.submit<String?> { reader!!.inputStream.bufferedReader().readLine() }
                    .get(10, java.util.concurrent.TimeUnit.SECONDS)
                if (failSignals) {
                    assertEquals("CLEANUP_FAILED:$token", stopped, File(directory, "stderr").readText())
                    assertFalse(restored.exists(), "Metadata repair ran while writers survived")
                    return
                }
                assertEquals("STOPPED:$token", stopped, File(directory, "stderr").readText())
                assertTrue(launcher!!.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue(app.codingsachet.core.ProcessTokenScanner.findPids(token).isEmpty(), "Tagged root fixture processes survived STOP")
            }
        } finally {
            launcher?.destroyForcibly()
            appProcess?.destroyForcibly()
            reader?.destroyForcibly()
            val cleanup = File(directory, "cleanup.sh")
            val self = File("/proc/self/stat").readText().substringBefore(' ').toLong()
            val record = RootSessionRecord(token, self, 1, listOf(File("/data/user/0/test/projects")))
            cleanup.writeText(RootSessionJournal.recoveryScript(record, 10234, 10234)
                .substringBefore(RuntimeOwnership.helperScript(record.managedRoots, 10234, 10234)))
            val cleaning = ProcessBuilder("/system/bin/sh", cleanup.path).redirectOutput(File("/dev/null")).redirectError(File("/dev/null")).start()
            if (!cleaning.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) cleaning.destroyForcibly()
            executor.shutdownNow()
            directory.deleteRecursively()
        }
    }

    @Test fun naturalExitAlsoStopsDescendantsAndRestoresManagedOwnership() {
        val script = RootSessionSupervisor.bootstrapScript(spec(), "123e4567-e89b-12d3-a456-426614174000")
        val finalizer = script.substringAfter("status=\$?")
        assertTrue(finalizer.contains("signal_session TERM"), finalizer)
        assertTrue(finalizer.contains("signal_session KILL"), finalizer)
        assertTrue(finalizer.contains("\"\$ownership_script\""), finalizer)
    }

    @Test fun exitedProcessDoesNotInvalidateBufferedControlAcknowledgement() {
        assertEquals("STOPPED:token", RootControlRead.completed("STOPPED:token\n", processAlive = false))
        assertFails { RootControlRead.completed("", processAlive = false) }
        assertNull(RootControlRead.completed("", processAlive = true))
    }
    @Test fun workersExcludeTheirOwnActualPidAndSyncFailureKeepsStopAvailable() {
        val script = RootSessionSupervisor.bootstrapScript(spec(), "123e4567-e89b-12d3-a456-426614174000")
        assertTrue(script.contains("worker_pid=\${BASHPID:?}"), script)
        assertTrue(script.contains("\"\$pid\" = \"\${worker_pid-}\""), script)
        val failure = script.substringAfter("\"SYNC_OWNERSHIP:\$token\")").substringBefore(";;")
        assertFalse(failure.contains("return 125"), failure)
    }

    @Test fun stopQuiescesWritersBeforeFinalOwnershipAndAcknowledgement() {
        val script = RootSessionSupervisor.bootstrapScript(spec(), "123e4567-e89b-12d3-a456-426614174000")
        val stop = script.substringAfter("\"STOP:\$token\")").substringBefore(";;")
        assertTrue(stop.indexOf("signal_session KILL") >= 0, stop)
        assertTrue(stop.indexOf("\"\$ownership_script\"") > stop.indexOf("signal_session KILL"), stop)
        assertTrue(stop.indexOf("'STOPPED:") > stop.indexOf("\"\$ownership_script\""), stop)
    }
    @Test fun stopIsAttemptedEvenWhenOwnershipSyncFails() {
        val calls = mutableListOf<String>()
        val failure = runCatching {
            RootSessionTermination.finish(
                sync = { calls += "sync"; error("ownership unavailable") },
                stop = { calls += "stop"; "stopped" },
            )
        }.exceptionOrNull()
        assertEquals(listOf("sync", "stop"), calls)
        assertEquals("ownership unavailable", failure?.message)
    }

    private fun spec(key: String = "secret-value") = RuntimeLaunchSpec(
        listOf("/data/app/libproot.so", "--link2symlink", "-0", "-r", "/data/app/guest", "-b", "/dev", "-b", "/proc", "-w", "/workspace", "/usr/local/bin/codex", "app-server"),
        mapOf("SACHET_API_KEY" to key, "HOME" to "/data/data/app home", "SACHET_PROCESS_TOKEN" to "caller-token"), RuntimePrivilege.ROOT)

    @Test fun rootBootstrapDoesNotPutKeyInCommandOrScript() {
        val script = RootSessionSupervisor.bootstrapScript(spec(), "123e4567-e89b-12d3-a456-426614174000")
        assertFalse(script.contains("secret-value"))
        assertFalse(script.contains("SACHET_API_KEY=secret-value"))
        assertFalse(spec().argv.contains("secret-value"))
        assertTrue(script.contains("IFS= read -r SACHET_API_KEY"))
        assertTrue(script.contains("/usr/local/bin/codex"))
        assertTrue(script.contains("/bin/true"))
        assertTrue(script.contains("SACHET_PROCESS_TOKEN='123e4567-e89b-12d3-a456-426614174000'"))
        assertTrue(script.contains("rpc_out='/private/rpc.out'"))
    }

    @Test fun rootBootstrapChecksRealRootAndSeparatesControlAndRpcPipes() {
        val script = RootSessionSupervisor.bootstrapScript(spec(), "123e4567-e89b-12d3-a456-426614174000")
        assertTrue(script.contains("/system/bin/id -u"))
        assertTrue(script.contains("/system/bin/id -ru"))
        assertTrue(script.contains("SYNC_OWNERSHIP:"))
        assertTrue(script.contains("STOP:"))
        assertTrue(script.contains("HELLO:%s:%s:%s:%s:%s"))
        assertTrue(script.contains("rpc_out='/private/rpc.out'"))
    }

    @Test fun controlSupervisorReopensFifoAfterEachSingleCommandWriterCloses() {
        val script = RootSessionSupervisor.bootstrapScript(spec(), "123e4567-e89b-12d3-a456-426614174000")
        assertTrue(script.contains("while :; do\n    while IFS= read -r message"), script)
        assertTrue(script.contains("done < \"\$control_in\"\n  done"), script)
    }

    @Test fun handshakeRejectsWrongTokenUidAndMalformedPid() {
        assertFails { RootHandshake.parse("HELLO:wrong:0:0:123:99", "123e4567-e89b-12d3-a456-426614174000") }
        assertFails { RootHandshake.parse("HELLO:123e4567-e89b-12d3-a456-426614174000:2000:2000:123:99", "123e4567-e89b-12d3-a456-426614174000") }
        assertFails { RootHandshake.parse("HELLO:123e4567-e89b-12d3-a456-426614174000:0:0:nope:99", "123e4567-e89b-12d3-a456-426614174000") }
    }

    @Test fun generatedRootBootstrapParsesAsPosixShell() {
        val script = RootSessionSupervisor.bootstrapScript(spec(), "123e4567-e89b-12d3-a456-426614174000")
        val file = File.createTempFile("sachet-root-launch", ".sh")
        try {
            file.writeText(script)
            val process = ProcessBuilder("sh", "-n", file.absolutePath).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, process.waitFor(), output)
        } finally { file.delete() }
    }

    @Test fun commandsAreRenderedAsShellLiteralsAndRpcStdinIsPreserved() {
        val script = RootSessionSupervisor.bootstrapScript(spec(), "123e4567-e89b-12d3-a456-426614174000")
        assertTrue(script.contains("HOME='/data/data/app home'"), script)
        assertTrue(script.contains("'/usr/local/bin/codex' '--version'"), script)
        assertTrue(script.contains("exec 3<&0"), script)
        assertTrue(script.contains("<&3"), script)
        assertFalse(script.contains("if ! \$version"), script)
        assertFalse(script.contains("if ! \$marker"), script)
    }

    @Test fun rootSpecAddsHostBindWithoutChangingManagedBinds() {
        val args = RootSessionSupervisor.rootArgv(listOf("/proot", "-r", "/guest", "-b", "/project:/workspace", "-w", "/workspace", "/bin/sh"), File("/guest"))
        assertTrue(args.windowed(2).any { it == listOf("-b", "/:/host") })
        assertTrue(args.contains("/project:/workspace"))
        assertTrue(args.contains("/bin/sh"))
    }
}
