package app.codingsachet

import android.provider.Settings
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

/** System animation scale remains owned by Compose; gate continuous work while paused. */
@Composable internal fun appMotionEnabled(): Boolean {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val scale = if (lifecycle == Lifecycle.State.RESUMED)
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) else 0f
    return scale > 0f
}

@Composable internal fun SinglePageFade(page: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val enabled = appMotionEnabled()
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(page, enabled) {
        if (enabled) { alpha.snapTo(0f); alpha.animateTo(1f, tween(150)) } else alpha.snapTo(1f)
    }
    Box(modifier.alpha(alpha.value)) { content() }
}

@Composable internal fun MotionDrawer(open: Boolean, dismiss: () -> Unit, content: @Composable () -> Unit) {
    val enabled = appMotionEnabled()
    val focus = LocalFocusManager.current
    LaunchedEffect(open) { if (!open) focus.clearFocus(force = true) }
    AnimatedVisibility(open, enter = if (enabled) fadeIn(tween(150)) else EnterTransition.None,
        exit = if (enabled) fadeOut(tween(150)) else ExitTransition.None) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f))
            .then(if (open) Modifier.semantics { contentDescription = "Tutup navigasi" }.clickable(onClick = dismiss)
                else Modifier.clearAndSetSemantics { }))
    }
    AnimatedVisibility(open,
        enter = if (enabled) slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it } else EnterTransition.None,
        exit = if (enabled) slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it } else ExitTransition.None) {
        // Keep the outgoing pane drawn while removing its interaction targets.
        Box(if (open) Modifier else Modifier.clearAndSetSemantics { }
            .focusProperties { canFocus = false }
            .onPreviewKeyEvent { true }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }) { content() }
    }
}
