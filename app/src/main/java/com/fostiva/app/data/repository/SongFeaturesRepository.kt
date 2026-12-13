package com.fostiva.app.data.repository

import com.fostiva.app.ai.AiEmbeddings
import com.fostiva.app.data.dao.SongFeaturesDao
import com.fostiva.app.data.entity.toDomain
import com.fostiva.app.data.entity.toEntity
import com.fostiva.app.data.model.SongFeatures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Repository : Features audio (Smart Shuffle)
 *
 * Intermédiaire entre [SongFeaturesDao] et [SmartShuffleAnalyzer] /
 * [SmartQueueBuilder]. Sérialise le MFCC via Gson (dans [EntityMapper]).
 */
@Singleton
class SongFeaturesRepository @Inject constructor(
    private val featuresDao: SongFeaturesDao,
) {
    // ── Observations ──────────────────────────────────────────────────

    fun observeAnalyzedCount(): Flow<Int> =
        featuresDao.observeAnalyzedCount()

    // ── Lectures ──────────────────────────────────────────────────────

    suspend fun getFeatures(songId: Long): SongFeatures? = withContext(Dispatchers.IO) {
        featuresDao.getFeatures(songId)?.toDomain()
    }

    suspend fun getFeaturesForSongs(songIds: List<Long>): List<SongFeatures> = withContext(Dispatchers.IO) {
        featuresDao.getFeaturesForSongs(songIds).map { it.toDomain() }
    }

    suspend fun getAllFeatures(): List<SongFeatures> = withContext(Dispatchers.IO) {
        featuresDao.getAllFeatures().map { it.toDomain() }
    }

    suspend fun getOutdatedFeatures(limit: Int = 50): List<SongFeatures> = withContext(Dispatchers.IO) {
        featuresDao.getOutdatedFeatures(limit = limit).map { it.toDomain() }
    }

    /**
     * Retourne les candidats les plus proches par BPM pour pré-filtrer
     * avant le calcul MFCC complet dans [SimilarityCalculator].
     */
    suspend fun getSimilarByBpm(
        targetBpm: Float,
        bpmRange: Float = 15f,
        excludeId: Long,
        limit: Int = 100,
    ): List<SongFeatures> = withContext(Dispatchers.IO) {
        featuresDao.getSimilarByBpm(targetBpm, bpmRange, excludeId, limit).map { it.toDomain() }
    }

    // ── Écritures ─────────────────────────────────────────────────────

    suspend fun upsertFeatures(features: SongFeatures) = withContext(Dispatchers.IO) {
        featuresDao.upsertFeatures(features.toEntity())
    }

    suspend fun upsertFeaturesBatch(features: List<SongFeatures>) = withContext(Dispatchers.IO) {
        featuresDao.upsertFeaturesBatch(features.map { it.toEntity() })
    }

    suspend fun deleteFeatures(songId: Long) = withContext(Dispatchers.IO) {
        featuresDao.deleteFeatures(songId)
    }

    suspend fun clearAllFeatures() = withContext(Dispatchers.IO) {
        featuresDao.clearAllFeatures()
    }

    // ── DJ IA (EffNet-Discogs + MusiCNN) ────────────────────────────────

    /**
     * Fusionne les embeddings IA dans les features maths déjà existantes
     * (l'analyse maison passe toujours en premier — voir AudioFeatureExtractor).
     * Ne fait rien si la piste n'a pas encore de features maths.
     */
    suspend fun updateAiEmbeddings(songId: Long, ai: AiEmbeddings) = withContext(Dispatchers.IO) {
        val existing = featuresDao.getFeatures(songId)?.toDomain() ?: return@withContext
        val merged = existing.copy(
            effnetEmbedding = ai.effnetEmbedding ?: existing.effnetEmbedding,
            musicnnTags     = ai.musicnnTags     ?: existing.musicnnTags,
        )
        featuresDao.upsertFeatures(merged.toEntity())
    }

    suspend fun getSongIdsMissingAiFeatures(limit: Int = 50): List<Long> = withContext(Dispatchers.IO) {
        featuresDao.getSongIdsMissingAiFeatures(limit)
    }

    suspend fun countMissingAiFeatures(): Int = withContext(Dispatchers.IO) {
        featuresDao.countMissingAiFeatures()
    }
}