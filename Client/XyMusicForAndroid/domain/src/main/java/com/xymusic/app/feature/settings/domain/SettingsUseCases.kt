package com.xymusic.app.feature.settings.domain

import com.xymusic.app.feature.settings.domain.model.UpdateProfileCommand

class ProfileUseCases(
    private val repository: ProfileRepository,
    private val avatarImageNormalizer: AvatarImageNormalizer,
) {
    val profile = repository.profile

    suspend fun ensureLoaded() = repository.ensureLoaded()

    suspend fun refresh() = repository.refresh()

    suspend fun update(command: UpdateProfileCommand) = repository.update(command)

    suspend fun uploadAvatar(source: AvatarImageSource) =
        repository.uploadAvatar(avatarImageNormalizer.normalize(source))

    suspend fun logoutAllSessions() = repository.logoutAllSessions()
}
