package app.codingsachet.core

enum class AppStatus(val label: String) { READY("Ready"), CONNECTING("Menghubungkan"), PROCESSING("Memproses"), STREAMING("Streaming"), ERROR("Error") }

fun appStatus(state: AppState): AppStatus = when {
    state.error != null -> AppStatus.ERROR
    !state.busy -> AppStatus.READY
    state.bridge == LinkState.CHECKING -> AppStatus.CONNECTING
    state.providerLink == LinkState.STREAMING -> AppStatus.STREAMING
    else -> AppStatus.PROCESSING
}

fun navigationProjects(projects: List<String>): List<String> = projects.filter { it != "connection-check" }
