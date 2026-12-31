package com.xymusic.app.feature.settings.domain

import com.xymusic.app.feature.settings.domain.model.AvatarUploadCommand

/** An opaque reference to a selection whose contents are owned by the platform. */
@JvmInline
value class AvatarImageSource(val reference: String) {
    init {
        require(reference.isNotBlank())
    }
}

fun interface AvatarImageNormalizer {
    suspend fun normalize(source: AvatarImageSource): AvatarUploadCommand
}

sealed class AvatarImageException(message: String, cause: Throwable? = null) : Exception(message, cause)

class InvalidAvatarImageException(cause: Throwable? = null) :
    AvatarImageException("The selected file is not a supported image", cause)

class AvatarImageTooLargeException(cause: Throwable? = null) :
    AvatarImageException("The normalized avatar exceeds the upload limit", cause)
