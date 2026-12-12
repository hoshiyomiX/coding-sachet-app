package app.codingsachet.runtime

import app.codingsachet.core.RootStatus
import app.codingsachet.core.RuntimePrivilege
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.*

class RootAccessManagerTest {
    private class MemoryLatch : RootLatchStore {
        var value: RootStatus? = null
        override suspend fun read() = value
        override suspend fun write(status: RootStatus?) { value = status }
    }

    private fun manager(
        paths: List<File> = listOf(File("/system/bin/su")),
        latch: RootLatchStore = MemoryLatch(),
        calls: AtomicInteger = AtomicInteger(),
        result: RootCommandResult = RootCommandResult(0, "0\n", ""),
        runner: RootCommandRunner = RootCommandRunner { _, _, timeoutMs ->
            assertEquals(30_000L, timeoutMs)
            calls.incrementAndGet()
            result
        },
        probeTimeoutMs: Long = 30_000L,
    ) = RootAccessManager(paths, runner, latch, probeTimeoutMs = probeTimeoutMs)

    @Test fun missingSuStaysAppUidWithoutProbing() = runBlocking {
        val calls = AtomicInteger()
        val resolution = manager(paths = emptyList(), calls = calls).resolve()
        assertEquals(RuntimePrivilege.APP_UID, resolution.access.privilege)
        assertEquals(RootStatus.UNAVAILABLE, resolution.access.rootStatus)
        assertNull(resolution.grant)
        assertEquals(0, calls.get())
    }

    @Test fun nonzeroExitIsDeniedAndLatchSurvivesRecreation() = runBlocking {
        val latch = MemoryLatch()
        val calls = AtomicInteger()
        val first = manager(latch = latch, calls = calls, result = RootCommandResult(1, "", "denied")).resolve()
        val second = manager(latch = latch, calls = calls).resolve()
        assertEquals(RootStatus.DENIED, first.access.rootStatus)
        assertEquals(RootStatus.DENIED, second.access.rootStatus)
        assertEquals(1, calls.get())
        assertNull(second.grant)
    }

    @Test fun malformedOrNonRootIdIsIncompatible() = runBlocking {
        for (output in listOf("root\n", "2000\n")) {
            val result = manager(result = RootCommandResult(0, output, "")).resolve()
            assertEquals(RootStatus.INCOMPATIBLE, result.access.rootStatus, output)
            assertNull(result.grant)
        }
    }

    @Test fun verifiedHostUidZeroProducesGrantButKeepsAppPrivilegeUntilLaunch() = runBlocking {
        val result = manager().resolve()
        assertEquals(RuntimePrivilege.APP_UID, result.access.privilege)
        assertEquals(RootStatus.GRANTED, result.access.rootStatus)
        assertEquals(0, result.grant?.hostUid)
        assertEquals(File("/system/bin/su"), result.grant?.suPath)
    }

    @Test fun termuxSuIsNeverUsedAsAnApkRootGrant() = runBlocking {
        val calls = AtomicInteger()
        val result = manager(paths = listOf(File("/data/data/com.termux/files/usr/bin/su")), calls = calls).resolve()
        assertEquals(RootStatus.UNAVAILABLE, result.access.rootStatus)
        assertEquals(0, calls.get())
    }

    @Test fun repeatedRequestsUseOneProbeAndExplicitRetryClearsLatch() = runBlocking {
        val latch = MemoryLatch()
        val calls = AtomicInteger()
        val denied = manager(latch = latch, calls = calls, result = RootCommandResult(1, "", "")).resolve()
        assertEquals(RootStatus.DENIED, denied.access.rootStatus)
        assertEquals(RootStatus.DENIED, manager(latch = latch, calls = calls).resolve().access.rootStatus)
        val granted = manager(latch = latch, calls = calls).resolve(retry = true)
        assertEquals(RootStatus.GRANTED, granted.access.rootStatus)
        assertEquals(2, calls.get())
        assertNull(latch.value)
    }

    @Test fun timeoutIsBoundedAndPersistedWithoutLeavingRootGrant() = runBlocking {
        val latch = MemoryLatch()
        val cancelled = CompletableDeferred<Unit>()
        val result = manager(
            latch = latch,
            runner = RootCommandRunner { _, _, timeoutMs ->
                assertEquals(10L, timeoutMs)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            },
            probeTimeoutMs = 10L,
        ).resolve()
        assertEquals(RootStatus.TIMED_OUT, result.access.rootStatus)
        assertNull(result.grant)
        assertTrue(cancelled.isCompleted)
        assertEquals(RootStatus.TIMED_OUT, latch.value)
    }

    @Test fun cancellationDoesNotPublishLateGrantOrLeaveChildRunning() = runBlocking {
        val cancelled = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            manager(
                runner = RootCommandRunner { _, _, _ ->
                    entered.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                },
                probeTimeoutMs = 30_000L,
            ).resolve()
        }
        entered.await()
        job.cancelAndJoin()
        assertTrue(cancelled.isCompleted)
    }
}
