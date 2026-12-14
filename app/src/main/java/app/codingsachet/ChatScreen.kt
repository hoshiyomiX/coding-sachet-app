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
import androidx.compose.ui.semantics.*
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
    var prompt by remember { mutableStateOf(state.session?.draft.orEmpty()) }
    var editing by remember { mutableStateOf<String?>(null) }
    var previousDraft by remember { mutableStateOf("") }
    var confirmEdit by remember { mutableStateOf(false) }
    LaunchedEffect(state.session?.draft, editing) {
        if (editing == null) prompt = state.session?.draft.orEmpty()
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val messages = state.session?.messages.orEmpty()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (moving, forward) ->
            if (moving) follow = !forward
        }
    }
    LaunchedEffect(messages.size, messages.lastOrNull()?.text, state.tools, state.userInput, state.approvals, state.turnProgress, state.activeAssistantMessageId) {
        if (shouldFollowLatest(follow, list.isScrollInProgress) && list.layoutInfo.totalItemsCount > 0)
            list.scrollToItem(list.layoutInfo.totalItemsCount - 1)
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
    val viewportHeight = maxHeight
    val budget = composerBudget(viewportHeight.value)
    val shortViewport = viewportHeight < 144.dp
    val recoverHistory: () -> Unit = {
        engine.run {
            if (this.state.value.session?.pendingCompaction != null) recoverCompaction() else recoverRevert()
        }
        editing = null
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        val transcriptSize = if (shortViewport) Modifier.height(viewportHeight / 4) else Modifier.weight(1f)
        Box(transcriptSize.widthIn(max = 712.dp).fillMaxWidth()) {
                if (messages.isEmpty() && !state.busy && viewportHeight >= 272.dp) Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Label("Apa yang ingin kamu buat?", size = 28)
                Spacer(Modifier.height(12.dp))
                Label("Mulai dari ide, telusuri kode, atau susun rencana.", color = Muted)
            }
             LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                if ((state.session?.messageOffset ?: 0) > 0) item(key = "older") {
                    QuietControl("Pesan sebelumnya", !state.busy && editing == null && state.session?.requiresHistoryRecovery != true) {
                        follow = false; engine.run { loadEarlierMessages() }
                    }
                }
                if (state.session?.interrupted == true && !state.busy) item { Label("Task terputus. Periksa Changes sebelum melanjutkan.", color = Muted, size = 12) }
                itemsIndexed(messages, key = { index, message -> message.localId.ifEmpty { "message-${state.session?.messageOffset ?: 0}-$index" } }) { index, message ->
                    val turn = message.nativeTurnId
                    val thread = message.nativeThreadId
                    if (message.role == "assistant" && turn != null && thread != null &&
                        ((state.toolCounts[turn] ?: 0) > 0 || state.tools.any { it.turnId == turn && it.threadId == thread }) &&
                        messages.take(index).none { it.role == "assistant" && it.nativeTurnId == turn && it.nativeThreadId == thread }) {
                        Column { ToolActivity(engine, state, thread, turn); Spacer(Modifier.height(24.dp)) }
                    }
                    val shown = engine.visibleText(message.text)
                    if (message.role == "user") Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                            SelectionContainer(Modifier.widthIn(max = maxWidth * .88f).background(Elevated, RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Label(shown, size = 15)
                            }
                        }
                        val reason = if (state.busy) "Tunggu task selesai" else editUnavailableReason(state.session!!, index)
                        Row {
                            CopyAction(shown)
                            QuietControl("Edit", reason == null, modifier = Modifier.semantics { contentDescription = reason ?: "Edit prompt dan kirim ulang" }) {
                                if (editing == null) previousDraft = prompt
                                editing = message.localId; prompt = shown
                            }
                        }
                    } else AssistantResponse(message, state.activeAssistantMessageId, state.turnProgress) {
                         RichMarkdownMessage(shown, message.partial, follow, showMessageCopy = false) { follow = it }
                         if (canCopyAssistantReply(message, state.activeAssistantMessageId, state.busy)) CopyAction(shown, label = "Salin jawaban")
                    }
                }
                if ((state.session?.messageOffset ?: 0) + messages.size < (state.session?.totalMessages ?: 0)) item(key = "latest") {
                    QuietControl("Buka pesan terbaru", !state.busy && editing == null && state.session?.requiresHistoryRecovery != true) {
                        follow = true; engine.run { loadLatestMessages() }
                    }
                }
                state.error?.let { error -> item(key = "error") {
                    Box(Modifier.widthIn(max = 712.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        ErrorNotice(error, engine::clearError)
                    }
                } }
                state.session?.let { session ->
                    if (session.compaction.phase != "idle") item(key = "session-status") {
                        SessionTranscriptStatus(session)
                    }
                }
                if (state.session?.requiresHistoryRecovery == true) item(key = "recovery") { Card {
                    Label("Riwayat native perlu diselaraskan", size = 15)
                    Label(if (state.session?.pendingResend != null) "Resend mungkin sudah diterima. Periksa riwayat sebelum mengirim lagi; draft edit tetap tersimpan."
                        else if (state.session?.pendingCompaction != null) "Compact mungkin masih aktif atau sudah selesai. Periksa status native sebelum melanjutkan."
                        else "Revert mungkin sudah selesai. Pulihkan riwayat sebelum mengirim; draft edit tetap tersimpan.", color = Muted, size = 12)
                    if (!shortViewport) QuietControl("Pulihkan status native", !state.busy && state.runtimeReady,
                        onClick = recoverHistory)
                } }
                val hint = when {
                    prompt.trimStart().startsWith("/") -> "Perintah slash tidak tersedia di composer ini."
                    prompt.contains("@") -> "Gunakan jalur berkas di dalam proyek."
                    else -> sendUnavailableReason(state.session, false)
                }
                hint?.let { item(key = "composer-hint") { Label(it, color = Muted, size = 12) } }
                if (state.turnProgress.phase != TurnPhase.Idle && messages.none { showsAssistantProgress(it, state.activeAssistantMessageId, state.turnProgress) }) item(key = "pending-response") {
                    PendingResponseStatus(messages, state.activeAssistantMessageId, state.turnProgress)
                }
                item(key = "end") { Spacer(Modifier.height(1.dp)) }
            }
            if (!follow && list.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).background(Elevated, RoundedCornerShape(24.dp))) {
                IconControl("down", "Ke pesan terbaru") { scope.launch { follow = true; list.animateScrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) } }
            }
        }
        if (viewportHeight > 0.dp) Column(if (shortViewport) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier) {
        if (shortViewport && state.session?.requiresHistoryRecovery == true) {
            QuietControl("Pulihkan status native", !state.busy && state.runtimeReady, onClick = recoverHistory)
        }
        ChatComposer(engine, state, prompt, {
            prompt = it.take(32_000)
            if (editing == null) state.session?.let { session -> engine.updateDraft(session.id, prompt) }
        }, {
            if (editing != null) confirmEdit = true else {
                val text = prompt
                engine.run { flushDraft(); send(text) }
            }
        }, budget, onCancelEdit = if (editing == null) null else {
            {
                val draft = previousDraft
                editing = null
                prompt = draft
                state.session?.let { engine.updateDraft(it.id, draft) }
                engine.run { flushDraft() }
            }
        })
        }
    }
    }
    if (confirmEdit) Dialog(onDismissRequest = { confirmEdit = false }) { Card {
        Label("Revert dan kirim ulang?", size = 18)
        Label(engine.visibleText(messages.find { it.localId == editing }?.text.orEmpty()).take(120), color = Muted, size = 12)
        Label("Prompt ini dan seluruh turn setelahnya akan dihapus dari percakapan yang sama. File workspace tidak akan dikembalikan.")
        QuietControl("Revert & kirim ulang", !state.busy && editing != null && prompt.isNotBlank(), selected = true) {
            val id = editing!!; val text = prompt; val originalTurn = messages.find { it.localId == id }?.nativeTurnId
            confirmEdit = false
            engine.run {
                try { editAndResend(id, text, confirmed = true) }
                finally { if (this.state.value.session?.messages?.find { it.localId == id }?.nativeTurnId != originalTurn) editing = null }
            }
        }
        QuietControl("Batal") { confirmEdit = false }
    } }
}
