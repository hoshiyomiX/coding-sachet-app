package app.codingsachet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable internal fun ChatDestinations(selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).selectableGroup()) {
        listOf("chat" to "Chat", "files" to "Berkas", "changes" to "Perubahan").forEach { (key, label) ->
            val active = key == selected
            Box(Modifier.weight(1f).heightIn(min = 48.dp)
                .selectable(active, role = Role.Tab, onClick = { onSelect(key) })) {
                Label(label, Modifier.align(Alignment.Center).padding(4.dp), color = if (active) Ink else Muted, maxLines = 1)
                if (active) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp).background(Ink))
            }
        }
    }
}
