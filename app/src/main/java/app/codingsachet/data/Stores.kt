package app.codingsachet.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import app.codingsachet.core.*
import app.codingsachet.runtime.RootLatchStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.settings by preferencesDataStore("provider")
class Stores(private val context: Context) : RootLatchStore {
    private val base = stringPreferencesKey("baseUrl")
    private val model = stringPreferencesKey("model")
    private val secret = stringPreferencesKey("encryptedKey")
    private val integrationConfig = stringPreferencesKey("integrationConfig")
    private val searchSecret = stringPreferencesKey("encryptedSearchKey")
    private val appearance = stringPreferencesKey("appearance")
    private val rootLatch = stringPreferencesKey("rootProbeLatch")
    val appearanceFlow = context.settings.data.map { it[appearance] ?: "system" }
    suspend fun saveAppearance(value: String) {
        require(value in setOf("system", "light", "dark"))
        context.settings.edit { it[appearance] = value }
    }
    private val legacy = SessionStore(File(context.filesDir, "sessions"),
        readFile = { file -> AtomicFile(file).openRead().use { it.readBytes() } },
        writeFile = { target, bytes ->
            val file = AtomicFile(target); val output = file.startWrite()
            try { output.write(bytes); file.finishWrite(output) }
            catch (e: Exception) { file.failWrite(output); throw e }
        })
    private val sessions by lazy { SqlSessionRepository(AndroidSqlDriver(context)).also { it.migrate(legacy) } }
    private fun key(alias: String = "sachet-provider"): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (ks.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    suspend fun integrations(): IntegrationConfig {
        val prefs = context.settings.data.first()
        val stored = runCatching {
            (prefs[integrationConfig]?.let { Json.decodeFromString<IntegrationConfig>(it) } ?: IntegrationConfig()).also { it.validate() }
        }.getOrDefault(IntegrationConfig())
        return stored.copy(hasSearchKey = prefs[searchSecret] != null)
    }
    suspend fun integrationSearchKey(): String? = withContext(Dispatchers.IO) {
        val encrypted = context.settings.data.first()[searchSecret] ?: return@withContext null
        val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key("sachet-research"), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
    }
    suspend fun saveIntegrations(config: IntegrationConfig, searchKey: String?) {
        config.validate()
        require(searchKey == null || searchKey.length <= 4096 && searchKey.none { it.isISOControl() }) { "Kunci pencarian tidak valid" }
        val encrypted = searchKey?.takeIf { it.isNotBlank() }?.let { clear ->
            withContext(Dispatchers.IO) {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key("sachet-research"))
                Base64.encodeToString(cipher.iv + cipher.doFinal(clear.toByteArray()), Base64.NO_WRAP)
            }
        }
        context.settings.edit {
            it[integrationConfig] = Json.encodeToString(IntegrationConfig.serializer(), config.copy(hasSearchKey = false))
            if (encrypted != null) it[searchSecret] = encrypted
            else if (searchKey != null) it.remove(searchSecret)
        }
    }
    suspend fun provider(): Pair<Provider, String> {
        val p = context.settings.data.first()
        val provider = Provider(p[base] ?: "https://api.xingchiapi.com", p[model] ?: "")
        val encrypted = p[secret]
        val clear = if (encrypted == null) "" else withContext(Dispatchers.IO) {
            val bytes = try { Base64.decode(encrypted, Base64.NO_WRAP) } catch (_: IllegalArgumentException) {
                throw ProviderKeyUnreadable(provider)
            }
            if (bytes.size < 28) throw ProviderKeyUnreadable(provider)
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
                cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
            } catch (_: GeneralSecurityException) {
                throw ProviderKeyUnreadable(provider)
            }
        }
        return provider to clear
    }
    suspend fun saveProvider(provider: Provider, apiKey: String) {
        val valid = provider.validated(); require(apiKey.isNotBlank()) { "API key wajib diisi" }
        val encrypted = withContext(Dispatchers.IO) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key())
            Base64.encodeToString(cipher.iv + cipher.doFinal(apiKey.toByteArray()), Base64.NO_WRAP)
        }
        context.settings.edit {
            val retained = valid.withLegacyModel(it[model].orEmpty())
            it[base] = retained.baseUrl; it[model] = retained.model; it[secret] = encrypted
        }
    }
    override suspend fun read(): RootStatus? = context.settings.data.first()[rootLatch]?.let { value ->
        runCatching { RootStatus.valueOf(value) }.getOrNull()?.takeIf { it in setOf(RootStatus.DENIED, RootStatus.TIMED_OUT) }
    }
    override suspend fun write(status: RootStatus?) {
        context.settings.edit { preferences ->
            if (status == null) preferences.remove(rootLatch) else preferences[rootLatch] = status.name
        }
    }
    suspend fun save(session: ChatSession) { commit(session) }
    suspend fun commit(session: ChatSession, truncateAt: Int? = null, tools: List<NativeTool> = emptyList(),
        preserveToolsFor: NativeToolTurn? = null): ChatSession = withContext(Dispatchers.IO) { sessions.save(session, truncateAt, tools, preserveToolsFor) }
    suspend fun loadSession(id: String, before: Int? = null): ChatSession? = withContext(Dispatchers.IO) { sessions.load(id, before) }
    suspend fun messageAt(id: String, index: Int): Message? = withContext(Dispatchers.IO) { sessions.messageAt(id, index) }
    suspend fun toolCounts(id: String) = withContext(Dispatchers.IO) { sessions.toolCounts(id) }
    suspend fun toolSummary(id: String, thread: String, turn: String) = withContext(Dispatchers.IO) { sessions.toolSummary(id, thread, turn) }
    suspend fun toolPage(id: String, thread: String, turn: String, before: Int?) = withContext(Dispatchers.IO) { sessions.toolPage(id, thread, turn, before) }
    suspend fun tool(id: String, thread: String, turn: String, item: String) = withContext(Dispatchers.IO) { sessions.tool(id, thread, turn, item) }
    suspend fun history(): List<ChatSession> = withContext(Dispatchers.IO) { sessions.history() }
    suspend fun deleteSession(id: String) { withContext(Dispatchers.IO) { sessions.delete(id) } }
    suspend fun snapshotReferences(): Set<String> = withContext(Dispatchers.IO) { sessions.snapshotReferences() }
}
