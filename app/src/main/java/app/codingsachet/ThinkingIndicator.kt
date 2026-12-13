package app.codingsachet

import androidx.compose.foundation.layout.*
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.codingsachet.core.*

@Composable internal fun ThinkingIndicator(progress: TurnProgress) {
    if (progress.phase == TurnPhase.Idle) return
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.widthIn(max = 712.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Row {
            Label(when (progress.phase) {
                TurnPhase.Thinking -> "Berpikir…"
                TurnPhase.Working -> "Sedang bekerja…"
                TurnPhase.Answering -> "Menjawab…"
                else -> "Menunggu respons…"
            }, Modifier.weight(1f), color = Muted, size = 12)
            if (progress.reasoningSummary.isNotEmpty()) QuietControl("Ringkasan") { expanded = !expanded }
        }
        val motion = appMotionEnabled()
        AnimatedVisibility(expanded && progress.reasoningSummary.isNotEmpty(),
            enter = if (motion) fadeIn(tween(150)) + expandVertically(tween(180)) else EnterTransition.None,
            exit = if (motion) fadeOut(tween(150)) + shrinkVertically(tween(180)) else ExitTransition.None) {
            Label(progress.reasoningSummary, Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()), color = Muted, size = 12)
        }
    }
}
