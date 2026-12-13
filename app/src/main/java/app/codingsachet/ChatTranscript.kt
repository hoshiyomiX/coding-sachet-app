package app.codingsachet

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.codingsachet.core.*

@Composable internal fun AssistantResponse(message: Message, activeId: String?, progress: TurnProgress,
    content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showsAssistantProgress(message, activeId, progress)) ThinkingIndicator(progress)
        content()
    }
}

@Composable internal fun PendingResponseStatus(messages: List<Message>, activeId: String?, progress: TurnProgress) {
    if (progress.phase != TurnPhase.Idle && messages.none { showsAssistantProgress(it, activeId, progress) })
        ThinkingIndicator(progress)
}

@Composable internal fun SessionTranscriptStatus(session: ChatSession) {
    if (session.compaction.phase != "idle")
        Label("Compact ${if (session.compaction.automatic) "otomatis" else "native"} · ${session.compaction.phase}",
            Modifier.padding(horizontal = 12.dp), color = Muted, size = 12)
}
