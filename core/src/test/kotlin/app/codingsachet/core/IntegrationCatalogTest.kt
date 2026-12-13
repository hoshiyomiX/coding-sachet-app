package app.codingsachet.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class IntegrationCatalogTest {
    @Test fun pagesAreBoundedAndPartialResultsSurviveErrors() = runBlocking {
        val result = discoverCatalog(null) { method, params ->
            Json.parseToJsonElement(when(method) {
                "plugin/list" -> """{"marketplaces":[],"marketplaceLoadErrors":[{}]}"""
                "plugin/installed" -> """{"marketplaces":[]}"""
                "app/list" -> """{"data":[{"name":"${if ("cursor" in params) "two" else "one"}"}],"nextCursor":"same"}"""
                "mcpServerStatus/list" -> """{"data":[{"name":"demo","resources":[],"tools":{"read":{}}},{"name":"broken","toolsError":"private"}]}"""
                else -> throw RpcFailure("unsupported", -32601)
            }).jsonObject
        }
        assertEquals(listOf("one", "two"), result.getValue("app/list").entries.map { it.name })
        assertEquals("Cursor berulang", result.getValue("app/list").error)
        assertNotNull(result.getValue("plugin/list").error)
        assertNull(result.getValue("plugin/installed").error)
        assertEquals(listOf("read"), result.getValue("mcpServerStatus/list").entries.first().tools)
        assertFalse(result.toString().contains("private"))
        assertEquals("Tidak didukung", result.getValue("config/read").error)
    }

    @Test fun effectiveWebModeIncludesOnlySafeOriginType() = runBlocking {
        val result = discoverCatalog(null, listOf("config/read")) { _, _ ->
            Json.parseToJsonElement("""{"config":{"web_search":"live"},"origins":{"web_search":{"name":{"type":"user","file":"/private/config.toml"},"version":"1"}}}""").jsonObject
        }.getValue("config/read")
        assertEquals("live · user", result.entries.single().status)
        assertFalse(result.toString().contains("/private/config.toml"))
    }

    @Test fun mcpAuthenticationAndConnectionStatesAreExplainedWithoutResources() = runBlocking {
        val result = discoverCatalog(null, listOf("mcpServerStatus/list")) { _, _ ->
            Json.parseToJsonElement("""{"data":[
                {"name":"oauth","authStatus":"oAuth","runtimeStatus":"authenticationRequired","resources":[],"resourceTemplates":[],"tools":{}},
                {"name":"connected","authStatus":"unknown","runtimeStatus":"connected","resources":[],"resourceTemplates":[],"tools":{"lookup":{"name":"lookup","inputSchema":{}}}}
            ]}""").jsonObject
        }.getValue("mcpServerStatus/list")
        assertEquals("Perlu login", result.entries[0].status)
        assertEquals("Siap diuji", result.entries[1].status)
        assertTrue(result.entries[1].tools.contains("lookup"), "available tools must remain visible without resources")
    }

    @Test fun marketplaceAddUsesSchemaSourceAndOptionalRefName() {
        val method = Class.forName("app.codingsachet.core.IntegrationCatalogKt").methods
            .singleOrNull { it.name == "marketplaceAddParams" && it.parameterCount == 2 }
        assertNotNull(method, "marketplaceAddParams should exist")
        assertEquals(
            buildJsonObject { put("source", "https://example.org/plugins.git"); put("refName", "stable") },
            method.invoke(null, "https://example.org/plugins.git", "stable")
        )
        assertFails { method.invoke(null, " \n ", null) }
    }

    @Test fun marketplaceRefreshRequestsFreshCatalog() = runBlocking {
        var actual: JsonObject? = null
        discoverCatalog(null, listOf("plugin/list")) { _, params ->
            actual = params
            Json.parseToJsonElement("""{"marketplaces":[]}""").jsonObject
        }
        assertEquals(true, actual?.get("forceRefetch")?.jsonPrimitive?.boolean)
        assertEquals(listOf("/workspace"), actual?.get("cwds")?.jsonArray?.map { it.jsonPrimitive.content })
    }
}
