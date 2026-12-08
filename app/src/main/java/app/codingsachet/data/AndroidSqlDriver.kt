package app.codingsachet.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.codingsachet.core.SqlDriver

/** SQLiteDatabase owns transaction connection affinity; all repository entry points serialize access. */
class AndroidSqlDriver(context: Context) : SqlDriver {
    private val database = context.getDatabasePath("chat-history.db").let { file ->
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        SQLiteDatabase.openDatabase(file.path, null,
            SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)
    }
    override fun execute(sql: String, args: List<String?>) {
        if (args.isEmpty()) database.execSQL(sql) else database.execSQL(sql, args.toTypedArray())
    }
    override fun query(sql: String, args: List<String?>): List<List<String?>> =
        database.rawQuery(sql, args.map { requireNotNull(it) }.toTypedArray()).use { cursor ->
            buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).map { if (cursor.isNull(it)) null else cursor.getString(it) }) }
        }
    override fun <T> transaction(block: () -> T): T {
        database.beginTransaction()
        try { return block().also { database.setTransactionSuccessful() } }
        finally { database.endTransaction() }
    }
}
