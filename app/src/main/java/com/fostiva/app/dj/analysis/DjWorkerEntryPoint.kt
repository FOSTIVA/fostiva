package com.fostiva.app.dj.analysis

import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.SongFeaturesRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.data.repository.DjFeaturesRepository
import com.fostiva.app.dj.data.repository.DjGraphRepository
import com.fostiva.app.dj.index.ClusterBuilder
import com.fostiva.app.dj.index.KnnGraphBuilder
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.dj.util.DjProgressTracker
import com.fostiva.app.dj.util.DjReadinessNotifier
import com.fostiva.app.shuffle.AudioFeatureExtractor
import com.fostiva.app.shuffle.SmartShuffleEngine
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Fostiva — DJ IA v3 : point d'entree Hilt MANUEL pour DjDeepAnalysisWorker.
 *
 * CORRECTIF DEFINITIF (voir discussion) : plusieurs tentatives successives pour
 * faire fonctionner @HiltWorker/@AssistedInject avec WorkManager dans CE projet
 * ont echoue de facon identique (NoSuchMethodException), alors meme que le code
 * genere par Hilt (_HiltModule, _AssistedFactory) est verifie correct. Le
 * probleme se situe dans l'integration Hilt-WorkManager elle-meme (raison non
 * identifiee malgre plusieurs pistes de configuration testees), pas dans notre
 * code. On contourne cette mecanique fragile entierement : DjDeepAnalysisWorker
 * garde desormais un constructeur standard (Context, WorkerParameters) - celui
 * que WorkManager sait TOUJOURS construire par reflexion, sans avoir besoin de
 * Hilt du tout - et va chercher ses dependances manuellement via ce point
 * d'entree au moment de doWork(), avec EntryPointAccessors.fromApplication(...).
 * C'est un pattern officiel documente par Hilt pour ce cas de figure precis.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DjWorkerEntryPoint {
    fun songRepository(): SongRepository
    fun songFeaturesRepository(): SongFeaturesRepository
    fun embeddingExtractor(): DjEmbeddingExtractor
    fun djFeaturesRepository(): DjFeaturesRepository
    fun djGraphRepository(): DjGraphRepository
    fun beatGridExtractor(): BeatGridExtractor
    fun structureSegmenter(): StructureSegmenter
    fun pretrainedHeadsExtractor(): PretrainedHeadsExtractor
    fun clusterBuilder(): ClusterBuilder
    fun knnGraphBuilder(): KnnGraphBuilder
    fun readinessNotifier(): DjReadinessNotifier
    fun progressTracker(): DjProgressTracker
    fun logger(): DjLogger
    // AJOUT (décodage unique — voir AnalysisPipeline) : le pipeline principal réalise lui-même l'étape bpm/tonalité de
    // ShuffleAnalysisWorker (même extracteur, même PCM) et envoie la notification « Smart Shuffle prêt ».
    fun audioFeatureExtractor(): AudioFeatureExtractor
    fun smartShuffleEngine(): SmartShuffleEngine
    // AJOUT (analyse pendant la charge — voir DjChargingScheduler) : lecture de l'option « Analyse pendant la charge ».
    fun userPreferences(): UserPreferences
}