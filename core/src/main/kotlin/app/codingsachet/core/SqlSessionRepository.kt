package app.codingsachet.core

import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Metadata and supplied transcript rows are committed together; unshown rows are never replayed. */
class SqlSessionRepository(private val db: SqlDriver) {
    private val json = Json { ignoreUnknownKeys = true }
    init {
        check(db.query("PRAGMA user_version").single()[0]!!.toInt() in 0..2) { "Versi database riwayat belum didukung" }
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("CREATE TABLE IF NOT EXISTS sessions(id TEXT PRIMARY KEY,metadata TEXT NOT NULL,revision INTEGER NOT NULL,count INTEGER NOT NULL,bytes INTEGER NOT NULL,activity INTEGER NOT NULL)")
        db.execute("CREATE TABLE IF NOT EXISTS messages(session TEXT NOT NULL,position INTEGER NOT NULL,local_id TEXT NOT NULL,data TEXT NOT NULL,bytes INTEGER NOT NULL,PRIMARY KEY(session,position),UNIQUE(session,local_id),FOREIGN KEY(session) REFERENCES sessions(id) ON DELETE CASCADE)")
        db.execute("CREATE TABLE IF NOT EXISTS migrated(id TEXT PRIMARY KEY)")
        db.execute("CREATE TABLE IF NOT EXISTS tools(seq INTEGER PRIMARY KEY AUTOINCREMENT,session TEXT NOT NULL,thread_id TEXT NOT NULL,turn_id TEXT NOT NULL,item_id TEXT NOT NULL,position INTEGER NOT NULL,status TEXT NOT NULL,data TEXT NOT NULL,bytes INTEGER NOT NULL,UNIQUE(session,thread_id,turn_id,item_id),FOREIGN KEY(session) REFERENCES sessions(id) ON DELETE CASCADE)")
        db.execute("CREATE INDEX IF NOT EXISTS tools_turn ON tools(session,thread_id,turn_id,seq)")
        db.execute("PRAGMA user_version=2")
    }
    private fun id(value: String) { require(value.matches(Regex("[a-zA-Z0-9-]{1,100}"))) { "ID sesi tidak valid" } }
    private fun metadata(id: String) = db.query("SELECT metadata,revision,count,bytes FROM sessions WHERE id=?", listOf(id)).singleOrNull()
    private fun decode(text: String) = json.decodeFromString<ChatSession>(text)

    @Synchronized fun history(): List<ChatSession> = db.query("SELECT id FROM sessions ORDER BY activity DESC,id")
        .mapNotNull { metadata(it[0]!!)?.firstOrNull()?.let(::decode) }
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
        val messages = (start until end).mapNotNull { messageAt(id, it) }
        return session.copy(messages = messages, messageOffset = start)
    }
    @Synchronized fun messageAt(id: String, index: Int): Message? {
        id(id)
        return messageText(id, index)?.let { json.decodeFromString<Message>(it) }
    }
    @Synchronized fun save(session: ChatSession, truncateAt: Int? = null, tools: List<NativeTool> = emptyList(),
        preserveToolsFor: NativeToolTurn? = null): ChatSession = db.transaction {
        saveRows(session, truncateAt, preserveToolsFor).also { if (tools.isNotEmpty()) writeTools(session.id, tools) }
    }
    private fun saveRows(session: ChatSession, truncateAt: Int?, preserveToolsFor: NativeToolTurn? = null): ChatSession {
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
        if (preserveToolsFor != null) require(truncateAt != null && session.threadId == preserveToolsFor.threadId &&
            session.messages.drop(truncateAt - session.messageOffset).any {
                it.nativeThreadId == preserveToolsFor.threadId && it.nativeTurnId == preserveToolsFor.turnId
            }) { "Turn tool yang dipertahankan tidak cocok dengan transcript pemulihan" }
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
        if (truncateAt != null) {
            db.execute("DELETE FROM messages WHERE session=? AND position>=?", listOf(session.id, truncateAt.toString()))
            if (preserveToolsFor == null) db.execute("DELETE FROM tools WHERE session=? AND position>=?", listOf(session.id, truncateAt.toString()))
            else db.execute("DELETE FROM tools WHERE session=? AND position>=? AND NOT(thread_id=? AND turn_id=? AND position<?)",
                listOf(session.id, truncateAt.toString(), preserveToolsFor.threadId, preserveToolsFor.turnId, end.toString()))
        }
        val oldRows = (session.messageOffset until end).associateWith { messageText(session.id, it) }
        messages.forEachIndexed { index, message ->
            val position = session.messageOffset + index
            val data = json.encodeToString(message)
            require(data.toByteArray().size <= SessionCodec.MAX_BYTES) { "Pesan melebihi 8 MiB" }
            if (oldRows[position] != data) db.execute("INSERT OR REPLACE INTO messages(session,position,local_id,data,bytes) VALUES(?,?,?,?,?)",
                listOf(session.id, position.toString(), message.localId, data, data.toByteArray().size.toString()))
        }
        updateBudget(session.id, meta.toByteArray().size)
        return saved
    }
    private fun updateBudget(id: String, metadataBytes: Int = metadata(id)!![0]!!.toByteArray().size) {
        val bytes = db.query("SELECT coalesce(sum(bytes),0) FROM messages WHERE session=?", listOf(id)).single()[0]!!.toLong() +
            db.query("SELECT coalesce(sum(bytes),0) FROM tools WHERE session=?", listOf(id)).single()[0]!!.toLong() + metadataBytes
        require(bytes <= MAX_SESSION_BYTES) { "Riwayat lokal mencapai 256 MiB; ekspor atau buat chat baru" }
        db.execute("UPDATE sessions SET bytes=? WHERE id=?", listOf(bytes.toString(), id))
    }
    private fun messageText(id: String, index: Int): String? {
        val length = db.query("SELECT length(data) FROM messages WHERE session=? AND position=?", listOf(id, index.toString()))
            .singleOrNull()?.firstOrNull()?.toIntOrNull() ?: return null
        check(length in 1..SessionCodec.MAX_BYTES) { "Ukuran rekaman pesan tidak valid" }
        return buildString {
            var offset = 1
            while (offset <= length) {
                val chunk = db.query("SELECT substr(data,?,?) FROM messages WHERE session=? AND position=?",
                    listOf(offset.toString(), MESSAGE_CHUNK_CHARS.toString(), id, index.toString())).singleOrNull()?.firstOrNull()
                    ?: error("Rekaman pesan tidak lengkap")
                check(chunk.isNotEmpty()) { "Rekaman pesan tidak lengkap" }
                append(chunk)
                // SQLite substr/length count Unicode code points, rather than UTF-16 units.
                offset += MESSAGE_CHUNK_CHARS
            }
        }
    }
    @Synchronized fun saveTools(id: String, tools: List<NativeTool>) = db.transaction { writeTools(id, tools) }
    private fun writeTools(id: String, tools: List<NativeTool>) {
        val count = metadata(id)?.get(2)?.toInt() ?: error("Chat tidak tersedia")
        tools.forEach { tool ->
            require(tool.threadId.isNotBlank() && tool.turnId.isNotBlank() && tool.id.isNotBlank() && tool.messagePosition in 0 until count) { "Identitas aktivitas native tidak lengkap" }
            val data = json.encodeToString(tool.copy(pendingOutput = ""))
            require(data.toByteArray().size <= 128 * 1024) { "Aktivitas tool terlalu besar" }
            val key = listOf(id, tool.threadId, tool.turnId, tool.id)
            val old = db.query("SELECT seq,data FROM tools WHERE session=? AND thread_id=? AND turn_id=? AND item_id=?", key).singleOrNull()
            if (old == null) db.execute("INSERT INTO tools(session,thread_id,turn_id,item_id,position,status,data,bytes) VALUES(?,?,?,?,?,?,?,?)",
                key + listOf(tool.messagePosition.toString(), tool.status, data, data.toByteArray().size.toString()))
            else if (old[1] != data) db.execute("UPDATE tools SET position=?,status=?,data=?,bytes=? WHERE seq=?",
                listOf(tool.messagePosition.toString(), tool.status, data, data.toByteArray().size.toString(), old[0]))
        }
        updateBudget(id)
    }
    @Synchronized fun toolCounts(id: String, thread: String? = null): Map<String, Int> =
        db.query("SELECT turn_id,count(*) FROM tools WHERE session=?" + (if (thread == null) "" else " AND thread_id=?") + " GROUP BY turn_id",
            listOfNotNull(id, thread)).associate { it[0]!! to it[1]!!.toInt() }
    @Synchronized fun tool(id: String, thread: String, turn: String, item: String): NativeTool? =
        db.query("SELECT data FROM tools WHERE session=? AND thread_id=? AND turn_id=? AND item_id=?", listOf(id, thread, turn, item)).singleOrNull()?.let { json.decodeFromString<NativeTool>(it[0]!!) }
    @Synchronized fun toolSummary(id: String, thread: String, turn: String): ToolSummary {
        val key = listOf(id, thread, turn)
        val counts = db.query("SELECT status,count(*) FROM tools WHERE session=? AND thread_id=? AND turn_id=? GROUP BY status", key)
        var summary = ToolSummary()
        counts.forEach { row -> val count = row[1]!!.toInt(); summary = when (row[0]) {
            "completed" -> summary.copy(completed = summary.completed + count)
            "failed", "declined", "cancelled", "interrupted" -> summary.copy(failed = summary.failed + count)
            else -> summary.copy(running = summary.running + count)
        } }
        return summary
    }
    @Synchronized fun toolPage(id: String, thread: String, turn: String, before: Int? = null): ToolPage {
        val key = listOf(id, thread, turn)
        val summary = toolSummary(id, thread, turn)
        val rows = db.query("SELECT seq FROM tools WHERE session=? AND thread_id=? AND turn_id=? AND seq<? ORDER BY seq DESC LIMIT 50", key + (before ?: Int.MAX_VALUE).toString())
        val oldest = rows.lastOrNull()?.get(0)?.toInt()
        val more = oldest?.takeIf { db.query("SELECT seq FROM tools WHERE session=? AND thread_id=? AND turn_id=? AND seq<? LIMIT 1", key + it.toString()).isNotEmpty() }
        val items = rows.asReversed().mapNotNull { row -> db.query("SELECT data FROM tools WHERE seq=?", listOf(row[0])).singleOrNull()?.firstOrNull()
            ?.let { json.decodeFromString<NativeTool>(it) } }
        return ToolPage(items, summary, more)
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
        private const val MESSAGE_CHUNK_CHARS = 100_000
    }
}
