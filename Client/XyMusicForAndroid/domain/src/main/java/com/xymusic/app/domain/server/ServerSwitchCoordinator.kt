package com.xymusic.app.domain.server

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun interface ServerDataCleaner {
    suspend fun clearAllServerData()
}

/** Executes the change while requests and session mutations are suspended. */
fun interface ServerSwitchTransaction {
    suspend fun run(change: suspend () -> Unit)
}

class ServerSwitchCoordinator(
    private val serverConfigRepository: ServerConfigRepository,
    private val transaction: ServerSwitchTransaction,
    private val serverCacheCleaner: ServerDataCleaner,
) {
    private val switchMutex = Mutex()
    private val mutableState = MutableStateFlow<ServerSwitchState>(ServerSwitchState.Idle)
    private var attemptId = 0L

    val state: StateFlow<ServerSwitchState> = mutableState.asStateFlow()

    suspend fun switchTo(endpoint: ServerEndpoint) = switchMutex.withLock {
        serverConfigRepository.load()
        val previousEndpoint = serverConfigRepository.currentEndpoint()
        if (previousEndpoint == endpoint) {
            mutableState.value = ServerSwitchState.Idle
            return@withLock
        }

        val currentAttempt = ++attemptId
        mutableState.value = ServerSwitchState.Switching(endpoint)
        try {
            transaction.run {
                if (previousEndpoint != null) serverCacheCleaner.clearAllServerData()
                serverConfigRepository.update(endpoint)
            }
            mutableState.value = ServerSwitchState.Idle
        } catch (failure: CancellationException) {
            mutableState.value = ServerSwitchState.Failed(currentAttempt)
            throw failure
        } catch (_: Exception) {
            mutableState.value = ServerSwitchState.Failed(currentAttempt)
        }
    }
}

sealed interface ServerSwitchState {
    data object Idle : ServerSwitchState

    data class Switching(val endpoint: ServerEndpoint) : ServerSwitchState

    data class Failed(val attemptId: Long) : ServerSwitchState
}
