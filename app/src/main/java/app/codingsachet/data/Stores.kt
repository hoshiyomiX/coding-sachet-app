package app.codingsachet.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import app.codingsachet.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.settings by preferencesDataStore("provider")
class Stores(private val context: Context) {
    private val base = stringPreferencesKey("baseUrl")
    private val model = stringPreferencesKey("model")
    private val secret = stringPreferencesKey("encryptedKey")
    private val sessions = File(context.filesDir, "sessions").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (ks.getKey("sachet-provider", null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("sachet-provider", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    suspend fun provider(): Pair<Provider, String> {
        val p = context.settings.data.first()
        val encrypted = p[secret]
        val clear = if (encrypted == null) "" else withContext(Dispatchers.IO) {
            val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
        }
        return Provider(p[base] ?: "https://api.xingchiapi.com", p[model] ?: "") to clear
    }
    suspend fun saveProvider(provider: Provider, apiKey: String) {
        val valid = provider.validated(); require(apiKey.isNotBlank()) { "API key wajib diisi" }
        val encrypted = withContext(Dispatchers.IO) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key())
            Base64.encodeToString(cipher.iv + cipher.doFinal(apiKey.toByteArray()), Base64.NO_WRAP)
        }
        context.settings.edit { it[base] = valid.baseUrl; it[model] = valid.model; it[secret] = encrypted }
    }
    suspend fun save(session: ChatSession) = withContext(Dispatchers.IO) {
        require(session.id.matches(Regex("[a-zA-Z0-9-]+")))
        val encoded = json.encodeToString(session).toByteArray()
        require(encoded.size <= 8 * 1024 * 1024) { "Sesi melebihi 8 MiB; buat chat baru" }
        require(File(sessions, session.id + ".json").exists() || sessions.listFiles().orEmpty().count { it.extension == "json" } < 100) { "Batas 100 sesi tercapai" }
        val file = AtomicFile(File(sessions, session.id + ".json"))
        val output = file.startWrite()
        try { output.write(encoded); file.finishWrite(output) }
        catch (e: Exception) { file.failWrite(output); throw e }
    }
    suspend fun history(): List<ChatSession> = withContext(Dispatchers.IO) {
        sessions.listFiles()?.filter { it.extension == "json" }?.sortedByDescending { it.lastModified() }?.mapNotNull {
            runCatching { json.decodeFromString<ChatSession>(AtomicFile(it).openRead().bufferedReader().use { r -> r.readText() }) }.getOrNull()
        }.orEmpty()
    }
}
