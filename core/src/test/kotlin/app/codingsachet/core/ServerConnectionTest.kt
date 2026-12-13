package app.codingsachet.core

import kotlinx.serialization.json.*
import kotlin.test.*

class ServerConnectionTest {
    @Test fun serverEvidenceIsStructuredAndIndependentOfLocalErrors() {
        fun error(info: String) = Json.parseToJsonElement("""{"codexErrorInfo":$info}""").jsonObject
        assertEquals(ServerConnectionFailure.Authentication, nativeServerFailure(error("\"unauthorized\"")))
        assertEquals(ServerConnectionFailure.Network, nativeServerFailure(error("{\"httpConnectionFailed\":{}}")))
        assertEquals(ServerConnectionFailure.Stream, nativeServerFailure(error("{\"responseStreamDisconnected\":{}}")))
        assertNull(nativeServerFailure(error("\"sandboxError\"")))
        assertNull(nativeServerFailure(error("{\"responseTooManyFailedAttempts\":{}}")))
        assertEquals(ServerConnectionFailure.Http, nativeServerFailure(error("{\"responseTooManyFailedAttempts\":{\"httpStatusCode\":503}}")))
        assertNull(nativeServerFailure(buildJsonObject { put("message", "HTTP 401 network error") }))
        assertNotEquals(ConnectionIndicatorState.Failed, connectionIndicator(AppState(error = "local error")))
        val streaming = AppState(busy = true, providerLink = LinkState.STREAMING, turnProgress = TurnProgress(TurnPhase.Answering))
        assertEquals(ConnectionIndicatorState.Streaming, connectionIndicator(streaming))
        assertEquals(ConnectionIndicatorState.Connected, connectionIndicator(streaming.copy(busy = false)))
        assertEquals(ConnectionIndicatorState.Failed, connectionIndicator(streaming.copy(serverConnectionFailure = ServerConnectionFailure.Network)))
    }
}
