package app.codingsachet

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import app.codingsachet.core.*

@Composable internal fun TerminalToolRow(tool: NativeTool, modifier: Modifier = Modifier, onDetails: () -> Unit) {
    Column(modifier.fillMaxWidth().border(1.dp, Border, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val style = TextStyle(color = Ink, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp)
        SelectionContainer {
            BasicText(if (tool.kind == "commandExecution") terminalCommandLine(tool) else tool.title,
                Modifier.horizontalScroll(rememberScrollState()), style = style)
        }
        SelectionContainer {
            BasicText(tool.output.ifEmpty { toolOutputPlaceholder(tool) },
                Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState()), style = style)
        }
        Label(listOfNotNull(tool.status, tool.exitCode?.let { "exit $it" }).joinToString(" · "), color = Muted, size = 12)
        if (tool.outputTruncated) Label("Output terpotong · menampilkan bagian akhir dari ${tool.totalOutputChars} karakter diterima", color = Muted, size = 12)
        QuietControl("Detail aktivitas", onClick = onDetails)
    }
}
