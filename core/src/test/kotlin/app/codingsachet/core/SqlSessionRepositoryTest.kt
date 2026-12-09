package app.codingsachet.core

import java.nio.file.Files
import kotlin.test.*

class SqlSessionRepositoryTest {
    private fun fixture(test: (SqlSessionRepository, PythonSqlite, java.io.File) -> Unit) {
        val root = Files.createTempDirectory("sql-sessions").toFile()
        try { PythonSqlite(root.resolve("sessions.db")).use { db -> test(SqlSessionRepository(db), db, root) } }
        finally { root.deleteRecursively() }
    }

    @Test fun transcriptBeyondEightMiBLoadsInBoundedStableWindows() = fixture { repo, _, _ ->
        val messages = (0 until 40).map { Message(if (it % 2 == 0) "user" else "assistant", "message-$it " + "x".repeat(240_000)) }
        val saved = repo.save(ChatSession("large", "demo", messages = messages))
        assertEquals(40, saved.totalMessages)
        val history = repo.history().single()
        assertTrue(history.messages.isEmpty(), "history must not hydrate transcripts")
        val latest = repo.load("large")!!
        assertTrue(latest.messageOffset > 0)
        assertTrue(latest.messages.size <= 50)
        assertTrue(latest.messages.sumOf { it.text.toByteArray().size } <= 4 * 1024 * 1024)
        val all = mutableListOf<Message>(); var before: Int? = null
        do {
            val page = repo.load("large", before)!!
            assertTrue(page.messages.all { it.localId.isNotEmpty() })
            all.addAll(0, page.messages); before = page.messageOffset
        } while (before != 0)
        assertEquals(messages.map { it.text }, all.map { it.text })
        assertEquals(40, all.map { it.localId }.toSet().size)
        assertEquals(all[2].localId, repo.messageAt("large", 2)!!.localId)
    }

    @Test fun staleWindowCannotOverwriteOrTruncateUnseenMessages() = fixture { repo, db, _ ->
        repo.save(ChatSession("chat", "demo", messages = (0 until 80).map { Message("user", "prompt-$it") }))
        val old = repo.load("chat", 20)!!
        val tail = repo.load("chat")!!
        val appended = repo.save(tail.copy(messages = tail.messages + Message("user", "newest")))
        assertFails { repo.save(old.copy(draft = "stale")) }
        val beforeChanges = db.query("SELECT total_changes()", emptyList()).single().single()!!.toLong()
        repo.save(appended.copy(draft = "metadata only"))
        val changes = db.query("SELECT total_changes()", emptyList()).single().single()!!.toLong() - beforeChanges
        assertTrue(changes <= 2, "unchanged transcript rows must not be rewritten: $changes")
        assertEquals(81, repo.load("chat")!!.totalMessages)
        assertEquals("newest", repo.load("chat")!!.messages.last().text)
    }

    @Test fun explicitTruncationAndRecoveryMarkerCommitTogether() = fixture { repo, _, _ ->
        repo.save(ChatSession("chat", "demo", threadId = "native", messages = (0 until 100).map { Message("user", "prompt-$it") }))
        val old = repo.load("chat", 30)!!
        val pending = PendingResend("native", listOf("verified"), 20, "edited")
        repo.save(old.copy(messages = old.messages.take(20), pendingResend = pending), truncateAt = 20)
        val loaded = repo.load("chat")!!
        assertEquals(20, loaded.totalMessages)
        assertEquals(pending, loaded.pendingResend)
        assertNull(repo.messageAt("chat", 20))
    }

    @Test fun failedWriteRollsBackRowsMetadataAndMigration() = fixture { repo, db, root ->
        val original = repo.save(ChatSession("chat", "demo", messages = listOf(Message("user", "retained"))))
        var fail = true
        val faulty = object : SqlDriver by db {
            override fun execute(sql: String, args: List<String?>) {
                if (fail && sql.startsWith("INSERT") && sql.contains("INTO messages")) { fail = false; error("disk write interrupted") }
                db.execute(sql, args)
            }
        }
        val broken = SqlSessionRepository(faulty)
        assertFails { broken.save(original.copy(messages = original.messages + Message("assistant", "must roll back"), draft = "uncommitted")) }
        assertEquals(listOf("retained"), repo.load("chat")!!.messages.map { it.text })
        assertEquals("", repo.load("chat")!!.draft)
        val legacy = SessionStore(root.resolve("legacy"))
        legacy.save(ChatSession("import", "demo", messages = listOf(Message("user", "legacy")), pendingCompaction = PendingCompaction("native", emptyList())))
        val bytes = root.resolve("legacy/import.json").readBytes()
        fail = true
        assertFails { broken.migrate(legacy) }
        assertNull(repo.load("import"))
        broken.migrate(legacy)
        val first = broken.load("import")!!
        broken.migrate(legacy)
        assertEquals(first, broken.load("import"))
        assertNotNull(first.pendingCompaction)
        assertContentEquals(bytes, root.resolve("legacy/import.json").readBytes())
    }
    @Test fun recordAndSessionLimitsRejectWritesWithoutRemovingExistingHistory() = fixture { repo, _, _ ->
        val original = repo.save(ChatSession("kept", "demo", messages = listOf(Message("user", "kept"))))
        assertFails { repo.save(original.copy(messages = original.messages + Message("assistant", "x".repeat(8 * 1024 * 1024)))) }
        assertEquals("kept", repo.load("kept")!!.messages.single().text)
        repeat(99) { repo.save(ChatSession("session-$it", "demo")) }
        assertFails { repo.save(ChatSession("overflow", "demo")) }
        assertEquals(100, repo.history().size)
        assertNotNull(repo.load("kept"))
    }

    @Test fun androidSizedCursorWindowsCanReadMigrateAndCompareLargeSerializedMessages() = fixture { _, db, root ->
        val legacy = SessionStore(root.resolve("legacy-large"))
        val text = "漢😀é".repeat(350_000)
        legacy.save(ChatSession("large-row", "demo", messages = listOf(Message("user", text))))
        val limited = SqlSessionRepository(CursorWindowLimitedDriver(db, 1024 * 1024))
        limited.migrate(legacy)
        assertEquals(text, limited.load("large-row")!!.messages.single().text)
        assertEquals(text, limited.messageAt("large-row", 0)!!.text)
        limited.save(limited.load("large-row")!!.copy(draft = "safe"))
        assertEquals("safe", limited.load("large-row")!!.draft)
    }

    @Test fun largeMetadataAndToolPagesDoNotOverflowTheCursorWindow() = fixture { base, db, _ ->
        repeat(24) { index -> base.save(ChatSession("metadata-$index", "demo", draft = "m".repeat(50_000))) }
        val owner = base.save(ChatSession("tools", "demo", threadId = "thread", messages = listOf(Message("assistant", "reply"))))
        base.saveTools("tools", (0 until 30).map { NativeTool("item-$it", "commandExecution", "cmd", "completed", "o".repeat(50_000),
            threadId = "thread", turnId = "turn", messagePosition = 0) })
        val limited = SqlSessionRepository(CursorWindowLimitedDriver(db, 1024 * 1024))
        assertEquals(25, limited.history().size)
        assertEquals(30, limited.toolPage(owner.id, "thread", "turn").items.size)
    }
}

private class CursorWindowLimitedDriver(private val delegate: SqlDriver, private val maxWindowBytes: Int) : SqlDriver by delegate {
    override fun query(sql: String, args: List<String?>): List<List<String?>> = delegate.query(sql, args).also { rows ->
        val bytes = rows.sumOf { row -> row.sumOf { it?.toByteArray()?.size ?: 0 } }
        check(bytes <= maxWindowBytes) { "Row too big to fit into CursorWindow ($bytes > $maxWindowBytes)" }
    }
}
