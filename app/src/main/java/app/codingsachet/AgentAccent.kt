package app.codingsachet

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal fun agentAccent(mode: String?, light: Boolean): Color = if (mode == "plan") {
    if (light) Color(0xFFC2410C) else Color(0xFFFB923C)
} else if (light) Color(0xFF1762C4) else Color(0xFF60A5FA)

internal val LocalAgentAccent = compositionLocalOf<Color?> { null }

@Composable internal fun AgentComposerFrame(mode: String?, modifier: Modifier = Modifier,
    verticalPadding: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit) {
    val target = agentAccent(mode, LocalChatColors.current == LightChatColors)
    val accent by animateColorAsState(target, tween(if (appMotionEnabled()) 180 else 0, easing = FastOutSlowInEasing), label = "Mode agent")
    CompositionLocalProvider(LocalAgentAccent provides accent) {
        Column(modifier.background(Elevated, RoundedCornerShape(24.dp))
            .border(1.dp, accent, RoundedCornerShape(24.dp)).padding(horizontal = 8.dp, vertical = verticalPadding), content = content)
    }
}
