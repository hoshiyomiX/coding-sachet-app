package app.codingsachet.data

import app.codingsachet.core.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class ProviderApi {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(30, TimeUnit.SECONDS).build()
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
                ?: error("Endpoint bukan daftar model kompatibel; isi model manual")
        }
    }
}
