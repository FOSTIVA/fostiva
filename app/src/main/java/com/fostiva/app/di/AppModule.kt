package com.fostiva.app.di

import android.content.Context
import com.fostiva.app.data.prefs.UserPreferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

// ── Qualificateurs de dispatcher ──────────────────────────────────────────

/** Dispatcher pour les opérations I/O (DB, fichiers, réseau). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/** Dispatcher pour les calculs CPU intensifs (Smart Shuffle, analyse audio). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DefaultDispatcher

/** Dispatcher Main (UI). Rarement injecté mais disponible pour les ViewModels. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MainDispatcher

/** Scope applicatif (durée de vie = process). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/**
 * Fostiva — Module Hilt : Dépendances applicatives
 *
 * Fournit :
 *   - [CoroutineDispatcher] nommés (IO, Default, Main)
 *   - [CoroutineScope] applicatif (survit aux rotations d'écran)
 *   - [UserPreferences] (DataStore)
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    // ── Dispatchers ───────────────────────────────────────────────────

    @Provides
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @DefaultDispatcher
    fun provideDefaultDispatcher(): CoroutineDispatcher = Dispatchers.Default

    @Provides
    @MainDispatcher
    fun provideMainDispatcher(): CoroutineDispatcher = Dispatchers.Main.immediate

    // ── Scope applicatif ──────────────────────────────────────────────

    /**
     * Scope à durée de vie Process.
     * Utilisé par [FostivaMediaService], [LibraryScanner] et [SmartShuffleAnalyzer]
     * pour lancer des coroutines qui ne doivent pas être annulées au changement d'écran.
     *
     * SupervisorJob : une coroutine enfant qui échoue n'annule pas les autres.
     */
    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(
        @DefaultDispatcher dispatcher: CoroutineDispatcher,
    ): CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher)

    // ── Préférences ───────────────────────────────────────────────────

    @Provides
    @Singleton
    fun provideUserPreferences(
        @ApplicationContext context: Context,
    ): UserPreferences = UserPreferences(context)
}
