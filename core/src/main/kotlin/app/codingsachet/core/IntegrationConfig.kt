package app.codingsachet.core

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import kotlinx.serialization.Serializable

@Serializable data class McpEndpoint(val id: String, val url: String, val enabled: Boolean = true)

private data class TomlConfigBlock(val header: String?, val body: MutableList<String>)

private fun tomlTableName(line: String): String? {
    val value = line.trim()
    if (!value.startsWith("[") || !value.endsWith("]") || value.startsWith("[[")) return null
    return value.substring(1, value.length - 1).trim().replace("\"", "").replace("'", "")
}

private fun tomlAssignmentKey(line: String): String? {
    val match = Regex("^\\s*(?:\"([^\"]+)\"|'([^']+)'|([A-Za-z0-9_-]+))\\s*=").find(line)
        ?: return null
    return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
}

private fun configBlocks(lines: List<String>): MutableList<TomlConfigBlock> {
    val blocks = mutableListOf(TomlConfigBlock(null, mutableListOf()))
    lines.forEach { line ->
        val table = tomlTableName(line)
        if (table == null) blocks.last().body += line
        else blocks += TomlConfigBlock(table, mutableListOf(line))
    }
    return blocks
}

private val shellSensitiveEnvironmentKeys = listOf(
    "BRAVE_API_KEY", "SACHET_API_KEY", "SACHET_BROWSER_SOCKET", "SACHET_BROWSER_TOKEN"
)

private fun mergeSecretShellFilter(text: String): String {
    val blocks = configBlocks(text.lines())
    val filterBlocks = blocks.indices.filter { blocks[it].header == "shell_environment_policy.filters" }
    if (filterBlocks.isNotEmpty()) {
        val first = filterBlocks.first()
        val retained = filterBlocks.flatMap { index -> blocks[index].body.drop(1) }
            .filterNot { line -> shellSensitiveEnvironmentKeys.any { tomlAssignmentKey(line).equals(it, ignoreCase = true) } } +
            shellSensitiveEnvironmentKeys.map { "$it = \"exclude\"" }
        blocks[first].body.clear()
        blocks[first].body += "[shell_environment_policy.filters]"
        blocks[first].body += retained
        filterBlocks.drop(1).asReversed().forEach(blocks::removeAt)
        return blocks.joinToString("\n") { it.body.joinToString("\n") }.trim()
    }

    val rootIndex = blocks.indexOfFirst { it.header == "shell_environment_policy" }
    if (rootIndex >= 0) {
        val root = blocks[rootIndex]
        val filterRows = root.body.indices.filter { tomlAssignmentKey(root.body[it]).equals("filters", ignoreCase = true) }
        if (filterRows.size > 1) error("Tidak dapat menggabungkan beberapa filter shell yang ada")
        if (filterRows.isEmpty()) {
            root.body += shellSensitiveEnvironmentKeys.joinToString(", ", prefix = "filters = { ", postfix = " }") {
                "$it = \"exclude\""
            }
        } else {
            val row = filterRows.single()
            val line = root.body[row]
            val equals = line.indexOf('=')
            val value = line.substring(equals + 1).trim()
            require(value.startsWith("{") && value.lastIndexOf('}') > 0) {
                "Tidak dapat menggabungkan format filter shell yang ada dengan aman"
            }
            val end = value.lastIndexOf('}')
            val entries = value.substring(1, end).split(',').map(String::trim)
                .filter { it.isNotEmpty() }
                .filterNot { line -> shellSensitiveEnvironmentKeys.any { tomlAssignmentKey(line).equals(it, ignoreCase = true) } }
            val suffix = value.substring(end + 1)
            val spacing = line.substring(equals + 1).takeWhile(Char::isWhitespace)
            root.body[row] = line.substring(0, equals + 1) + spacing + "{" +
                (entries + shellSensitiveEnvironmentKeys.map { "$it = \"exclude\"" }).joinToString(", ", prefix = " ", postfix = " ") +
                "}" + suffix
        }
        return blocks.joinToString("\n") { it.body.joinToString("\n") }.trim()
    }

    blocks += TomlConfigBlock("shell_environment_policy.filters", mutableListOf(
        "[shell_environment_policy.filters]", *shellSensitiveEnvironmentKeys.map { "$it = \"exclude\"" }.toTypedArray()
    ))
    return blocks.joinToString("\n") { it.body.joinToString("\n") }.trim()
}

@Serializable data class IntegrationConfig(
    val webMode: String = "", val servers: List<McpEndpoint> = emptyList(),
    val research: String = "Native", val browser: Boolean = false, val hasSearchKey: Boolean = false
) {
    fun forRuntime(rootPrivilege: Boolean): IntegrationConfig = if (rootPrivilege) copy(browser = false) else this

    fun launchEnvironment(searchKey: String?, browserEnvironment: Map<String, String> = emptyMap()): Map<String, String> = buildMap {
        if (research != "Native" && hasSearchKey && !searchKey.isNullOrBlank()) put("BRAVE_API_KEY", searchKey)
        if (browser) browserEnvironment.filterKeys {
            it == "SACHET_BROWSER_SOCKET" || it == "SACHET_BROWSER_TOKEN"
        }.forEach { (name, value) -> put(name, value) }
    }

    fun validate() {
        require(webMode in listOf("", "disabled", "cached", "indexed", "live"))
        require(research in listOf("Native", "MCP", "Otomatis"))
        require(servers.distinctBy { it.id }.size == servers.size) { "Nama server sudah digunakan" }
        servers.forEach { endpoint ->
            require(endpoint.id.matches(Regex("[a-z][a-z0-9_-]{0,39}")) && endpoint.id !in listOf("research", "browser")) { "Nama server tidak valid" }
            val uri = runCatching { URI(endpoint.url) }.getOrNull()
            require(uri != null && uri.scheme == "https" && uri.host != null && uri.userInfo == null &&
                uri.query == null && uri.fragment == null) { "Gunakan URL HTTPS tanpa kredensial, query atau fragmen" }
        }
    }

    fun write(file: File, provider: Provider) {
        validate()
        val mode = when {
            research != "Native" -> "disabled"
            else -> webMode
        }
        val old = if (file.exists()) file.readText() else ""
        val managed = setOf("web_search", "model", "approval_policy", "sandbox_mode", "model_provider")
        var top = true
        var skip = false
        var retained = old.lines().filter { line ->
            val value = line.trimStart()
            if (value.startsWith("[")) {
                top = false
                val table = value.substringBefore(']').removePrefix("[").trim().replace("\"", "").replace("'", "")
                skip = table == "model_providers.sachet" || table.startsWith("mcp_servers.sachet_")
            }
            !skip && !(top && value.substringBefore('=').trim() in managed)
        }.joinToString("\n").trim()
        retained = mergeSecretShellFilter(retained)
        val text = buildString {
            if (mode.isNotEmpty()) appendLine("web_search = \"$mode\"")
            appendLine(provider.config().substringBefore("[model_providers"))
            appendLine(retained)
            appendLine("[model_providers" + provider.config().substringAfter("[model_providers"))
            for (server in servers.filter { it.enabled }) {
                appendLine("[mcp_servers.sachet_${server.id}]")
                appendLine("url = \"${server.url}\"")
            }
            fun adapter(name: String, env: List<String>) {
                appendLine("[mcp_servers.sachet_$name]")
                appendLine("command = \"/usr/bin/python3\"")
                appendLine("args = [\"/usr/lib/coding-sachet/mcp/$name.py\"]")
                appendLine("env_vars = [${env.joinToString { "\"$it\"" }}]")
            }
            if (research != "Native") adapter("research", listOf("BRAVE_API_KEY"))
            if (browser) adapter("browser", listOf("SACHET_BROWSER_SOCKET", "SACHET_BROWSER_TOKEN"))
        }
        val temp = File.createTempFile("config-", ".tmp", file.absoluteFile.parentFile)
        try {
            temp.writeText(text)
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { temp.delete() }
    }
}
