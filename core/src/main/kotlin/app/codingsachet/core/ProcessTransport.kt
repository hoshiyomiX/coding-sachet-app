package app.codingsachet.core

import kotlinx.coroutines.*

class ProcessTransport(private val process: Process, private val terminate: (Process) -> Unit = { it.destroyForcibly() }) : LineTransport {
    private val writer = process.outputStream.bufferedWriter()
    override suspend fun send(line: String) = withContext(Dispatchers.IO) { writer.write(line); writer.newLine(); writer.flush() }
    override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        var terminated = false
        try {
            // Kill before closing a writer that another blocked send may own.
            terminate(process)
            if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly()
                check(process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) { "Runtime process did not stop" }
            }
            terminated = true
        } finally {
            // A failed supervisor may leave descendants holding stdin. Closing the
            // buffered writer then waits forever for a concurrent blocked send.
            if (terminated) runCatching { writer.close() }
        }
        Unit
    }
}
