package app.codingsachet.core

fun chatTitle(session: ChatSession): String = session.title?.takeIf { it.isNotBlank() }
    ?: session.messages.firstOrNull { it.role == "user" }?.text?.lineSequence()?.firstOrNull()?.take(100)?.takeIf { it.isNotBlank() }
    ?: "Chat baru"

fun orderedHistory(history: List<ChatSession>, archived: Boolean = false): List<ChatSession> = history
    .filter { it.archived == archived }
    .sortedWith(compareByDescending<ChatSession> { it.pinned }.thenByDescending { it.lastActivityAt }.thenBy { it.id })

val ChatSession.requiresHistoryRecovery: Boolean get() = pendingRevert != null || pendingResend != null

fun editUnavailableReason(session: ChatSession, index: Int): String? {
    val message = session.messages.getOrNull(index) ?: return "Pesan tidak tersedia"
    return when {
        session.requiresHistoryRecovery -> "Pulihkan riwayat native terlebih dahulu"
        session.archived -> "Pulihkan chat dari arsip terlebih dahulu"
        message.role != "user" -> "Hanya prompt pengguna yang dapat diedit"
        message.partial || !message.turnCompleted -> "Turn belum selesai dan terverifikasi"
        session.threadId == null || message.nativeThreadId != session.threadId || message.nativeTurnId.isNullOrBlank() -> "ID turn native tidak tersedia untuk pesan ini"
        else -> null
    }
}

fun sendUnavailableReason(session: ChatSession?, busy: Boolean): String? = when {
    busy -> "Tunggu task selesai"
    session == null -> "Buat proyek atau buka chat dahulu"
    session.requiresHistoryRecovery -> "Pulihkan riwayat native sebelum mengirim"
    session.archived -> "Pulihkan chat dari arsip sebelum mengirim"
    else -> null
}

fun nativeActionUnavailableReason(session: ChatSession, method: String, methods: Set<String>, busy: Boolean): String? = when {
    busy -> "Tunggu task selesai"
    session.requiresHistoryRecovery -> "Pulihkan riwayat native terlebih dahulu"
    session.threadId == null -> "Thread native tersedia setelah pesan pertama"
    method !in methods -> "Muat kemampuan native; aksi dinonaktifkan jika runtime tidak mendukung"
    else -> null
}

/** Same plain text the Markdown renderer displays, without fence labels or inline delimiters. */
fun displayedMessageText(text: String): String = markdownBlocks(text).joinToString("\n\n") {
    if (it.kind == "code") it.text else it.text.replace(Regex("`([^`]+)`"), "$1")
}

const val CLIPBOARD_MAX_BYTES = 128 * 1024
fun clipboardText(displayed: String): String? = displayed.takeIf {
    it.isNotEmpty() && it.toByteArray(Charsets.UTF_8).size <= CLIPBOARD_MAX_BYTES
}
