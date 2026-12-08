package app.codingsachet

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.widget.Toast
import app.codingsachet.core.*
import app.codingsachet.diagnostics.AppDiagnostics
import kotlinx.coroutines.*

@Composable internal fun ProviderScreen(engine: Engine, state: AppState, modifier: Modifier = Modifier, onSaved: () -> Unit) {
    var url by rememberSaveable { mutableStateOf(state.provider.baseUrl) }
    // Credentials never enter saved-state bundles or diagnostics.
    var key by remember { mutableStateOf("") }
    var keyEdited by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    var catalogue by remember { mutableStateOf(CatalogueState()) }
    var working by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun safe(e: Throwable): String = engine.visibleText(e.message ?: "Operasi Provider gagal").let { if (key.isEmpty()) it else it.replace(key, "[redacted]") }.take(800)
    LaunchedEffect(Unit) { val saved = engine.savedKey(); if (!keyEdited) key = saved }
    LaunchedEffect(url, key) {
        catalogue = catalogue.begin(); val request = catalogue.generation
        note = ""; error = null
        val provider = runCatching { Provider(url).validated() }.getOrNull()
        if (provider == null || key.isBlank()) { catalogue = catalogue.complete(request, emptyList(), null); return@LaunchedEffect }
        delay(400)
        try {
            val models = engine.models(provider, key)
            ensureActive()
            catalogue = catalogue.complete(request, models, null)
            AppDiagnostics.event("provider_catalog", stage = "provider", count = models.size)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            ensureActive(); catalogue = catalogue.complete(request, emptyList(), safe(e) + "\nstage=provider; method=GET/models")
            AppDiagnostics.error(e, "provider")
        }
    }
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Label("Hubungkan Provider", size = 24); Label("Kredensial disimpan terenkripsi di perangkat.", color = Muted, size = 12) }
        item { Field("Base URL", url, { url = it }, enabled = !working && !state.busy) }
        item {
            Field("API key", key, { keyEdited = true; key = it }, secret = !reveal, enabled = !working && !state.busy)
            QuietControl(if (reveal) "Sembunyikan key" else "Tampilkan key") { reveal = !reveal }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("Uji koneksi", !working && !state.busy && key.isNotBlank()) {
                    scope.launch {
                        working = true; note = "Menguji koneksi…"; error = null
                        try { note = engine.checkProvider(Provider(url), key).detail }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { note = ""; error = safe(e) + "\nstage=provider-test"; AppDiagnostics.error(e, "provider") }
                        finally { working = false }
                    }
                }
                Action("Simpan", !working && !state.busy && key.isNotBlank(), accent = true) {
                    scope.launch {
                        working = true; error = null
                        try {
                            engine.saveProvider(Provider(url), key)
                            Toast.makeText(context, "Provider disimpan", Toast.LENGTH_SHORT).show(); onSaved()
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = safe(e) + "\nstage=provider-save"; AppDiagnostics.error(e, "provider") }
                        finally { working = false }
                    }
                }
            }
        }
        if (note.isNotBlank()) item { Label(note, color = Muted, size = 13) }
        item { ErrorNotice(error ?: state.error, { error = null; engine.clearError() }) }
        item { Divider(); SectionTitle("Model tersedia") }
        when {
            catalogue.loading -> item { Label("Memuat model…", color = Muted) }
            catalogue.error != null -> item { ErrorNotice(catalogue.error) }
            key.isBlank() -> item { Label("Isi URL dan API key untuk memuat model.", color = Muted) }
            catalogue.models.isEmpty() -> item { Label("Tidak ada model yang tersedia.", color = Muted) }
            else -> items(catalogue.models, key = { it }) { name ->
                Label(engine.visibleText(name).let { if (key.isEmpty()) it else it.replace(key, "[redacted]") }, Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
        }
    }
}
