package app.codingsachet.core

import kotlin.test.*

class ToolFailureTest {
    @Test fun onlyFailedRuntimeEvidenceEscalates() {
        for (output in listOf("", "fatal: not a git repository", "Permission denied", "command not found"))
            for (code in listOf(1, 2, 127)) assertNull(toolFailureNotice(tool(output, code)))
        assertNull(toolFailureNotice(tool("bwrap: denied", 1, "completed")))
        assertNull(toolFailureNotice(tool("proot error: execve failed", 1, "declined")))
        assertNotNull(toolFailureNotice(tool("bwrap: denied", 1)))
        assertNotNull(toolFailureNotice(tool("proot error: execve failed", 1)))
    }
    private fun tool(output: String = "", exit: Int? = null, status: String = "failed") =
        NativeTool("private-id", "commandExecution", "private command", status, output, exit)

    @Test fun ordinaryFailureDoesNotInventASandboxDiagnosis() {
        val value = tool("no matching files", 1)
        assertEquals("command", toolFailureCategory(value))
        assertTrue(toolFailureMessage(value).contains("exit 1"))
        assertFalse(toolFailureMessage(value).contains("sandbox", true))
        assertFalse(toolFailureMessage(value).contains("private command"))
    }
    @Test fun categoriesRequireEvidenceAndMissingOutputStaysUnknown() {
        assertEquals("sandbox", toolFailureCategory(tool("bwrap: Can't read /proc/sys/kernel/overflowuid: Permission denied")))
        assertEquals("runtime", toolFailureCategory(tool("proot error: execve failed")))
        assertEquals("permission", toolFailureCategory(tool("/workspace/file: Permission denied")))
        assertEquals("missingExecutable", toolFailureCategory(tool("bash: widget: command not found", 127)))
        assertEquals("unknown", toolFailureCategory(tool()))
        assertEquals("declined", toolFailureCategory(tool(status = "declined")))
    }
}
