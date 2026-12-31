package com.xymusic.app.feature.auth.domain

import com.xymusic.app.feature.auth.domain.model.LoginCommand
import com.xymusic.app.feature.auth.domain.model.RegisterCommand

fun interface SignOut {
    suspend fun logout(): AuthResult<Unit>
}

class AuthUseCases(private val repository: AuthRepository) : SignOut {
    suspend fun register(command: RegisterCommand) = repository.register(command)

    suspend fun login(command: LoginCommand) = repository.login(command)

    override suspend fun logout() = repository.logout()
}
