package app.codingsachet

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

@Composable internal fun Label(text: String, modifier: Modifier = Modifier, color: Color = Ink, mono: Boolean = false, size: Int = 14, maxLines: Int = Int.MAX_VALUE) {
    BasicText(text, modifier, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = color, fontSize = size.sp, lineHeight = (size * 1.5).sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.SansSerif))
}
@Composable internal fun Action(text: String, enabled: Boolean = true, accent: Boolean = false, destructive: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.defaultMinSize(minHeight = 48.dp).alpha(if (enabled) 1f else .4f)
        .background(if (accent) Accent else Elevated, RoundedCornerShape(12.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
        Label(text, color = if (accent) Color.White else if (destructive) ErrorInk else Ink)
    }
}
@Composable internal fun Field(label: String, value: String, onValueChange: (String) -> Unit, secret: Boolean = false, enabled: Boolean = true, multiline: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(label, color = Muted, size = 12)
        BasicTextField(value, onValueChange, enabled = enabled, singleLine = !multiline,
            textStyle = TextStyle(color = Ink, fontSize = 15.sp), cursorBrush = SolidColor(Accent),
            keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = !secret),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }
                .background(Panel, RoundedCornerShape(12.dp)).border(1.dp, Border, RoundedCornerShape(12.dp)).padding(14.dp)
                .heightIn(min = 24.dp, max = if (multiline) 180.dp else 100.dp))
    }
}
@Composable internal fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).border(1.dp, Border, RoundedCornerShape(14.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}
@Composable internal fun SectionTitle(text: String) { Label(text, Modifier.semantics { heading() }.padding(top = 8.dp), size = 18) }
@Composable internal fun Divider() { Box(Modifier.fillMaxWidth().height(1.dp).background(Border)) }
@Composable internal fun ErrorNotice(error: String?, onDismiss: (() -> Unit)? = null) {
    if (error == null) return
    var expanded by remember(error) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().border(1.dp, ErrorInk.copy(alpha = .45f), RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Label(error.lineSequence().first(), color = ErrorInk)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietControl(if (expanded) "Sembunyikan debug" else "Detail debug") { expanded = !expanded }
            onDismiss?.let { QuietControl("Tutup", onClick = it) }
        }
        if (expanded) SelectionContainer(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
            Label(error, color = ErrorInk, mono = true, size = 12)
        }
    }
}
