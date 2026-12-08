package app.codingsachet.data

import app.codingsachet.core.Provider
import app.codingsachet.core.ProviderCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class ProviderApi(private val http: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(30, TimeUnit.SECONDS).build()) {
    suspend fun models(provider: Provider, key: String): List<String> = withContext(Dispatchers.IO) {
        require(key.isNotBlank() && !key.contains('\n') && !key.contains('\r')) { "API key tidak valid" }
        val request = Request.Builder().url(provider.modelsUrl).header("Authorization", "Bearer $key").build()
        http.newCall(request).execute().use { response ->
            // Never include response body or credentials in an error/log.
            check(response.isSuccessful) { "Daftar model HTTP ${response.code}. Periksa URL API (mis. path /v1) dan key; URL tidak diubah otomatis." }
            val body = response.body ?: error("Respons kosong")
            require(body.contentLength() <= 2_097_152) { "Respons model terlalu besar" }
            val source = body.source(); source.request(2_097_153L)
            require(source.buffer.size <= 2_097_152L) { "Respons model terlalu besar" }
            val text = source.readUtf8()
            Json.parseToJsonElement(text).jsonObject["data"]?.jsonArray?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }?.sorted()
                ?: error("Endpoint bukan daftar model kompatibel")
        }
    }
    suspend fun check(provider: Provider, key: String, model: String?): ProviderCheck {
        val catalogue = models(provider, key)
        if (model.isNullOrBlank()) return ProviderCheck(catalogue, null, "Katalog diterima. Responses belum diuji: pilih model dalam chat dahulu.")
        return withContext(Dispatchers.IO) {
            val payload = buildJsonObject {
                put("model", model); put("input", "Reply with exactly OK. Do not use tools.")
                put("max_output_tokens", 32); put("store", false)
            }
            val request = Request.Builder().url(provider.validated().baseUrl + "/responses")
                .header("Authorization", "Bearer $key").post(payload.toString().toRequestBody("application/json".toMediaType())).build()
            http.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "Responses HTTP ${response.code}\nstage=provider-test method=POST/responses" }
                val body = response.body ?: error("Responses kosong")
                require(body.contentLength() <= 2_097_152) { "Responses terlalu besar" }
                val source = body.source(); source.request(2_097_153L)
                require(source.buffer.size <= 2_097_152L) { "Responses terlalu besar" }
                val result = Json.parseToJsonElement(source.readUtf8()).jsonObject
                val visibleOutput = (result["output"] as? JsonArray).orEmpty().any { item ->
                    val message = item as? JsonObject
                    (message?.get("content") as? JsonArray).orEmpty().any { content ->
                        val part = content as? JsonObject
                        (part?.get("type") as? JsonPrimitive)?.contentOrNull == "output_text" &&
                            !(part?.get("text") as? JsonPrimitive)?.contentOrNull.isNullOrBlank()
                    }
                }
                check(result["status"]?.jsonPrimitive?.content == "completed" && visibleOutput) { "Responses belum mengembalikan teks hasil selesai" }
                ProviderCheck(catalogue, true, "Katalog dan Responses terverifikasi. Percakapan tetap utuh.")
            }
        }
    }
}
