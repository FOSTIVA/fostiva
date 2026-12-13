package com.fostiva.app.di

import android.content.Context
import com.fostiva.app.util.ArtworkExtractor
import com.fostiva.app.util.ArtworkFallbackGenerator
import dagger.Module
import dagger.hilt.InstallIn
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Fostiva — Module Hilt : Couche Audio + Utilitaires
 *
 * Les classes annotées @Inject constructor (QueueManager, EqualizerController,
 * MediaServiceConnection, LibraryScanner, etc.) sont injectées automatiquement
 * par Hilt sans déclaration explicite ici.
 *
 * Ce module fournit uniquement les dépendances qui nécessitent
 * une factory non-triviale.
 */
@Module
@InstallIn(SingletonComponent::class)
object AudioModule {

    @Provides
    @Singleton
    fun provideArtworkExtractor(
        @ApplicationContext context: Context,
    ): ArtworkExtractor = ArtworkExtractor(context)

    @Provides
    @Singleton
    fun provideArtworkFallbackGenerator(
        @ApplicationContext context: Context,
    ): ArtworkFallbackGenerator = ArtworkFallbackGenerator(context)
}
