package com.fostiva.app.data.dao

import com.fostiva.app.util.AppVersion
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.fostiva.app.data.entity.SongFeaturesEntity
import com.fostiva.app.data.model.SongFeatures
import kotlinx.coroutines.flow.Flow

/**
 * Fostiva — DAO : Table `song_features` (Smart Shuffle)
 *
 * Les features audio (BPM, MFCC, énergie, tonalité) sont stockées dans
 * une table séparée pour :
 *   1. Ne pas alourdir les requêtes courantes sur `songs`
 *   2. Permettre une ré-analyse sélective (ex: mise à jour d'algorithme)
 *   3. Garder la table `songs` légère pour les JOINs fréquents
 */
@Dao
interface SongFeaturesDao {

    // ── Lecture ────────────────────────────────────────────────────────

    /** Features d'une piste par son ID. Null si non encore analysée. */
    @Query("SELECT * FROM song_features WHERE song_id = :songId LIMIT 1")
    suspend fun getFeatures(songId: Long): SongFeaturesEntity?

    /** Features de plusieurs pistes en une seule requête (batch). */
    @Query("SELECT * FROM song_features WHERE song_id IN (:songIds)")
    suspend fun getFeaturesForSongs(songIds: List<Long>): List<SongFeaturesEntity>

    /** Toutes les features (pour le calcul de similarité global). */
    @Query("SELECT * FROM song_features")
    suspend fun getAllFeatures(): List<SongFeaturesEntity>

    /**
     * Features des pistes dont la version d'analyse est obsolète.
     * Utilisé par [SmartShuffleAnalyzer] pour détecter les pistes
     * à ré-analyser après une mise à jour d'algorithme.
     *
     * NOTE: the column is named `version` in SongFeaturesEntity
     * (@ColumnInfo(name = "version")), not `analysis_version`.
     */
    @Query("""
        SELECT sf.*
        FROM song_features sf
        WHERE sf.version < :currentVersion
        LIMIT :limit
    """)
    suspend fun getOutdatedFeatures(
        currentVersion: Int = AppVersion.FEATURES_ANALYSIS,
        limit: Int = 50,
    ): List<SongFeaturesEntity>

    /** Nombre de pistes avec features (progression Smart Shuffle). */
    @Query("SELECT COUNT(*) FROM song_features")
    fun observeAnalyzedCount(): Flow<Int>

    /**
     * Pistes dont les features sont les plus proches d'une piste cible.
     * Tri approximatif par BPM pour pré-filtrer avant le calcul MFCC coûteux.
     *
     * @param targetBpm   BPM de la piste de référence.
     * @param bpmRange    Tolérance BPM (±[bpmRange]).
     * @param excludeId   Exclure la piste de référence elle-même.
     * @param limit       Nombre de candidats à retourner.
     */
    @Query("""
        SELECT *
        FROM song_features
        WHERE song_id != :excludeId
          AND ABS(bpm - :targetBpm) <= :bpmRange
        ORDER BY ABS(bpm - :targetBpm) ASC
        LIMIT :limit
    """)
    suspend fun getSimilarByBpm(
        targetBpm: Float,
        bpmRange: Float = 15f,
        excludeId: Long,
        limit: Int = 100,
    ): List<SongFeaturesEntity>

    /**
     * DJ IA — pistes déjà analysées par le calcul maison mais SANS embedding
     * IA (EffNet et MusiCNN tous deux absents). Utilisé par [AudioFeatureExtractor]
     * pour l'analyse IA incrémentale (indépendante de l'analyse maison).
     */
    @Query("""
        SELECT song_id FROM song_features
        WHERE effnet_embedding_json IS NULL AND musicnn_tags_json IS NULL
        LIMIT :limit
    """)
    suspend fun getSongIdsMissingAiFeatures(limit: Int = 50): List<Long>

    @Query("""
        SELECT COUNT(*) FROM song_features
        WHERE effnet_embedding_json IS NULL AND musicnn_tags_json IS NULL
    """)
    suspend fun countMissingAiFeatures(): Int

    // ── Écriture ──────────────────────────────────────────────────────

    /**
     * Insert ou remplace les features d'une piste.
     * REPLACE garantit que les ré-analyses écrasent l'entrée existante.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFeatures(features: SongFeaturesEntity)

    /** Insert batch pour les analyses groupées. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFeaturesBatch(features: List<SongFeaturesEntity>)

    /** Supprimer les features d'une piste (si la piste est supprimée — CASCADE géré par FK). */
    @Query("DELETE FROM song_features WHERE song_id = :songId")
    suspend fun deleteFeatures(songId: Long)

    /** Vider toute la table (reset Smart Shuffle — option dans les préférences). */
    @Query("DELETE FROM song_features")
    suspend fun clearAllFeatures()
}