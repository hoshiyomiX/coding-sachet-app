package app.codingsachet.core

import kotlinx.serialization.json.*

enum class ServerConnectionFailure { Network, Authentication, Http, Stream }
enum class ConnectionIndicatorState { Unknown, Connecting, Connected, Streaming, Failed }
fun nativeServerFailure(error: JsonObject): ServerConnectionFailure? {
    val info = error["codexErrorInfo"]
    val name = (info as? JsonPrimitive)?.contentOrNull ?: (info as? JsonObject)?.keys?.singleOrNull()
    return when (name) {
        "unauthorized" -> ServerConnectionFailure.Authentication
        "httpConnectionFailed" -> ServerConnectionFailure.Network
        "responseStreamConnectionFailed", "responseStreamDisconnected" -> ServerConnectionFailure.Stream
        "responseTooManyFailedAttempts" -> {
            val status = ((info as? JsonObject)?.get(name) as? JsonObject)?.get("httpStatusCode") as? JsonPrimitive
            if (status?.intOrNull in 400..599) ServerConnectionFailure.Http else null
        }
        else -> if ((error["code"] as? JsonPrimitive)?.intOrNull in setOf(401, 403)) ServerConnectionFailure.Authentication else null
    }
}

fun connectionIndicator(state: AppState): ConnectionIndicatorState = when {
    state.serverConnectionFailure != null -> ConnectionIndicatorState.Failed
    state.providerLink == LinkState.STREAMING && state.busy && state.turnProgress.phase != TurnPhase.Idle -> ConnectionIndicatorState.Streaming
    state.providerLink in setOf(LinkState.CONNECTED, LinkState.STREAMING) -> ConnectionIndicatorState.Connected
    state.providerLink == LinkState.CHECKING -> ConnectionIndicatorState.Connecting
    else -> ConnectionIndicatorState.Unknown
}
