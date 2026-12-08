package app.codingsachet

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.codingsachet.core.*
import java.text.DateFormat
import java.util.Date

@Composable private fun NativeAction(label: String, reason: String?, action: () -> Unit) {
    Column {
        QuietControl(label, reason == null, onClick = action)
        reason?.let { Label(it, color = Muted, size = 11) }
    }
}

@Composable internal fun ChatLifecycleActions(engine: Engine, state: AppState, session: ChatSession,
    rename: () -> Unit, delete: () -> Unit, close: () -> Unit) {
    fun reason(method: String) = nativeActionUnavailableReason(session, method, state.nativeThreadMethods, state.busy)
    QuietControl(if (session.pinned) "Lepas sematan" else "Sematkan", !state.busy) {
        engine.run { pinSession(session.id, !session.pinned); close() }
    }
    NativeAction("Ubah judul…", reason("thread/name/set"), rename)
    NativeAction(if (session.archived) "Pulihkan dari arsip" else "Arsipkan",
        reason(if (session.archived) "thread/unarchive" else "thread/archive")) {
        engine.run { archiveSession(session.id, !session.archived); close() }
    }
    NativeAction("Hapus chat…", if (session.threadId != null) reason("thread/delete")
        else if (state.busy || session.requiresHistoryRecovery) "Selesaikan operasi chat terlebih dahulu" else null, delete)
    QuietControl("Muat kemampuan native", !state.busy && state.runtimeReady) { engine.run { discoverNative() } }
}

@Composable internal fun ChatHistoryBrowser(engine: Engine, state: AppState,
    open: (ChatSession) -> Unit, menu: (ChatSession) -> Unit) {
    var archived by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var term by remember { mutableStateOf("") }
    QuietControl("Cari percakapan", selected = searching) { searching = !searching }
    Row {
        QuietControl("Riwayat", selected = !archived) { archived = false }
        QuietControl("Arsip", selected = archived) { archived = true }
    }
    if (searching) {
        Field("Cari judul native", term, { term = it.take(200) }, enabled = !state.busy)
        Label("Mencari chat yang tersimpan di APK ini melalui Codex.", color = Muted, size = 11)
        if ("thread/list" !in state.nativeThreadMethods) {
            Label("Hubungkan runtime untuk pencarian native.", color = Muted, size = 11)
            QuietControl("Muat kemampuan native", !state.busy && state.runtimeReady && state.session != null) { engine.run { discoverNative() } }
        }
        QuietControl("Cari", !state.busy && term.isNotBlank() && "thread/list" in state.nativeThreadMethods) {
            engine.run { searchThreads(term, archived) }
        }
        if (state.searchArchived == archived && state.searchTerm.isNotBlank()) {
            Label("Hasil untuk “${state.searchTerm}”", color = Muted, size = 12)
            state.searchResults.forEach { HistoryRow(engine, state, it, open, menu) }
            if (state.searchResults.isEmpty()) Label("Tidak ada chat tersimpan yang cocok.", color = Muted, size = 12)
            if (state.searchCursor != null) QuietControl("Muat hasil berikutnya", !state.busy) { engine.run { searchThreads(state.searchTerm, archived, more = true) } }
        }
    } else {
        val history = orderedHistory(state.history, archived)
        if (!archived && history.any { it.pinned }) {
            Label("Disematkan", color = Muted, size = 12)
            history.filter { it.pinned }.forEach { HistoryRow(engine, state, it, open, menu) }
        }
        Label(if (archived) "Arsip" else "Riwayat terbaru", color = Muted, size = 12)
        history.filter { archived || !it.pinned }.forEach { HistoryRow(engine, state, it, open, menu) }
        if (history.isEmpty()) Label(if (archived) "Belum ada arsip." else "Belum ada percakapan.", color = Muted, size = 12)
    }
}

@Composable private fun HistoryRow(engine: Engine, state: AppState, session: ChatSession,
    open: (ChatSession) -> Unit, menu: (ChatSession) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            QuietControl(engine.visibleText(chatTitle(session)), !state.busy, selected = session.id == state.session?.id,
                modifier = Modifier.fillMaxWidth()) { open(session) }
            val time = if (session.lastActivityAt > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(session.lastActivityAt)) else "Belum ada aktivitas"
            Label("${session.project} · $time", Modifier.padding(start = 8.dp), color = Muted, size = 11)
        }
        IconControl("more", "Opsi ${engine.visibleText(chatTitle(session))}", !state.busy) { menu(session) }
    }
}
