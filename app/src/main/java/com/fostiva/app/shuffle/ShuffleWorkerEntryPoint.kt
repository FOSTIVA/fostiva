package com.fostiva.app.shuffle

import com.fostiva.app.data.repository.SongFeaturesRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Fostiva — même correctif que DjWorkerEntryPoint (voir discussion) : ShuffleAnalysisWorker
 * avait exactement le même bug (NoSuchMethodException) que DjDeepAnalysisWorker avec
 * @HiltWorker/@AssistedInject. Même solution : constructeur standard + résolution
 * manuelle des dépendances via ce point d'entrée.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ShuffleWorkerEntryPoint {
    fun songRepository(): SongRepository
    fun audioFeatureExtractor(): AudioFeatureExtractor
    fun smartShuffleEngine(): SmartShuffleEngine
    fun songFeaturesRepository(): SongFeaturesRepository
    fun djLogger(): DjLogger
}