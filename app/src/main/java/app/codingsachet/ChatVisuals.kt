package app.codingsachet

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

data class ChatColors(val page: Color, val surface: Color, val raised: Color, val ink: Color, val muted: Color, val border: Color, val link: Color)
val DarkChatColors = ChatColors(Color(0xFF161616), Color(0xFF202020), Color(0xFF2B2B2B), Color(0xFFF8F8F8), Color(0xFFADADAD), Color.White.copy(alpha = .10f), Color(0xFF60A5FA))
val LightChatColors = ChatColors(Color(0xFFF8F8F8), Color(0xFFF0F0F0), Color.White, Color(0xFF0D0D0D), Color(0xFF626262), Color.Black.copy(alpha = .14f), Color(0xFF1762C4))
val LocalChatColors = staticCompositionLocalOf { DarkChatColors }
val Page: Color @Composable get() = LocalChatColors.current.page
val Panel: Color @Composable get() = LocalChatColors.current.surface
val Elevated: Color @Composable get() = LocalChatColors.current.raised
val Ink: Color @Composable get() = LocalChatColors.current.ink
val Muted: Color @Composable get() = LocalChatColors.current.muted
val Border: Color @Composable get() = LocalChatColors.current.border
val Accent = Color(0xFF1762C4)
val ErrorInk: Color @Composable get() = if (LocalChatColors.current == LightChatColors) Color(0xFFB3261E) else Color(0xFFFFB4AB)

/** Vector strokes, independent of system emoji fonts. Visuals fit a 48 dp touch target. */
@Composable fun IconControl(icon: String, label: String, enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit) {
    val color = if (primary) Page else Ink
    Box(Modifier.size(48.dp).alpha(if (enabled) 1f else .35f).semantics { contentDescription = label }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(34.dp).then(if (primary) Modifier.background(Ink, CircleShape) else Modifier), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(20.dp)) {
                fun line(x: Float, y: Float, a: Float, b: Float) = drawLine(color, Offset(size.width*x, size.height*y), Offset(size.width*a, size.height*b), strokeWidth = 1.7.dp.toPx())
                when (icon) {
                    "menu" -> { line(.15f,.30f,.85f,.30f); line(.15f,.70f,.70f,.70f) }
                    "send" -> { line(.5f,.85f,.5f,.15f); line(.2f,.45f,.5f,.15f); line(.5f,.15f,.8f,.45f) }
                    "stop" -> drawRect(color, Offset(size.width*.27f,size.height*.27f), androidx.compose.ui.geometry.Size(size.width*.46f,size.height*.46f))
                    "down" -> { line(.2f,.35f,.5f,.65f); line(.5f,.65f,.8f,.35f) }
                    "close" -> { line(.25f,.25f,.75f,.75f); line(.25f,.75f,.75f,.25f) }
                    "more" -> listOf(.2f,.5f,.8f).forEach { drawCircle(color, 1.6.dp.toPx(), Offset(size.width*it,size.height*.5f)) }
                    else -> { line(.5f,.18f,.5f,.82f); line(.18f,.5f,.82f,.5f) }
                }
            }
        }
    }
}

@Composable fun QuietControl(text: String, enabled: Boolean = true, selected: Boolean = false, modifier: Modifier = Modifier, maxLines: Int = 2, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).alpha(if (enabled) 1f else .4f)
        .semantics { this.selected = selected }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
        BasicText(text, maxLines = maxLines, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (selected) Ink else Muted, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal))
    }
}
