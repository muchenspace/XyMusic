package com.xymusic.app.app.session

import com.xymusic.app.core.common.IoDispatcher
import com.xymusic.app.core.network.ServerRuntimeCoordinator
import com.xymusic.app.core.session.SessionMutationCoordinator
import com.xymusic.app.domain.server.ServerSwitchTransaction
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class RuntimeSwitchTransaction
@Inject
constructor(
    private val runtime: ServerRuntimeCoordinator,
    private val mutations: SessionMutationCoordinator,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ServerSwitchTransaction {
    override suspend fun run(change: suspend () -> Unit) = mutations.mutate {
        val generation = runtime.beginSwitch()
        try {
            withContext(NonCancellable + ioDispatcher) { change() }
        } finally {
            runtime.finishSwitch(generation)
        }
    }
}
