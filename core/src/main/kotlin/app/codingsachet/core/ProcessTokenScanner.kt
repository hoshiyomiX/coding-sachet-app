package app.codingsachet.core

import java.io.File

/** Finds a launcher and its descendants by the token inherited through their environment. */
object ProcessTokenScanner {
    fun findPids(token: String, procRoot: File = File("/proc")): Set<Int> {
        require(token.isNotBlank() && '\u0000' !in token)
        val marker = "SACHET_PROCESS_TOKEN=$token"
        return procRoot.listFiles().orEmpty().mapNotNull { entry ->
            val pid = entry.name.toIntOrNull() ?: return@mapNotNull null
            val matches = runCatching {
                entry.resolve("environ").readBytes().toString(Charsets.ISO_8859_1)
                    .split('\u0000').any { it == marker }
            }.getOrDefault(false)
            pid.takeIf { matches }
        }.toSet()
    }
}
