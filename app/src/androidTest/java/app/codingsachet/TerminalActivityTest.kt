package app.codingsachet

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.codingsachet.core.*
import org.junit.Rule
import org.junit.Test
import kotlinx.serialization.json.*

class TerminalActivityTest {
    @Test fun structuredResultsAndDistinctPlaceholdersAreVisible() {
        var tool by mutableStateOf(NativeChat.item(emptyList(), Json.parseToJsonElement("""{"id":"web","type":"webSearch","status":"completed","results":[{"title":"visible-result"}]}""").jsonObject).single())
        compose.setContent { TerminalToolRow(tool) {} }
        compose.onNodeWithText("visible-result", substring = true).assertExists()
        compose.onNodeWithText("Detail aktivitas").assertExists()
        compose.runOnIdle { tool = tool.copy(output = "", outputKind = ToolOutputKind.Empty) }
        compose.onNodeWithText("Tool mengembalikan hasil kosong.").assertExists()
        compose.runOnIdle { tool = tool.copy(outputKind = ToolOutputKind.NonText) }
        compose.onNodeWithText("Hasil nonteks tersedia; pratinjau belum didukung.").assertExists()
        compose.runOnIdle { tool = tool.copy(outputKind = ToolOutputKind.NotExposed, status = "failed") }
        compose.onNodeWithText("Hasil tidak disertakan dalam event native.").assertExists()
        compose.onNodeWithText("failed").assertExists()
    }
    @get:Rule val compose = createComposeRule()
    @Test fun commandAndStreamingOutputAreVisibleWithoutExpansion() {
        var tool by mutableStateOf(NativeTool("one", "commandExecution", "id", "inProgress", "first", executionPrivilege = RuntimePrivilege.APP_UID))
        compose.setContent { TerminalToolRow(tool) {} }
        compose.onNodeWithText("$ id").assertIsDisplayed()
        compose.onNodeWithText("first").assertIsDisplayed()
        compose.runOnIdle { tool = tool.copy(output = "first\nsecond", status = "completed", exitCode = 0) }
        compose.onNodeWithText("first\nsecond").assertIsDisplayed()
        compose.onNodeWithText("completed · exit 0").assertExists()
    }
    @Test fun rootUnknownAndNonCommandUseTheirOwnLabels() {
        var tool by mutableStateOf(NativeTool("one", "commandExecution", "id", "failed", executionPrivilege = RuntimePrivilege.ROOT))
        compose.setContent { TerminalToolRow(tool) {} }
        compose.onNodeWithText("# id").assertExists()
        compose.runOnIdle { tool = tool.copy(executionPrivilege = null) }
        compose.onNodeWithText("[UID tidak diketahui] id").assertExists()
        compose.runOnIdle { tool = tool.copy(kind = "fileChange", title = "fileChange") }
        compose.onNodeWithText("fileChange").assertExists()
        compose.onNodeWithText("$ fileChange").assertDoesNotExist()
        compose.onNodeWithText("Tidak ada output teks native.").assertExists()
    }
}
