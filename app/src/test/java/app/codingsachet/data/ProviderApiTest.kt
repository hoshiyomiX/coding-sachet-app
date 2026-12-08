package app.codingsachet.data

import app.codingsachet.core.Provider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.*

class ProviderApiTest {
    private val provider = Provider("https://unsaved.example/v1")
    private fun api(requests: MutableList<Request>, result: String, code: Int = 200): ProviderApi = ProviderApi(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request(); requests += request
        val body = if (request.url.encodedPath.endsWith("/models")) """{"data":[{"id":"model-z"},{"id":"model-a"}]}""" else result
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (request.url.encodedPath.endsWith("/models")) 200 else code)
            .message("fixture").body(body.toResponseBody("application/json".toMediaType())).build()
    }.build())
    @Test fun unknownModelOnlyChecksTheCatalogueWithoutChoosingItsFirstEntry() = runBlocking {
        val requests = mutableListOf<Request>()
        val checked = api(requests, "unused").check(provider, "fixture-key", null)
        assertEquals(listOf("model-a", "model-z"), checked.models)
        assertNull(checked.responsesVerified)
        assertEquals(listOf("/v1/models"), requests.map { it.url.encodedPath })
    }
    @Test fun knownChatModelUsesIsolatedNonStoredResponsesRequest() = runBlocking {
        val requests = mutableListOf<Request>()
        val checked = api(requests, """{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"OK"}]}]}""").check(provider, "fixture-key", "chat-model")
        assertEquals(true, checked.responsesVerified)
        assertEquals(listOf("/v1/models", "/v1/responses"), requests.map { it.url.encodedPath })
        val body = Buffer().also { requests.last().body!!.writeTo(it) }.readUtf8()
        val payload = Json.parseToJsonElement(body).jsonObject
        assertEquals("chat-model", payload["model"]!!.jsonPrimitive.content)
        assertEquals(false, payload["store"]!!.jsonPrimitive.boolean)
        assertFalse(body.contains("threadId")); assertFalse(body.contains("fixture-key"))
    }
    @Test fun completedWithoutVisibleTextDoesNotClaimResponsesCompatibility(): Unit = runBlocking {
        val requests = mutableListOf<Request>()
        assertFailsWith<IllegalStateException> { api(requests, """{"status":"completed","output":[]}""").check(provider, "fixture-key", "chat-model") }
    }
    @Test fun providerFailureNeverCopiesTheResponseBodyOrCredentialsIntoDebug() = runBlocking {
        val requests = mutableListOf<Request>()
        val error = assertFailsWith<IllegalStateException> { api(requests, "fixture-key private server body", 401).check(provider, "fixture-key", "chat-model") }
        assertTrue(error.message!!.contains("401"))
        assertFalse(error.message!!.contains("fixture-key")); assertFalse(error.message!!.contains("private server body"))
    }
}
