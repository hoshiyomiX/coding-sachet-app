package app.codingsachet

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Velocity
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
    val connection = remember(enabled, threshold) {
        object : NestedScrollConnection {
            private var distance = 0f

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!enabled || source != NestedScrollSource.UserInput) return Offset.Zero
                if (consumed.y < 0f || available.y < 0f) distance = 0f
                distance += available.y.coerceAtLeast(0f)
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val reached = distance >= threshold
                distance = 0f
                if (enabled && reached) retry()
                return Velocity.Zero
            }
        }
    }
    if (enabled) nestedScroll(connection).semantics {
        customActions = listOf(CustomAccessibilityAction("Coba lagi pemasangan") { retry(); true })
    } else this
}
