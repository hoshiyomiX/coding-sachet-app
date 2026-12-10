package app.codingsachet.core

import kotlinx.serialization.json.*
import kotlin.test.*

class TurnDiagnosticsTest {
    @Test fun measuresFirstDeltaAndTerminalTimingWithoutLoggingEachDelta() {
        var now = 100L
        val records = mutableListOf<JsonObject>()
        val telemetry = TurnDiagnostics({ records += it }, { now })
        telemetry.start()
        now = 150; telemetry.delta()
        now = 160; telemetry.delta()
        now = 300; telemetry.finish("interrupted")
        telemetry.finish("disconnected")
        assertEquals(listOf("turn_begin", "turn_first_delta", "turn_complete"), records.map { it["event"]!!.jsonPrimitive.content })
        assertEquals(50, records[1]["elapsedMs"]!!.jsonPrimitive.int)
        assertEquals(200, records.last()["elapsedMs"]!!.jsonPrimitive.int)
        assertEquals(2, records.last()["deltaCount"]!!.jsonPrimitive.int)
    }
    @Test fun noDeltaAndUnknownErrorsStillProduceSafeMetadata() {
        val records = mutableListOf<JsonObject>()
        val telemetry = TurnDiagnostics({ records += it }, { 0L })
        telemetry.start(); telemetry.error(429); telemetry.finish("private error text")
        assertEquals(429, records[1]["code"]!!.jsonPrimitive.int)
        assertEquals("unknown", records.last()["status"]!!.jsonPrimitive.content)
        assertEquals(0, records.last()["deltaCount"]!!.jsonPrimitive.int)
        assertFalse(records.toString().contains("private"))
    }
}
