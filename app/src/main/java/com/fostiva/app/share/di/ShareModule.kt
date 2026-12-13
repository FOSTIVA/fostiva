package com.fostiva.app.share.di

import com.fostiva.app.data.db.FostivaDatabase
import com.fostiva.app.share.data.ShareSongDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Fournit le DAO du partage (déclaré dans FostivaDatabase). Le reste du module s'injecte par @Inject constructor. */
@Module
@InstallIn(SingletonComponent::class)
object ShareModule {
    @Provides
    fun provideShareSongDao(db: FostivaDatabase): ShareSongDao = db.shareSongDao()
}