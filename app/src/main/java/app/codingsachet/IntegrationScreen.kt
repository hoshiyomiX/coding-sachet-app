package app.codingsachet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.codingsachet.core.AppState
import app.codingsachet.core.McpEndpoint
import app.codingsachet.core.RuntimePrivilege

private val catalogLabels = mapOf(
    "config/read" to "Konfigurasi efektif",
    "plugin/list" to "Marketplace",
    "plugin/installed" to "Plugin terpasang",
    "app/list" to "Aplikasi",
    "mcpServerStatus/list" to "Server MCP"
)

@Composable internal fun IntegrationScreen(engine: Engine, state: AppState) {
    val saved = state.integrations
    var draft by remember(saved) { mutableStateOf(saved) }
    var endpointName by remember { mutableStateOf("") }
    var endpointUrl by remember { mutableStateOf("") }
    var marketplaceSource by remember { mutableStateOf("") }
    var marketplaceRef by remember { mutableStateOf("") }
    var searchKey by remember { mutableStateOf("") }
    var removeKey by remember { mutableStateOf(false) }
    val ready = !state.busy && !state.metadataLoading
    val canDiscover = ready && state.runtimeReady && state.session != null
    val valid = remember(draft) { runCatching { draft.validate() }.isSuccess }

    SectionTitle("Riset web")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("Native", "MCP", "Otomatis").forEach { mode ->
            QuietControl(mode, ready, selected = draft.research == mode, modifier = Modifier.weight(1f)) {
                draft = draft.copy(research = mode)
            }
        }
    }
    listOf("", "disabled", "cached", "indexed", "live").forEach { mode ->
        QuietControl(mode.ifEmpty { "Default" }, ready, selected = draft.webMode == mode) { draft = draft.copy(webMode = mode) }
    }
    Field("Kunci Brave Search", searchKey, { searchKey = it.take(4096); removeKey = false }, secret = true, enabled = ready)
    if (saved.hasSearchKey) QuietControl("Hapus kunci", ready, selected = removeKey) {
        searchKey = ""
        removeKey = !removeKey
    }
    QuietControl("Preview browser", ready, selected = draft.browser) { draft = draft.copy(browser = !draft.browser) }
    if (draft.browser && state.runtimeAccess.privilege == RuntimePrivilege.ROOT) {
        Label("Preview browser tidak tersedia pada sesi root.", color = Muted)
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietControl(if (server.enabled) "Nonaktifkan" else "Aktifkan", ready) {
                    draft = draft.copy(servers = draft.servers.map { if (it.id == server.id) it.copy(enabled = !it.enabled) else it })
                }
                QuietControl("Hapus", ready) { draft = draft.copy(servers = draft.servers.filterNot { it.id == server.id }) }
            }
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
    Action("Simpan", ready && valid && (draft != saved || searchKey.isNotBlank() || removeKey), accent = true) {
        engine.run {
            saveIntegrations(draft, if (removeKey) "" else searchKey.takeIf { it.isNotBlank() })
            searchKey = ""
            removeKey = false
        }
    }
    ErrorNotice(state.error, engine::clearError)
    if (state.integrationMessage.isNotBlank()) Label(engine.visibleText(state.integrationMessage), color = Muted)
    Action("Muat katalog", canDiscover) { engine.run { discoverIntegrations() } }
    Action("Uji koneksi MCP", canDiscover) { engine.run { discoverIntegrations("mcpServerStatus/list") } }
    catalogLabels.forEach { (source, title) ->
        Divider()
        SectionTitle(title)
        QuietControl("Muat ulang", canDiscover) { engine.run { discoverIntegrations(source) } }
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
                    QuietControl("Login", canDiscover) { engine.run { authenticateMcp(entry.name) } }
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
