package app.codingsachet

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import app.codingsachet.core.*
import kotlinx.coroutines.launch

@Composable fun Chat(engine: Engine, state: AppState, modifier: Modifier) {
    key(state.session?.id) { ChatSessionView(engine, state, modifier) }
}

@Composable private fun ChatSessionView(engine: Engine, state: AppState, modifier: Modifier) {
    var prompt by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val messages = state.session?.messages.orEmpty()
    val draft = remember { QuestionDraft() }
    val requestId = state.userInput?.id?.toString()
    var answers by remember(requestId) { mutableStateOf(draft.answersFor(requestId)) }
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (moving, forward) ->
            if (moving) follow = !forward
        }
    }
    LaunchedEffect(messages.size, messages.lastOrNull()?.text, state.tools, state.userInput, state.approvals) {
        if (shouldFollowLatest(follow, list.isScrollInProgress) && list.layoutInfo.totalItemsCount > 0)
            list.scrollToItem(list.layoutInfo.totalItemsCount - 1)
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
    val budget = composerBudget(maxHeight.value)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).widthIn(max = 712.dp).fillMaxWidth()) {
            if (messages.isEmpty()) Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Label("Apa yang ingin kamu buat?", size = 28)
                Spacer(Modifier.height(12.dp))
                Label("Mulai dari ide, telusuri kode, atau susun rencana.", color = Muted)
            }
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                if (state.session?.interrupted == true && !state.busy) item { Label("Task terputus. Periksa Changes sebelum melanjutkan.", color = Muted, size = 12) }
                itemsIndexed(messages) { index, message ->
                    if (index == toolInsertionIndex(messages.map { it.role }) && state.tools.isNotEmpty()) ToolGroup(state.tools)
                    if (message.role == "user") Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SelectionContainer(Modifier.fillMaxWidth(.88f).background(Elevated, RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) { Label(message.text, size = 15) }
                    } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        MarkdownMessage(message.text)
                        if (message.partial && message.text.isEmpty()) Label("Sedang bekerja…", color = Muted, size = 13)
                    }
                }
                if (toolInsertionIndex(messages.map { it.role }) == messages.size && state.tools.isNotEmpty()) item { ToolGroup(state.tools) }
                state.userInput?.let { input -> item(key = "question-${input.id}") { NativeQuestions(engine, input, answers) { question, value ->
                    draft.answer(input.id.toString(), question, value); answers = draft.answersFor(input.id.toString())
                } } }
                items(state.approvals) { approval -> Card {
                    Label("Persetujuan diperlukan", size = 15)
                    
                    SelectionContainer { Label(approval.details, mono = true, size = 12) }
                    Row {
                        QuietControl("Tolak") { engine.run { approve(approval, false) } }
                        QuietControl("Izinkan", selected = true) { engine.run { approve(approval, true) } }
                    }
                } }
                item(key = "end") { Spacer(Modifier.height(1.dp)) }
            }
            if (!follow && list.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).background(Elevated, RoundedCornerShape(24.dp))) {
                IconControl("down", "Ke pesan terbaru") { scope.launch { follow = true; list.animateScrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) } }
            }
        }
        Composer(engine, state, prompt, { prompt = it }, { val text = prompt; engine.run { send(text) }; prompt = "" }, budget)
    }
    }
}

@Composable private fun MarkdownMessage(text: String) {
    val clipboard = LocalClipboardManager.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        markdownBlocks(text).forEach { block ->
            if (block.kind == "code") Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).border(1.dp, Border, RoundedCornerShape(12.dp))) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label(block.language.ifBlank { "code" }, Modifier.weight(1f), color = Muted, size = 12)
                    QuietControl("Salin") { clipboard.setText(AnnotatedString(block.text)) }
                }
                SelectionContainer(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)) { Label(block.text, mono = true, size = 13) }
            } else SelectionContainer {
                BasicText(inlineText(block.text), style = TextStyle(color = Ink, fontFamily = FontFamily.SansSerif, fontSize = if (block.kind == "heading") 20.sp else 15.sp,
                    lineHeight = 25.sp, fontWeight = if (block.kind == "heading") FontWeight.SemiBold else FontWeight.Normal))
            }
        }
    }
}

private fun inlineText(text: String): AnnotatedString = buildAnnotatedString {
    var start = 0
    Regex("`([^`]+)`").findAll(text).forEach { match ->
        append(text.substring(start, match.range.first))
        withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(match.groupValues[1]) }
        start = match.range.last + 1
    }
    append(text.substring(start))
}

@Composable private fun ToolGroup(tools: List<NativeTool>) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().border(1.dp, Border, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp)) {
        QuietControl("${if (expanded) "▾" else "▸"} Aktivitas · ${tools.size} item · ${tools.last().status}") { expanded = !expanded }
        if (expanded) tools.forEach { tool -> key(tool.id) {
            var open by remember { mutableStateOf(false) }
            QuietControl("${tool.title.take(80)} · ${tool.status}") { open = !open }
            if (open) {
                Label(listOfNotNull(tool.exitCode?.let { "Exit $it" }, tool.durationMs?.let { "$it ms" }).joinToString(" · "), color = Muted, size = 11)
                SelectionContainer(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(bottom = 12.dp)) { Label(tool.output.ifBlank { "Tidak ada output native." }, mono = true, size = 12) }
            }
        } }
    }
}

@Composable private fun NativeQuestions(engine: Engine, input: NativeInput, answers: Map<String, String>, onAnswer: (String, String) -> Unit) {
    key(input.id.toString()) {
        Card {
            Label("Konfirmasi rencana", size = 16)
            input.questions.forEach { question ->
                Label(question.header, color = Muted, size = 12); Label(question.question)
                question.options.forEach { option -> QuietControl(option, selected = answers[question.id] == option, maxLines = Int.MAX_VALUE) { onAnswer(question.id, option) } }
                Field("Jawaban", answers[question.id].orEmpty(), { onAnswer(question.id, it) }, secret = question.secret, multiline = true)
            }
            QuietControl("Kirim jawaban", input.questions.all { !answers[it.id].isNullOrBlank() }, selected = true) { engine.run { answerNative(answers) } }
        }
    }
}

@Composable private fun Composer(engine: Engine, state: AppState, prompt: String, onText: (String) -> Unit, send: () -> Unit, budget: ComposerBudget) {
    var menu by remember { mutableStateOf<String?>(null) }
    val session = state.session
    val model = state.nativeModels.find { it.model == session?.selectedModel }
    Column(Modifier.widthIn(max = 712.dp).fillMaxWidth().heightIn(max = budget.composer.dp).padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        if (prompt.startsWith("/")) QuietControl("Compact thread · aksi native", !state.busy && session?.threadId != null) { engine.run { compactNative() }; onText("") }
        if (prompt.contains("@")) Label("@file belum tersedia; isi file tidak disisipkan otomatis.", color = Muted, size = 11)
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().background(Elevated, RoundedCornerShape(24.dp)).border(1.dp, Border, RoundedCornerShape(24.dp)).padding(start = 14.dp, end = 8.dp, top = 14.dp, bottom = 4.dp)) {
            BasicTextField(prompt, onText, modifier = Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = budget.input.dp).padding(end = 6.dp),
                textStyle = TextStyle(color = Ink, fontSize = 16.sp, lineHeight = 24.sp), cursorBrush = SolidColor(Ink),
                decorationBox = { inner -> Box { if (prompt.isEmpty()) Label("Kirim pesan ke Coding Sachet", color = Muted, size = 16); inner() } })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                QuietControl(model?.label ?: session?.selectedModel ?: state.provider.model, !state.busy, modifier = Modifier.weight(1f)) { menu = "Model" }
                QuietControl(session?.effort ?: "Effort", !state.busy && model != null) { menu = "Effort" }
                QuietControl(if (session?.mode == "plan") "Plan" else "Build", !state.busy && model != null && state.nativeModes.containsAll(setOf("plan", "default"))) { menu = "Mode" }
                IconControl(if (state.busy) "stop" else "send", if (state.busy) "Hentikan task" else "Kirim pesan", state.busy || (prompt.isNotBlank() && state.runtimeReady && session != null && !prompt.trimStart().startsWith("/")), primary = true) {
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
                    QuietControl("Muat kemampuan native", !state.busy) { engine.run { discoverNative() } }
                    Label(state.nativeInfo, color = Muted, size = 12)
                    state.nativeModels.forEach { candidate -> QuietControl(candidate.label, !state.busy, selected = candidate.model == model?.model) {
                        engine.run { selectNative(candidate.model, candidate.defaultEffort?.takeIf { it in candidate.efforts }, session?.mode) }; menu = null
                    } }
                    QuietControl("Chat baru · konfigurasi provider", !state.busy) { engine.run { selectNative(null, null, null) }; menu = null }
                }
                "Effort" -> model?.efforts?.forEach { effort -> QuietControl(effort, selected = effort == session?.effort) { engine.run { selectNative(model.model, effort, session?.mode) }; menu = null } }
                "Mode" -> listOf("plan" to "Plan", "default" to "Build").forEach { (mode, name) -> QuietControl(name, selected = session?.mode == mode) { engine.run { selectNative(model!!.model, session?.effort, mode) }; menu = null } }
            }
        }
    } }
}
