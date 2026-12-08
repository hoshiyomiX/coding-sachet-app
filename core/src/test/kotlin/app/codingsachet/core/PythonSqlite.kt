package app.codingsachet.core

import java.io.File
import kotlinx.serialization.json.*

/** Real SQLite boundary on JVM/CI, where Android SQLiteDatabase is unavailable. */
class PythonSqlite(file: File) : SqlDriver, AutoCloseable {
    private val process = ProcessBuilder("python3", "-u", "-c", """
import sqlite3,json,sys
db=sqlite3.connect(sys.argv[1],isolation_level=None)
for line in sys.stdin:
 try:
  req=json.loads(line); cursor=db.execute(req['sql'],req['args'])
  rows=cursor.fetchall() if req['query'] else []
  print(json.dumps({'rows':rows}),flush=True)
 except Exception as error: print(json.dumps({'error':str(error)}),flush=True)
""".trimIndent(), file.absolutePath).start()
    private val input = process.inputStream.bufferedReader()
    private val output = process.outputStream.bufferedWriter()
    private fun request(sql: String, args: List<String?>, query: Boolean): List<List<String?>> {
        output.write(buildJsonObject {
            put("sql", sql); put("args", JsonArray(args.map { it?.let(::JsonPrimitive) ?: JsonNull })); put("query", query)
        }.toString()); output.newLine(); output.flush()
        val result = Json.parseToJsonElement(input.readLine() ?: error("SQLite test process exited")).jsonObject
        result["error"]?.let { error(it.jsonPrimitive.content) }
        return result.getValue("rows").jsonArray.map { row -> row.jsonArray.map { (it as? JsonPrimitive)?.contentOrNull } }
    }
    override fun execute(sql: String, args: List<String?>) { request(sql, args, false) }
    override fun query(sql: String, args: List<String?>) = request(sql, args, true)
    override fun close() { output.close(); process.waitFor(); input.close() }
}
