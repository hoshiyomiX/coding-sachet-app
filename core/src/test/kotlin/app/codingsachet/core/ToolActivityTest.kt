package app.codingsachet.core

import java.nio.file.Files
import kotlinx.serialization.json.*
import kotlin.test.*

class ToolActivityTest {
    @Test fun mixedStatusesSummarizeTheWholeTurnInsteadOfTheLastItem() {
        val summary = toolSummary(listOf(
            NativeTool("a", "commandExecution", "one", "completed"),
            NativeTool("b", "mcpToolCall", "two", "failed"),
            NativeTool("c", "dynamicToolCall", "three", "inProgress")))
        assertEquals(1, summary.running); assertEquals(1, summary.failed); assertEquals(1, summary.completed)
    }
    @Test fun nativeToolTextIsParsedMarkedWhenTruncatedAndSanitizedAcrossDeltas() {
        var tools = NativeChat.item(emptyList(), Json.parseToJsonElement("""{"id":"mcp","type":"mcpToolCall","tool":"read","status":"completed","result":{"content":[{"type":"text","text":"visible"},{"type":"image","data":"hidden-image"}]}}""").jsonObject)
        assertEquals("visible", tools.single().output)
        tools = NativeChat.item(tools, Json.parseToJsonElement("""{"id":"dynamic","type":"dynamicToolCall","tool":"run","status":"inProgress"}""").jsonObject)
        tools = NativeChat.delta(tools, "dynamic", "prefix secret-", "secret-key")
        assertFalse(tools.last().output.contains("secret-"))
        assertFalse(Json.encodeToString(NativeTool.serializer(), tools.last()).contains("secret-"))
        tools = NativeChat.delta(tools, "dynamic", "key tail", "secret-key")
        assertEquals("prefix [redacted] tail", tools.last().output)
        tools = NativeChat.delta(tools, "dynamic", "x".repeat(20_000), "secret-key")
        assertTrue(tools.last().outputTruncated)
        assertTrue(tools.last().totalOutputChars > tools.last().output.length)
        assertTrue(tools.last().output.length <= 16_000)
    }
    @Test fun toolRowsSurviveReloadArePagedAndTruncateWithTheirTurns() {
        val root = Files.createTempDirectory("tools-sql").toFile()
        try { PythonSqlite(root.resolve("history.db")).use { db ->
            val repo = SqlSessionRepository(db)
            var session = repo.save(ChatSession("chat", "demo", threadId = "thread", messages = List(4) { Message("user", "message-$it") }))
            val tools = (0 until 120).map { NativeTool("tool-$it", "commandExecution", "command-$it", if (it == 10) "failed" else "completed",
                threadId = "thread", turnId = if (it < 70) "first" else "second", messagePosition = if (it < 70) 0 else 2) }
            repo.saveTools(session.id, tools)
            val first = repo.toolPage(session.id, "thread", "first")
            assertEquals(50, first.items.size)
            assertEquals(70, first.total)
            assertEquals(ToolSummary(completed = 69, failed = 1), repo.toolSummary(session.id, "thread", "first"))
            val page = repo.toolPage(session.id, "thread", "first", before = first.before)
            assertEquals(20, page.items.size)
            assertEquals(70, (first.items + page.items).map { it.id }.toSet().size)
            assertFalse(page.items.any { it.turnId != "first" })
            val reopened = SqlSessionRepository(db)
            assertEquals(120, reopened.toolCounts(session.id).values.sum())
            session = repo.save(session.copy(messages = session.messages.take(2), pendingResend = PendingResend("thread", listOf("first"), 2, "edit")), truncateAt = 2)
            assertEquals(70, repo.toolCounts(session.id).values.sum())
            assertNotNull(session.pendingResend)
            assertTrue(repo.toolPage(session.id, "thread", "second").items.isEmpty())
        } } finally { root.deleteRecursively() }
    }
    @Test fun toolFailureRollsBackMessagesAndPendingRecoveryMetadata() {
        val root = Files.createTempDirectory("tools-rollback").toFile()
        try { PythonSqlite(root.resolve("history.db")).use { db ->
            val repo = SqlSessionRepository(db)
            val pending = PendingResend("thread", emptyList(), 0, "draft")
            val saved = repo.save(ChatSession("chat", "demo", messages = listOf(Message("user", "kept")), pendingResend = pending))
            val failing = SqlSessionRepository(object : SqlDriver by db {
                override fun execute(sql: String, args: List<String?>) {
                    if (sql.startsWith("INSERT INTO tools")) error("disk full")
                    db.execute(sql, args)
                }
            })
            assertFails { failing.save(saved.copy(pendingResend = null, messages = saved.messages + Message("assistant", "uncommitted")),
                tools = listOf(NativeTool("item", "commandExecution", "tool", "completed", threadId = "thread", turnId = "turn", messagePosition = 0))) }
            assertEquals(pending, repo.load("chat")!!.pendingResend)
            assertEquals(listOf("kept"), repo.load("chat")!!.messages.map { it.text })
            assertTrue(repo.toolCounts("chat").isEmpty())
        } } finally { root.deleteRecursively() }
    }
}
