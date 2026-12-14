package app.codingsachet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.codingsachet.core.AppState
import app.codingsachet.core.IntegrationConfig
import app.codingsachet.core.McpEndpoint
import app.codingsachet.core.RuntimePrivilege

private val catalogLabels = mapOf(
    "config/read" to "Konfigurasi efektif",
    "plugin/list" to "Marketplace",
    "plugin/installed" to "Plugin terpasang",
    "app/list" to "Aplikasi",
    "mcpServerStatus/list" to "Server MCP"
)

internal data class IntegrationEdits(val changed: Boolean, val pendingEndpoint: Boolean) {
    val canUseSavedConnection get() = !changed && !pendingEndpoint
}

internal fun integrationEdits(
    saved: IntegrationConfig,
    draft: IntegrationConfig,
    hasKeyInput: Boolean,
    removeKey: Boolean,
    endpointName: String,
    endpointUrl: String
): IntegrationEdits = IntegrationEdits(
    changed = draft != saved || hasKeyInput || removeKey,
    pendingEndpoint = endpointName.isNotBlank() || endpointUrl.isNotBlank()
)

@Composable internal fun IntegrationSwitch(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Label(label, Modifier.weight(1f))
        Label(if (checked) "Aktif" else "Nonaktif", color = Muted)
    }
}

@Composable internal fun IntegrationScreen(engine: Engine, state: AppState) {
    val saved = state.integrations
    var draft by remember(saved) { mutableStateOf(saved) }
    var endpointName by remember { mutableStateOf("") }
    var endpointUrl by remember { mutableStateOf("") }
    var marketplaceSource by remember { mutableStateOf("") }
    var marketplaceRef by remember { mutableStateOf("") }
    var searchKey by remember { mutableStateOf("") }
    var removeKey by remember { mutableStateOf(false) }
    val ready = !state.busy && !state.metadataLoading && !state.runtimeSetupActive
    val canDiscover = ready && state.runtimeReady && state.session != null
    val edits = integrationEdits(saved, draft, searchKey.isNotBlank(), removeKey, endpointName, endpointUrl)
    val canUseSavedConnection = canDiscover && edits.canUseSavedConnection
    val valid = remember(draft) { runCatching { draft.validate() }.isSuccess }

    SectionTitle("Riset web")
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("Native", "MCP", "Otomatis").forEach { mode ->
            val selected = draft.research == mode
            androidx.compose.foundation.layout.Box(
                Modifier.weight(1f).heightIn(min = 48.dp).selectable(selected, ready, Role.RadioButton) { draft = draft.copy(research = mode) },
                contentAlignment = Alignment.Center
            ) {
                Label(if (selected) "✓ $mode" else mode, color = if (selected) Ink else Muted)
            }
        }
    }
    listOf("" to "Bawaan", "disabled" to "Nonaktif", "cached" to "Cache", "indexed" to "Indeks", "live" to "Langsung").forEach { (mode, label) ->
        QuietControl(label, ready, selected = draft.webMode == mode) { draft = draft.copy(webMode = mode) }
    }
    Field("Kunci Brave Search", searchKey, { searchKey = it.take(4096); removeKey = false }, secret = true, enabled = ready)
    if (saved.hasSearchKey) QuietControl("Hapus kunci", ready, selected = removeKey) {
        searchKey = ""
        removeKey = !removeKey
    }
    if (draft.research == "Native") {
        Label("Hasil pencarian native belum terverifikasi; hasilnya belum tersedia untuk diperiksa.", color = Muted)
    } else if (!saved.hasSearchKey) {
        Label("Adapter riset Brave belum dikonfigurasi. MCP eksternal yang terdeteksi di bawah tetap dapat digunakan.", color = Muted)
    }

    SectionTitle("Server MCP HTTPS")
    draft.servers.forEach { server ->
        Column(Modifier.fillMaxWidth()) {
            Label(server.id)
            Label(server.url, color = Muted, size = 13)
            IntegrationSwitch("Aktifkan ${server.id}", server.enabled, ready) { enabled ->
                draft = draft.copy(servers = draft.servers.map { if (it.id == server.id) it.copy(enabled = enabled) else it })
            }
            QuietControl("Hapus", ready) { draft = draft.copy(servers = draft.servers.filterNot { it.id == server.id }) }
        }
    }
    Field("Nama server", endpointName, { endpointName = it.take(40) }, enabled = ready)
    Field("URL HTTPS", endpointUrl, { endpointUrl = it.take(2048) }, enabled = ready)
    val withEndpoint = draft.copy(servers = draft.servers + McpEndpoint(endpointName.trim(), endpointUrl.trim()))
    Action("Tambah server", ready && runCatching { withEndpoint.validate() }.isSuccess) {
        draft = withEndpoint
        endpointName = ""
        endpointUrl = ""
    }
    SectionTitle("Preview browser")
    IntegrationSwitch("Preview browser", draft.browser, ready) { draft = draft.copy(browser = it) }
    if (draft.browser && state.runtimeAccess.privilege == RuntimePrivilege.ROOT) {
        Label("Preview browser tidak tersedia pada sesi root.", color = Muted)
    }
    if (edits.pendingEndpoint) Label("Tambahkan server atau kosongkan kolom", color = Muted)
    Label(if (edits.canUseSavedConnection) "Tersimpan" else "Belum disimpan", color = Muted)
    Action("Simpan", ready && valid && edits.changed && !edits.pendingEndpoint, accent = true) {
        engine.run {
            saveIntegrations(draft, if (removeKey) "" else searchKey.takeIf { it.isNotBlank() })
            searchKey = ""
            removeKey = false
        }
    }
    SectionTitle("Marketplace plugin")
    Label("Daftar katalog dan status tetap terpisah. Sumber Git hanya ditambahkan jika dimasukkan di sini.", color = Muted, size = 12)
    Field("Sumber marketplace", marketplaceSource, { marketplaceSource = it.take(2048) }, enabled = ready)
    Field("Nama ref (opsional)", marketplaceRef, { marketplaceRef = it.take(128) }, enabled = ready)
    Action("Tambah marketplace", canDiscover && marketplaceSource.isNotBlank()) {
        engine.run {
            addMarketplace(marketplaceSource, marketplaceRef.takeIf { it.isNotBlank() })
            marketplaceSource = ""
            marketplaceRef = ""
        }
    }
    ErrorNotice(state.error, engine::clearError)
    if (state.integrationMessage.isNotBlank()) Label(engine.visibleText(state.integrationMessage), color = Muted)
    SectionTitle("Katalog integrasi")
    if (!edits.canUseSavedConnection) {
        Label("Katalog memakai konfigurasi tersimpan. Selesaikan perubahan sebelum menguji koneksi atau login.", color = Muted)
    } else if (!canDiscover) {
        Label("Uji koneksi dan login memerlukan runtime siap dan sesi chat yang sedang idle.", color = Muted)
    }
    Action("Muat katalog", canDiscover) { engine.run { discoverIntegrations(includeMcp = canUseSavedConnection) } }
    Action("Uji koneksi MCP", canUseSavedConnection) { engine.run { discoverIntegrations("mcpServerStatus/list") } }
    catalogLabels.forEach { (source, title) ->
        Divider()
        SectionTitle(title)
        val canRefresh = if (source == "mcpServerStatus/list") canUseSavedConnection else canDiscover
        QuietControl("Muat ulang", canRefresh) { engine.run { discoverIntegrations(source) } }
        val catalog = state.catalogs[source]
        if (catalog == null) Label("Belum dimuat", color = Muted)
        else {
            catalog.error?.let { Label(it, color = Muted) }
            if (catalog.entries.isEmpty() && catalog.error == null) Label("Kosong", color = Muted)
            catalog.entries.forEach { entry ->
                Label(engine.visibleText(entry.name))
                if (entry.status.isNotEmpty()) Label(engine.visibleText(entry.status), color = Muted, size = 13)
                if (entry.tools.isNotEmpty()) Label(engine.visibleText(entry.tools.joinToString()), size = 13)
                if (source == "mcpServerStatus/list" && entry.status == "Perlu login") {
                    QuietControl("Login", canUseSavedConnection) { engine.run { authenticateMcp(entry.name) } }
                }
                if (source.startsWith("plugin/")) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuietControl("Detail", canDiscover && entry.source != null) { engine.run { pluginAction("read", entry) } }
                    if (entry.installed) QuietControl("Lepas", canDiscover && entry.id != null) { engine.run { pluginAction("uninstall", entry) } }
                    else QuietControl("Pasang", canDiscover && entry.source != null && (entry.local || entry.remoteSource)) { engine.run { pluginAction("install", entry) } }
                }
            }
        }
    }
}
