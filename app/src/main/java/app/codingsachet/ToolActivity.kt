package app.codingsachet

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.codingsachet.core.*

@Composable fun ToolActivity(engine: Engine, state: AppState, thread: String, turn: String) {
    key(state.session?.id, thread, turn) {
        var expanded by remember { mutableStateOf(false) }
        var page by remember { mutableStateOf(ToolPage()) }
        var summary by remember { mutableStateOf(ToolSummary()) }
        var before by remember { mutableStateOf<Int?>(null) }
        var selected by remember { mutableStateOf<NativeTool?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        val live = state.tools.filter { it.threadId == thread && it.turnId == turn }
        LaunchedEffect(expanded, before, state.toolCounts[turn], live) {
            try {
                summary = engine.toolSummary(thread, turn)
                if (expanded) page = engine.toolPage(thread, turn, before)
                error = null
            }
            catch (e: Exception) { error = "Aktivitas tidak dapat dimuat. stage=storage type=${e.javaClass.simpleName}" }
        }
        val count = state.toolCounts[turn] ?: live.size
        Column(Modifier.fillMaxWidth().border(1.dp, Border, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp)) {
            QuietControl("${if (expanded) "▾" else "▸"} Aktivitas · $count item" + if (summary.total > 0) " · ${summary.label}" else "") {
                expanded = !expanded
            }
            if (expanded) {
                ErrorNotice(error)
                if (page.before != null) QuietControl("Aktivitas sebelumnya") { before = page.before }
                if (before != null) QuietControl("Aktivitas terbaru") { before = null }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(page.items, key = { it.id }) { tool ->
                        QuietControl("${tool.title.take(80)} · ${tool.status}", modifier = Modifier.fillMaxWidth()) { selected = tool }
                    }
                }
            }
        }
        selected?.let { tool -> AppDialog("Aktivitas tool", { selected = null }) {
            Label(tool.title)
            Label(listOfNotNull(tool.status, tool.exitCode?.let { "Exit $it" }, tool.durationMs?.let { "$it ms" }).joinToString(" · "), color = Muted, size = 12)
            if (tool.outputTruncated) Label("Output terpotong · menampilkan bagian akhir dari ${tool.totalOutputChars} karakter diterima", color = Muted, size = 12)
            SelectionContainer(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                Label(tool.output.ifEmpty { "Tidak ada output teks native." }, mono = true, size = 12)
            }
            CopyAction(tool.output)
        } }
    }
}
