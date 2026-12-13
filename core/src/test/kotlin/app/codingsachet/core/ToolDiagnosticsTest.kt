package app.codingsachet.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ToolDiagnosticsTest {
    @Test fun inactiveAndUnknownMetadataCannotLeakBodies() {
        val records = mutableListOf<JsonObject>()
        val trace = ToolDiagnostics { records.add(it) }
        val projection = ToolOutputProjection("private-body", ToolOutputKind.NotExposed)
        trace.item("private-id", "private-kind", "private", "private", projection, 99999, false)
        assertTrue(records.isEmpty())
        trace.start()
        trace.item("private-id", "private-kind", "private", "private", projection, 99999, false)
        assertFalse(records.toString().contains("private"))
        assertEquals(16000, records.single()["visibleChars"]!!.jsonPrimitive.int)
        trace.finish()
        trace.item("other", "webSearch", "completed", "completed", projection, 0, false)
        assertEquals(1, records.size)
    }
    @Test fun correlatesDeduplicatesAndBoundsRecords() {
        val records = mutableListOf<JsonObject>()
        val trace = ToolDiagnostics(records::add)
        trace.start()
        val projection = ToolOutputProjection("text", ToolOutputKind.Text)
        trace.item("private-id", "webSearch", "started", "inProgress", projection, 4, false)
        trace.item("private-id", "webSearch", "completed", "completed", projection, 4, false)
        trace.item("private-id", "webSearch", "completed", "completed", projection, 4, false)
        assertEquals(2, records.size)
        assertEquals(records[0]["itemSequence"], records[1]["itemSequence"])
        assertFalse(records.toString().contains("private-id"))
        repeat(300) { trace.item("id$it", "webSearch", "completed", "completed", projection, 4, false) }
        assertEquals(1, records.count { it["event"]?.jsonPrimitive?.content == "tool_trace_limit" })
        assertTrue(records.size <= 513)
        trace.finish()
        trace.start()
        trace.item("new", "webSearch", "completed", "completed", projection, 4, false)
        assertEquals(2L, records.last()["turnSequence"]!!.jsonPrimitive.long)
        assertEquals(1, records.last()["itemSequence"]!!.jsonPrimitive.int)
    }
}
