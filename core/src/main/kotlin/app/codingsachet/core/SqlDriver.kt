package app.codingsachet.core

/** Small shared SQL boundary: Android SQLiteDatabase in the app, real sqlite3 in JVM tests. */
interface SqlDriver {
    fun execute(sql: String, args: List<String?> = emptyList())
    fun query(sql: String, args: List<String?> = emptyList()): List<List<String?>>
    fun <T> transaction(block: () -> T): T {
        execute("BEGIN IMMEDIATE")
        try { return block().also { execute("COMMIT") } }
        catch (e: Throwable) { execute("ROLLBACK"); throw e }
    }
}
