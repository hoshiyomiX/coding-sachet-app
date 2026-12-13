package app.codingsachet

import app.codingsachet.core.AppState
import app.codingsachet.core.RuntimeSetupStage
import app.codingsachet.core.acquisitionFraction

internal data class SetupPresentation(
    val title: String,
    val detail: String?,
    val fraction: Float?,
    val active: Boolean,
    val retryable: Boolean,
    val showInChat: Boolean,
)

internal fun setupPresentation(state: AppState, minimal: Boolean): SetupPresentation {
    val progress = state.runtimeSetup
    val stage = progress?.stage
    val canRetry = state.startupIssue == null && !state.busy && !state.metadataLoading && !state.runtimeSetupActive
    val fraction = progress?.acquisitionFraction()
    val source = if (minimal) "Berkas yang belum tersimpan memerlukan internet." else "Berkas tersedia di aplikasi."
    val title = when (stage) {
        RuntimeSetupStage.Preparing -> "Memeriksa berkas dan ruang kosong…"
        RuntimeSetupStage.Acquiring -> "Menyiapkan berkas"
        RuntimeSetupStage.Verifying -> "Memeriksa integritas berkas…"
        RuntimeSetupStage.Extracting -> "Mengekstrak runtime…"
        RuntimeSetupStage.CheckingTools -> "Memeriksa alat coding…"
        RuntimeSetupStage.Ready -> "✓ Runtime siap"
        RuntimeSetupStage.Failed -> "Pemasangan runtime gagal"
        RuntimeSetupStage.Cancelled -> "Pemasangan dibatalkan"
        null -> if (state.runtimeReady) "✓ Runtime siap" else "Menyiapkan runtime…"
    }
    val terminalFailure = stage == RuntimeSetupStage.Failed || stage == RuntimeSetupStage.Cancelled
    val detail = when {
        fraction != null -> {
            val done = progress.bytesDone.coerceIn(0, progress.totalBytes)
            val percent = if (done == progress.totalBytes) 100 else (100.0 * done / progress.totalBytes).toInt().coerceAtMost(99)
            "$percent% · ${done / 1_048_576} dari ${progress.totalBytes / 1_048_576} MiB\n$source"
        }
        terminalFailure -> progress?.reason?.takeIf(String::isNotBlank)
        stage == RuntimeSetupStage.Ready || state.runtimeReady && stage == null -> null
        else -> source
    }
    return SetupPresentation(title, detail, fraction, state.runtimeSetupActive, canRetry && terminalFailure,
        state.runtimeSetupActive || terminalFailure || stage != RuntimeSetupStage.Ready && !state.runtimeReady)
}
