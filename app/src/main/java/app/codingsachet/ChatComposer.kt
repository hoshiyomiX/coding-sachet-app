package app.codingsachet

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import app.codingsachet.core.*

@Composable internal fun AgentModeTabs(mode: String?, enabled: Boolean, onMode: (String) -> Unit) {
    val light = LocalChatColors.current == LightChatColors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((wire, label) in listOf("plan" to "Plan", "default" to "Build")) {
            val selected = (if (mode == "plan") "plan" else "default") == wire
            val color = if (!selected) Muted else LocalAgentAccent.current ?: agentAccent(mode, light)
            Box(Modifier.weight(1f).height(48.dp).border(1.dp, if (selected) color else Border, RoundedCornerShape(12.dp)).semantics { this.selected = selected }
                .clickable(enabled = enabled, role = Role.Tab) { onMode(wire) }, contentAlignment = Alignment.Center) {
                Label(label, color = color, size = 14)
            }
        }
    }
}

@Composable internal fun ChatComposer(engine: Engine, state: AppState, prompt: String, onText: (String) -> Unit,
    send: () -> Unit, budget: ComposerBudget) {
    var menu by remember { mutableStateOf<String?>(null) }
    val session = state.session
    val model = state.nativeModels.find { it.model == session?.selectedModel }
    val promptScroll = rememberScrollState()
    val selectable = !state.busy && !state.metadataLoading && session?.requiresHistoryRecovery != true
    LaunchedEffect(menu) { if (menu == "Model" && !state.busy && !state.metadataLoading && state.runtimeReady) engine.run { discoverNative() } }
    Column(Modifier.widthIn(max = 712.dp).fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        if (prompt.trimStart().startsWith("/")) Label("Slash command belum tersedia. Compact ada di menu percakapan.", color = Muted, size = 11)
        if (prompt.contains("@")) Label("@file belum tersedia; isi file tidak disisipkan otomatis.", color = Muted, size = 11)
        sendUnavailableReason(session, false)?.let { Label(it, color = Muted, size = 11) }
        AgentComposerFrame(session?.mode, Modifier.fillMaxWidth().height(budget.composer.dp)) {
            AgentModeTabs(session?.mode, selectable && model != null && state.nativeModes.containsAll(setOf("plan", "default"))) { mode ->
                engine.run { selectNative(model!!.model, session?.effort, mode) }
            }
            Spacer(Modifier.height(8.dp))
            BasicTextField(prompt, onText, enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().height(budget.input.dp).verticalScroll(promptScroll).padding(horizontal = 6.dp)
                    .semantics { contentDescription = "Pesan" },
                textStyle = TextStyle(color = Ink, fontSize = 16.sp, lineHeight = 24.sp), cursorBrush = SolidColor(Ink),
                decorationBox = { inner -> Box { if (prompt.isEmpty()) Label("Kirim pesan ke Coding Sachet", color = Muted, size = 16); inner() } })
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    QuietControl(model?.label ?: session?.selectedModel ?: state.provider.model.ifBlank { "Pilih model" },
                        selectable, modifier = Modifier.weight(.62f), maxLines = 1) { menu = "Model" }
                    QuietControl(session?.effort ?: "Effort default", selectable && model?.efforts?.isNotEmpty() == true,
                        modifier = Modifier.weight(.38f), maxLines = 1) { menu = "Effort" }
                }
                IconControl(if (state.busy) "stop" else "send", if (state.busy) "Hentikan task" else "Kirim pesan",
                    state.busy || (prompt.isNotBlank() && state.runtimeReady && sendUnavailableReason(session, false) == null && !prompt.trimStart().startsWith("/")), primary = true) {
                    if (state.busy) engine.run { stop() } else send()
                }
            }
        }
    }
    menu?.let { title -> Dialog(onDismissRequest = { menu = null }) {
        Column(Modifier.heightIn(max = 480.dp).background(Elevated, RoundedCornerShape(16.dp)).padding(16.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) { Label(title, Modifier.weight(1f), size = 18); IconControl("close", "Tutup menu") { menu = null } }
            when (title) {
                "Model" -> {
                    if (state.metadataLoading) Label("Memuat model…", color = Muted, size = 13)
                    ErrorNotice(state.error, engine::clearError)
                    state.nativeModels.forEach { candidate -> QuietControl(candidate.label, !state.busy && !state.metadataLoading, selected = candidate.model == model?.model) {
                        engine.run { selectNative(candidate.model, candidate.defaultEffort?.takeIf { it in candidate.efforts }, session?.mode) }; menu = null
                    } }
                    if (!state.busy && !state.metadataLoading && state.nativeModels.isEmpty() && state.error == null) Label("Daftar model kosong.", color = Muted)
                }
                "Effort" -> model?.efforts?.forEach { effort -> QuietControl(effort, selected = effort == session?.effort) {
                    engine.run { selectNative(model.model, effort, session?.mode) }; menu = null
                } }
            }
        }
    } }
}
