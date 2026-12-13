package app.codingsachet.core

import kotlinx.serialization.json.*
import kotlin.test.*

class CodexExecutionPolicyTest {
    @Test fun providerConfigUsesNeverFullAccess() {
        val provider = Provider("https://example.com/v1", "provider/model")
        val config = provider.config()
        assertTrue(config.contains("approval_policy = \"never\""), config)
        assertTrue(config.contains("sandbox_mode = \"danger-full-access\""), config)
        assertFalse(config.contains("on-request"), config)
        assertFalse(config.contains("read-only"), config)
        assertTrue(config.contains("base_url = \"https://example.com/v1\""), config)
        assertTrue(config.contains("model = \"provider/model\""), config)
        assertTrue(config.contains("env_key = \"SACHET_API_KEY\""), config)
    }

    @Test fun threadAndTurnOverridesMatchCodexContract() {
        assertEquals(buildJsonObject {
            put("approvalPolicy", "never")
            put("sandbox", "danger-full-access")
        }, CodexExecutionPolicy.threadOverrides())
        assertEquals(buildJsonObject {
            put("approvalPolicy", "never")
            put("sandboxPolicy", buildJsonObject { put("type", "dangerFullAccess") })
        }, CodexExecutionPolicy.turnOverrides())
        assertEquals("approval_policy = \"never\"\nsandbox_mode = \"danger-full-access\"", CodexExecutionPolicy.configToml())
    }
}
