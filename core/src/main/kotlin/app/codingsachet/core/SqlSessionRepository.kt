package app.codingsachet.core

import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Metadata and supplied transcript rows are committed together; unshown rows are never replayed. */
class SqlSessionRepository(private val db: SqlDriver) {
    private val json = Json { ignoreUnknownKeys = true }
    init {
        check(db.query("PRAGMA user_version").single()[0]!!.toInt() in 0..1) { "Versi database riwayat belum didukung" }
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("CREATE TABLE IF NOT EXISTS sessions(id TEXT PRIMARY KEY,metadata TEXT NOT NULL,revision INTEGER NOT NULL,count INTEGER NOT NULL,bytes INTEGER NOT NULL,activity INTEGER NOT NULL)")
        db.execute("CREATE TABLE IF NOT EXISTS messages(session TEXT NOT NULL,position INTEGER NOT NULL,local_id TEXT NOT NULL,data TEXT NOT NULL,bytes INTEGER NOT NULL,PRIMARY KEY(session,position),UNIQUE(session,local_id),FOREIGN KEY(session) REFERENCES sessions(id) ON DELETE CASCADE)")
        db.execute("CREATE TABLE IF NOT EXISTS migrated(id TEXT PRIMARY KEY)")
        db.execute("PRAGMA user_version=1")
    }
    private fun id(value: String) { require(value.matches(Regex("[a-zA-Z0-9-]{1,100}"))) { "ID sesi tidak valid" } }
    private fun metadata(id: String) = db.query("SELECT metadata,revision,count,bytes FROM sessions WHERE id=?", listOf(id)).singleOrNull()
    private fun decode(text: String) = json.decodeFromString<ChatSession>(text)

    @Synchronized fun history(): List<ChatSession> = db.query("SELECT metadata FROM sessions ORDER BY activity DESC,id").map { decode(it[0]!!) }
    @Synchronized fun load(id: String, before: Int? = null): ChatSession? {
        id(id)
        val meta = metadata(id) ?: return null
        val session = decode(meta[0]!!)
        val end = (before ?: session.totalMessages).coerceIn(0, session.totalMessages)
        val candidates = db.query("SELECT position,bytes FROM messages WHERE session=? AND position<? ORDER BY position DESC LIMIT 50", listOf(id, end.toString()))
        var used = 0L
        val positions = candidates.takeWhile { row ->
            val size = row[1]!!.toLong()
            if (used > 0 && used + size > WINDOW_BYTES) false else { used += size; true }
        }
        val start = positions.lastOrNull()?.first()?.toInt() ?: end
        val messages = db.query("SELECT data FROM messages WHERE session=? AND position>=? AND position<? ORDER BY position", listOf(id, start.toString(), end.toString()))
            .map { json.decodeFromString<Message>(it[0]!!) }
        return session.copy(messages = messages, messageOffset = start)
    }
    @Synchronized fun messageAt(id: String, index: Int): Message? {
        id(id)
        return db.query("SELECT data FROM messages WHERE session=? AND position=?", listOf(id, index.toString())).singleOrNull()
            ?.let { json.decodeFromString<Message>(it[0]!!) }
    }
    @Synchronized fun save(session: ChatSession, truncateAt: Int? = null): ChatSession = db.transaction {
        saveRows(session, truncateAt)
    }
    private fun saveRows(session: ChatSession, truncateAt: Int?): ChatSession {
        id(session.id)
        require(session.messageOffset >= 0)
        val old = metadata(session.id)
        val previous = old?.let { decode(it[0]!!) }
        check(session.storageRevision == (old?.get(1)?.toLong() ?: 0L)) { "Riwayat berubah; muat ulang chat sebelum menyimpan" }
        if (old == null) require(db.query("SELECT count(*) FROM sessions").single()[0]!!.toInt() < 100) { "Batas 100 sesi tercapai" }
        val oldCount = old?.get(2)?.toInt() ?: 0
        require(session.messageOffset <= oldCount) { "Halaman transcript tidak berurutan" }
        val end = session.messageOffset + session.messages.size
        require(truncateAt == null || truncateAt in 0..oldCount && session.messageOffset <= truncateAt && end >= truncateAt) { "Batas revert tidak valid" }
        val count = if (truncateAt == null) maxOf(oldCount, end) else maxOf(truncateAt, end)
        val messages = session.messages.mapIndexed { index, message ->
            message.copy(localId = message.localId.ifEmpty {
                UUID.randomUUID().toString()
            })
        }
        val preview = previous?.preview?.takeIf { it.isNotEmpty() } ?: session.preview.ifEmpty {
            if (session.messageOffset == 0) messages.firstOrNull { it.role == "user" }?.text?.lineSequence()?.firstOrNull()?.take(100).orEmpty() else ""
        }
        val saved = session.copy(messages = messages, totalMessages = count, storageRevision = session.storageRevision + 1, preview = preview)
        val meta = json.encodeToString(saved.copy(messages = emptyList(), messageOffset = 0))
        require(meta.toByteArray().size <= 1024 * 1024) { "Metadata sesi melebihi 1 MiB" }
        // Insert parent first; every subsequent failure rolls the whole transaction back.
        if (old == null) db.execute("INSERT INTO sessions(id,metadata,revision,count,bytes,activity) VALUES(?,?,?,?,?,?)",
            listOf(session.id, meta, saved.storageRevision.toString(), count.toString(), "0", session.lastActivityAt.toString()))
        else db.execute("UPDATE sessions SET metadata=?,revision=?,count=?,activity=? WHERE id=?",
            listOf(meta, saved.storageRevision.toString(), count.toString(), session.lastActivityAt.toString(), session.id))
        if (truncateAt != null) db.execute("DELETE FROM messages WHERE session=? AND position>=?", listOf(session.id, truncateAt.toString()))
        val oldRows = db.query("SELECT position,data FROM messages WHERE session=? AND position>=? AND position<?", listOf(session.id, session.messageOffset.toString(), end.toString())).associate { it[0]!!.toInt() to it[1]!! }
        messages.forEachIndexed { index, message ->
            val position = session.messageOffset + index
            val data = json.encodeToString(message)
            require(data.toByteArray().size <= SessionCodec.MAX_BYTES) { "Pesan melebihi 8 MiB" }
            if (oldRows[position] != data) db.execute("INSERT OR REPLACE INTO messages(session,position,local_id,data,bytes) VALUES(?,?,?,?,?)",
                listOf(session.id, position.toString(), message.localId, data, data.toByteArray().size.toString()))
        }
        val bytes = db.query("SELECT coalesce(sum(bytes),0) FROM messages WHERE session=?", listOf(session.id)).single()[0]!!.toLong() + meta.toByteArray().size
        require(bytes <= MAX_SESSION_BYTES) { "Riwayat lokal mencapai 256 MiB; ekspor atau buat chat baru" }
        db.execute("UPDATE sessions SET bytes=? WHERE id=?", listOf(bytes.toString(), session.id))
        return saved
    }
    @Synchronized fun delete(id: String) = db.transaction {
        id(id); db.execute("DELETE FROM sessions WHERE id=?", listOf(id))
    }
    @Synchronized fun snapshotReferences(): Set<String> = history().mapNotNull { it.snapshot }.toSet()
    @Synchronized fun migrate(legacy: SessionStore) {
        legacy.migrateEach { session -> db.transaction {
            if (db.query("SELECT id FROM migrated WHERE id=?", listOf(session.id)).isEmpty()) {
                check(metadata(session.id) == null) { "Sesi migrasi bertabrakan: ${session.id}" }
                saveRows(session, null)
                db.execute("INSERT INTO migrated(id) VALUES(?)", listOf(session.id))
            }
        } }
    }
    companion object {
        const val WINDOW_BYTES = 4 * 1024 * 1024
        const val MAX_SESSION_BYTES = 256L * 1024 * 1024
    }
}
