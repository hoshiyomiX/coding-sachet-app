package app.codingsachet.core

import kotlinx.coroutines.*

class ProcessTransport(private val process: Process) : LineTransport {
    private val writer = process.outputStream.bufferedWriter()
    override suspend fun send(line: String) = withContext(Dispatchers.IO) { writer.write(line); writer.newLine(); writer.flush() }
    override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        // Kill before closing a writer that another blocked send may own.
        process.destroy()
        if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
        }
        runCatching { writer.close() }
        Unit
    }
}
