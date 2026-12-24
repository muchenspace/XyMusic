package com.xymusic.app.app.di

import com.xymusic.app.app.session.RuntimeSwitchTransaction
import com.xymusic.app.data.network.SharedPreferencesServerConfigRepository
import com.xymusic.app.domain.server.ServerConfigRepository
import com.xymusic.app.domain.server.ServerDataCleaner
import com.xymusic.app.domain.server.ServerSwitchCoordinator
import com.xymusic.app.domain.server.ServerSwitchTransaction
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ServerConfigModule {
    @Binds
    @Singleton
    abstract fun bindServerConfigRepository(
        implementation: SharedPreferencesServerConfigRepository,
    ): ServerConfigRepository

    @Binds
    abstract fun bindSwitchTransaction(implementation: RuntimeSwitchTransaction): ServerSwitchTransaction

    companion object {
        @Provides
        @Singleton
        fun provideServerSwitchCoordinator(
            repository: ServerConfigRepository,
            transaction: ServerSwitchTransaction,
            cleaner: Lazy<ServerDataCleaner>,
        ): ServerSwitchCoordinator = ServerSwitchCoordinator(
            repository,
            transaction,
            ServerDataCleaner { cleaner.get().clearAllServerData() },
        )
    }
}
