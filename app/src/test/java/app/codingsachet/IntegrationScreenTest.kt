package app.codingsachet

import app.codingsachet.core.IntegrationConfig
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IntegrationScreenTest {
    @Test fun draftGuardsSavedConnectionTest() {
        val saved = IntegrationConfig()
        assertTrue(integrationEdits(saved, saved, false, false, "", "").canUseSavedConnection)
        assertFalse(integrationEdits(saved, saved.copy(browser = !saved.browser), false, false, "", "").canUseSavedConnection)
        assertFalse(integrationEdits(saved, saved, true, false, "", "").canUseSavedConnection)
        assertFalse(integrationEdits(saved, saved, false, true, "", "").canUseSavedConnection)
        assertFalse(integrationEdits(saved, saved, false, false, "Server", "").canUseSavedConnection)
        assertFalse(integrationEdits(saved, saved, false, false, "", "https://example.test").canUseSavedConnection)
    }
    @Test fun unrelatedMcpServerDoesNotSuppressMissingSearchConfigurationNotice() {
        val source = File("src/main/java/app/codingsachet/IntegrationScreen.kt").readText()
        val notice = source.substringAfter("if (draft.research == \"Native\")")
            .substringBefore("SectionTitle(\"Server MCP HTTPS\")")
        assertFalse(notice.contains("draft.servers.none { it.enabled }"))
        assertTrue(notice.contains("!saved.hasSearchKey"))
        assertTrue(notice.contains("Adapter riset Brave belum dikonfigurasi"))
    }

    @Test fun authenticationRequiredMcpOffersNativeLoginAction() {
        val source = File("src/main/java/app/codingsachet/IntegrationScreen.kt").readText()
        assertTrue(source.contains("entry.status == \"Perlu login\""))
        assertTrue(source.contains("QuietControl(\"Login\""))
        assertTrue(source.contains("authenticateMcp(entry.name)"))
    }
}
