package app.codingsachet

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable internal fun RuntimeSetupPanel(ui: SetupPresentation, compact: Boolean = false) {
    val body: @Composable ColumnScope.() -> Unit = {
        if (!compact) Label(if (BuildConfig.RUNTIME_DISTRIBUTION == "minimal") "Runtime · Minimal" else "Runtime · Standalone", size = 17)
        Label(ui.title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, size = if (compact) 13 else 16)
        if (ui.active) RuntimeProgressBar(ui.fraction)
        if (!compact) ui.detail?.let { Label(it, color = Muted, size = 13) }
        if (compact && ui.retryable) Label("Lihat Pengaturan → Runtime untuk mencoba lagi.", color = Muted, size = 12)
    }
    if (compact) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp), content = body)
    else Card(content = body)
}

@Composable private fun RuntimeProgressBar(fraction: Float?) {
    val track = Muted.copy(alpha = 0.24f)
    val accent = Accent
    val position = if (fraction == null && appMotionEnabled()) {
        val transition = rememberInfiniteTransition(label = "Runtime progress")
        transition.animateFloat(0f, 0.7f, infiniteRepeatable(tween(850, easing = LinearEasing), RepeatMode.Reverse), label = "Position").value
    } else 0f
    val semantics = if (fraction == null) Modifier.progressSemantics() else Modifier.progressSemantics(fraction)
    Canvas(Modifier.fillMaxWidth().height(6.dp).then(semantics)) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = radius)
        drawRoundRect(accent, topLeft = Offset(size.width * position, 0f),
            size = Size(size.width * (fraction ?: 0.3f), size.height), cornerRadius = radius)
    }
}

internal fun Modifier.runtimeRetryPull(enabled: Boolean, onRetry: () -> Unit): Modifier = composed {
    val retry by rememberUpdatedState(onRetry)
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    val pull = remember(enabled, threshold) { RuntimeRetryPull(threshold) }
    val connection = remember(pull) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) pull.scroll(consumed.y, available.y)
                return Offset.Zero
            }
        }
    }
    if (enabled) nestedScroll(connection).pointerInput(pull) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            pull.start()
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                    if (!change.pressed) {
                        if (change.previousPressed && !change.isConsumed && pull.release()) retry()
                        break
                    }
                }
            } finally { pull.cancel() }
        }
    }.semantics {
        customActions = listOf(CustomAccessibilityAction("Coba lagi pemasangan") { retry(); true })
    } else this
}

internal class RuntimeRetryPull(private val threshold: Float) {
    private var distance: Float? = null

    fun start() { distance = 0f }

    fun scroll(consumed: Float, available: Float) {
        val previous = distance ?: return
        distance = if (consumed < 0f || available < 0f) 0f else previous + available
    }

    fun release(): Boolean = (distance?.let { it >= threshold } == true).also { cancel() }

    fun cancel() { distance = null }
}
