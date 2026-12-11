package app.codingsachet

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.codingsachet.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** One shell-level interaction. Dismissing never answers a native request. */
@Composable internal fun ApprovalOverlay(
    approvals: List<Approval>, input: NativeInput?,
    approve: suspend (Approval, ApprovalAction) -> Unit,
    answer: suspend (NativeInput, Map<String, String>) -> Unit,
    visibleError: (String) -> String = { it },
    stop: suspend () -> Unit = {}
) {
    val approval = approvals.firstOrNull()
    if (approval == null && input == null) return
    var answers by remember(input) { mutableStateOf(emptyMap<String, String>()) }
    key(approval ?: input!!) {
        val scope = rememberCoroutineScope()
        var sending by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        fun submit(block: suspend () -> Unit) {
            if (sending) return
            sending = true; error = null
            scope.launch {
                try { block() }
                catch (cancel: CancellationException) { throw cancel }
                catch (failure: Exception) { error = visibleError(failure.message ?: "Jawaban gagal dikirim") }
                finally { sending = false }
            }
        }
        Dialog(onDismissRequest = {}) {
            Card {
                Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (approval != null) {
                        Label("Persetujuan diperlukan", size = 18)
                        SelectionContainer { Label(approval.details, mono = true, size = 12) }
                        approval.actions.forEach { action ->
                            QuietControl(action.label, !sending, maxLines = Int.MAX_VALUE) { submit { approve(approval, action) } }
                        }
                        if (approval.actions.isEmpty()) {
                            Label("Tidak ada keputusan yang didukung.", color = Muted)
                            QuietControl("Hentikan task", !sending) { submit { stop() } }
                        }
                    } else if (input != null) {
                        Label("Konfirmasi rencana", size = 18)
                        input.questions.forEach { question ->
                            Label(question.header, color = Muted, size = 12); Label(question.question)
                            question.options.forEach { option ->
                                QuietControl(option, !sending, selected = answers[question.id] == option, maxLines = Int.MAX_VALUE) {
                                    answers = answers + (question.id to option)
                                }
                            }
                            Field("Jawaban", answers[question.id].orEmpty(), { answers = answers + (question.id to it) }, secret = question.secret, enabled = !sending, multiline = true)
                        }
                        QuietControl("Kirim jawaban", !sending && input.questions.all { !answers[it.id].isNullOrBlank() }, selected = true) {
                            val snapshot = answers
                            submit { answer(input, snapshot) }
                        }
                    }
                    error?.let { Label(it, color = ErrorInk) }
                }
            }
        }
    }
}
