package app.codingsachet

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.codingsachet.core.ConnectionIndicatorState

@Composable internal fun ConnectionIndicator(status: ConnectionIndicatorState, onClick: () -> Unit) {
    val pulse = status == ConnectionIndicatorState.Streaming && appMotionEnabled()
    val alpha = if (pulse) {
        val transition = rememberInfiniteTransition(label = "Koneksi streaming")
        val value by transition.animateFloat(1f, .35f,
            infiniteRepeatable(tween(700, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Denyut")
        value
    } else 1f
    val color = when (status) {
        ConnectionIndicatorState.Failed -> ErrorInk
        ConnectionIndicatorState.Connected, ConnectionIndicatorState.Streaming -> Color(0xFF26995C)
        else -> Muted
    }
    val description = when (status) {
        ConnectionIndicatorState.Failed -> "Koneksi server gagal"
        ConnectionIndicatorState.Connected -> "Koneksi server terhubung"
        ConnectionIndicatorState.Streaming -> "Koneksi server streaming"
        ConnectionIndicatorState.Connecting -> "Menghubungkan ke server"
        ConnectionIndicatorState.Unknown -> "Koneksi server belum terverifikasi"
    }
    Box(Modifier.size(48.dp).semantics { contentDescription = description }
        .clickable(role = Role.Button, onClickLabel = "Buka diagnostics", onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.size(8.dp).alpha(alpha).background(color, CircleShape))
    }
}
