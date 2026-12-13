package app.codingsachet.core

enum class RuntimeSetupStage { Preparing, Acquiring, Verifying, Extracting, CheckingTools, Ready, Failed, Cancelled }

data class RuntimeSetupProgress(val stage: RuntimeSetupStage, val resourceName: String? = null,
    val bytesDone: Long = 0, val totalBytes: Long = 0, val reason: String? = null) {
    fun display(): String = when (stage) {
        RuntimeSetupStage.Preparing -> "Memeriksa berkas dan ruang kosong…"
        RuntimeSetupStage.Acquiring -> "Menyiapkan $resourceName · $bytesDone / $totalBytes byte" +
            if (totalBytes > 0) " (${acquisitionPercent()}%)" else ""
        RuntimeSetupStage.Verifying -> "Memverifikasi ${resourceName.orEmpty()}…"
        RuntimeSetupStage.Extracting -> "Mengekstrak ${resourceName.orEmpty()}…"
        RuntimeSetupStage.CheckingTools -> "Memeriksa coding tools…"
        RuntimeSetupStage.Ready -> "Runtime dan coding tools siap"
        RuntimeSetupStage.Failed -> "Pemasangan runtime gagal: ${reason.orEmpty()}"
        RuntimeSetupStage.Cancelled -> "Pemasangan runtime dibatalkan"
    }
}

fun RuntimeSetupProgress.acquisitionFraction(): Float? =
    if (stage == RuntimeSetupStage.Acquiring && totalBytes > 0) {
        (bytesDone.coerceIn(0L, totalBytes).toDouble() / totalBytes).toFloat()
    } else null

private fun RuntimeSetupProgress.acquisitionPercent(): Int =
    if (bytesDone >= totalBytes) 100 else (100.0 * bytesDone / totalBytes).toInt().coerceIn(0, 99)
