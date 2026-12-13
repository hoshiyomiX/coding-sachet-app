package app.codingsachet.core

import kotlin.test.*
import java.nio.file.Files

class IntegrationConfigTest {
    @Test fun repeatedLaunchPreservesNativeTablesAndRemovesDisabledServices() {
        val file = Files.createTempDirectory("settings").resolve("config.toml").toFile()
        val native = "[plugins.\"demo@local\"]\nenabled = true\n"
        file.writeText(Provider().config() + "\n" + native)
        val config = IntegrationConfig(webMode = "live", servers = listOf(McpEndpoint("docs", "https://example.org/mcp")))
        repeat(2) { config.write(file, Provider()) }
        val text = file.readText()
        assertEquals(1, text.lines().count { it == "[mcp_servers.sachet_docs]" })
        assertTrue(text.contains(native.trim()))
        assertTrue(text.substringBefore("[model_providers").contains("web_search = \"live\""))
        IntegrationConfig().write(file, Provider())
        assertFalse(file.readText().contains("web_search"))
        assertFalse(file.readText().contains("sachet_docs"))
        assertTrue(file.readText().contains(native.trim()))
    }
    @Test fun invalidEndpointsCannotReplaceExistingConfig() {
        val file = Files.createTempFile("original", ".toml").toFile().apply { writeText("# original") }
        for (url in listOf("http://example.org", "https://user@example.org", "https://example.org/?token=secret")) {
            assertFails { IntegrationConfig(servers = listOf(McpEndpoint("docs", url))).write(file, Provider()) }
            assertEquals("# original", file.readText())
        }
    }

    @Test fun launchEnvironmentKeepsSearchKeyOutOfConfigAndFiltersBrowserValues() {
        val config = IntegrationConfig(research = "MCP", browser = true, hasSearchKey = true)
        assertEquals(mapOf("BRAVE_API_KEY" to "private", "SACHET_BROWSER_TOKEN" to "session"),
            config.launchEnvironment("private", mapOf("SACHET_BROWSER_TOKEN" to "session", "PATH" to "/bad")))
        assertTrue(IntegrationConfig(research = "Native", hasSearchKey = true).launchEnvironment("private").isEmpty())
        assertTrue(IntegrationConfig(research = "MCP", hasSearchKey = false).launchEnvironment(" ").isEmpty())
    }

    @Test fun forwardsSearchKeyOnlyToResearchMcpNotShellChildren() {
        val file = Files.createTempFile("research-env", ".toml").toFile()
        IntegrationConfig(research = "MCP", hasSearchKey = true).write(file, Provider())
        val text = file.readText()
        assertTrue(text.contains("[shell_environment_policy.filters]"), text)
        assertTrue(text.contains("BRAVE_API_KEY = \"exclude\""), text)
        assertTrue(text.contains("SACHET_API_KEY = \"exclude\""), text)
        assertTrue(text.contains("env_vars = [\"BRAVE_API_KEY\"]"), text)
    }

    @Test fun providerKeyIsAlwaysExcludedFromShellChildren() {
        val file = Files.createTempFile("provider-shell-env", ".toml").toFile()
        IntegrationConfig().write(file, Provider())
        assertTrue(file.readText().contains("SACHET_API_KEY = \"exclude\""), file.readText())
    }

    @Test fun browserSessionEnvironmentNeverReachesShellChildren() {
        val file = Files.createTempFile("browser-shell-env", ".toml").toFile()
        IntegrationConfig(browser = true).write(file, Provider())
        val text = file.readText()
        assertTrue(text.contains("SACHET_BROWSER_SOCKET = \"exclude\""), text)
        assertTrue(text.contains("SACHET_BROWSER_TOKEN = \"exclude\""), text)
        assertTrue(text.contains("env_vars = [\"SACHET_BROWSER_SOCKET\", \"SACHET_BROWSER_TOKEN\"]"), text)
    }

    @Test fun researchShellFilterPreservesExistingNestedFilters() {
        val file = Files.createTempFile("existing-shell-policy", ".toml").toFile()
        file.writeText("""[shell_environment_policy]
inherit = "core"
[shell_environment_policy.filters]
EXISTING_MARKER = "include"
BRAVE_API_KEY = "include"
""")
        IntegrationConfig(research = "MCP", hasSearchKey = true).write(file, Provider())
        val text = file.readText()
        assertEquals(1, text.lines().count { it.trim() == "[shell_environment_policy.filters]" })
        assertTrue(text.contains("inherit = \"core\""), text)
        assertTrue(text.contains("EXISTING_MARKER = \"include\""), text)
        assertTrue(text.contains("BRAVE_API_KEY = \"exclude\""), text)
        assertTrue(text.contains("SACHET_API_KEY = \"exclude\""), text)
    }

    @Test fun researchShellFilterPreservesExistingInlineFilters() {
        val file = Files.createTempFile("inline-shell-policy", ".toml").toFile()
        file.writeText("""[shell_environment_policy]
inherit = "core"
filters = { EXISTING_MARKER = "include", BRAVE_API_KEY = "include" }
""")
        IntegrationConfig(research = "MCP", hasSearchKey = true).write(file, Provider())
        val text = file.readText()
        assertEquals(1, text.lines().count { it.trim() == "[shell_environment_policy]" })
        assertTrue(text.contains("filters = { EXISTING_MARKER = \"include\", BRAVE_API_KEY = \"exclude\", SACHET_API_KEY = \"exclude\", SACHET_BROWSER_SOCKET = \"exclude\", SACHET_BROWSER_TOKEN = \"exclude\" }"), text)
    }

    @Test fun automaticResearchDoesNotFallBackToUnverifiedNativeSearch() {
        val file = Files.createTempFile("automatic", ".toml").toFile()
        IntegrationConfig(research = "Otomatis", hasSearchKey = false).write(file, Provider())
        assertTrue(file.readText().lines().contains("web_search = \"disabled\""))
    }

    @Test fun rootRuntimeDisablesAppUidBrowserBridge() {
        val method = IntegrationConfig::class.java.methods.singleOrNull { it.name == "forRuntime" }
        assertNotNull(method, "IntegrationConfig.forRuntime must exist")
        val configured = IntegrationConfig(browser = true)
        assertTrue((method.invoke(configured, false) as IntegrationConfig).browser)
        assertFalse((method.invoke(configured, true) as IntegrationConfig).browser)
    }

}
