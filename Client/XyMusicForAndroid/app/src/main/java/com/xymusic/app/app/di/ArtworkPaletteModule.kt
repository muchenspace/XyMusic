package com.xymusic.app.app.di

import android.content.Context
import com.xymusic.app.core.data.media.CoilArtworkPaletteExtractor
import com.xymusic.app.domain.artwork.ArtworkPaletteExtractor
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
object ArtworkPaletteModule {
    @Provides
    fun provideArtworkPaletteExtractor(@ApplicationContext context: Context): ArtworkPaletteExtractor =
        CoilArtworkPaletteExtractor(context)
}
