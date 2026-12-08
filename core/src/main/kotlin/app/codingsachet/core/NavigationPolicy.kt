package app.codingsachet.core

data class NavigationState(val destination: String = "chat", val settings: String? = null, val drawer: Boolean = false)
fun navigateBack(state: NavigationState): NavigationState? = when {
    state.drawer -> state.copy(drawer = false)
    state.settings != null && state.settings != "settings" -> state.copy(settings = "settings")
    state.settings != null -> state.copy(settings = null)
    state.destination != "chat" -> state.copy(destination = "chat")
    else -> null
}

data class CatalogueState(val generation: Long = 0, val loading: Boolean = false, val models: List<String> = emptyList(), val error: String? = null) {
    fun begin() = CatalogueState(generation + 1, loading = true)
    fun complete(request: Long, models: List<String>, error: String?): CatalogueState =
        if (request != generation) this else copy(loading = false, models = models.distinct().sorted(), error = error)
}
