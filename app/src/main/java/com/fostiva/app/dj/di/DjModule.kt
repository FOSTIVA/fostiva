package com.fostiva.app.dj.di

import android.content.Context
import com.fostiva.app.dj.data.DjDatabase
import com.fostiva.app.dj.data.dao.DjClusterDao
import com.fostiva.app.dj.data.dao.DjEpisodeDao
import com.fostiva.app.dj.data.dao.DjEventDao
import com.fostiva.app.dj.data.dao.DjKnnEdgeDao
import com.fostiva.app.dj.data.dao.DjPersonalizationDao
import com.fostiva.app.dj.data.dao.DjSongFeaturesDao
import com.fostiva.app.dj.data.dao.DjTransitionOutcomeDao
import com.fostiva.app.dj.data.dao.DjUserSequenceDao
import com.fostiva.app.dj.data.dao.DjWorldModelStateDao
import com.fostiva.app.dj.data.dao.ListeningSessionDao
import com.fostiva.app.dj.data.dao.NormalizedArtistDao
import com.fostiva.app.dj.data.dao.NormalizedGenreDao
import com.fostiva.app.dj.data.dao.StatsAggregateDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : module Hilt DÉDIÉ, isolé de [com.fostiva.app.di.DatabaseModule]
 * (qui reste inchangé) — voir PLAN_DJ_AI_Fostiva.md §0/§2. Fournit uniquement la base
 * FostivaDjDatabase et ses DAO ; tous les autres composants du module dj/ utilisent
 * @Inject constructor directement (pas besoin de @Provides supplémentaires).
 */
@Module
@InstallIn(SingletonComponent::class)
object DjModule {

    @Provides
    @Singleton
    fun provideDjDatabase(@ApplicationContext context: Context): DjDatabase =
        DjDatabase.getInstance(context)

    @Provides fun provideDjSongFeaturesDao(db: DjDatabase): DjSongFeaturesDao = db.songFeaturesDao()
    @Provides fun provideDjClusterDao(db: DjDatabase): DjClusterDao = db.clusterDao()
    @Provides fun provideDjKnnEdgeDao(db: DjDatabase): DjKnnEdgeDao = db.knnEdgeDao()
    @Provides fun provideDjEventDao(db: DjDatabase): DjEventDao = db.eventDao()
    @Provides fun provideDjTransitionOutcomeDao(db: DjDatabase): DjTransitionOutcomeDao = db.transitionOutcomeDao()
    @Provides fun provideDjUserSequenceDao(db: DjDatabase): DjUserSequenceDao = db.userSequenceDao()
    @Provides fun provideDjEpisodeDao(db: DjDatabase): DjEpisodeDao = db.episodeDao()
    @Provides fun provideDjWorldModelStateDao(db: DjDatabase): DjWorldModelStateDao = db.worldModelStateDao()
    @Provides fun provideDjPersonalizationDao(db: DjDatabase): DjPersonalizationDao = db.personalizationDao()

    // ── Page Statistiques ────────────────────────────────────────────
    @Provides fun provideListeningSessionDao(db: DjDatabase): ListeningSessionDao = db.listeningSessionDao()
    @Provides fun provideNormalizedArtistDao(db: DjDatabase): NormalizedArtistDao = db.normalizedArtistDao()
    @Provides fun provideNormalizedGenreDao(db: DjDatabase): NormalizedGenreDao = db.normalizedGenreDao()
    @Provides fun provideStatsAggregateDao(db: DjDatabase): StatsAggregateDao = db.statsAggregateDao()
}