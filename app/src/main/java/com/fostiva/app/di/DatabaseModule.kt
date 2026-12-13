package com.fostiva.app.di

import android.content.Context
import com.fostiva.app.data.dao.PlayHistoryDao
import com.fostiva.app.data.dao.PlaylistDao
import com.fostiva.app.data.dao.SongDao
import com.fostiva.app.data.dao.SongFeaturesDao
import com.fostiva.app.data.db.FostivaDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Fostiva — Module Hilt : Base de données
 *
 * Fournit l'instance [FostivaDatabase] et tous les DAOs en tant que
 * singletons. Installé dans [SingletonComponent] — durée de vie = process.
 *
 * Les Repositories sont injectés directement via @Inject constructor
 * et n'ont pas besoin d'être déclarés ici.
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
    ): FostivaDatabase = FostivaDatabase.getInstance(context)

    @Provides
    @Singleton
    fun provideSongDao(db: FostivaDatabase): SongDao =
        db.songDao()

    @Provides
    @Singleton
    fun providePlaylistDao(db: FostivaDatabase): PlaylistDao =
        db.playlistDao()

    @Provides
    @Singleton
    fun provideSongFeaturesDao(db: FostivaDatabase): SongFeaturesDao =
        db.songFeaturesDao()

    @Provides
    @Singleton
    fun providePlayHistoryDao(db: FostivaDatabase): PlayHistoryDao =
        db.playHistoryDao()
}
