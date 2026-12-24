package com.xymusic.app.core.session

fun interface SessionIdentityProvider {
    fun activeIdentity(): ActiveSessionIdentity?
}

data class ActiveSessionIdentity(
    val userId: String,
    val sessionId: String,
    val serverGeneration: com.xymusic.app.core.network.ServerGeneration,
)
