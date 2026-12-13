package com.fostiva.app.dj.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.ColumnInfo
import androidx.room.Query
import com.fostiva.app.dj.data.entity.DjSongFeaturesEntity
import kotlinx.coroutines.flow.Flow

/**
 * Projection légère (sans les embeddings JSON) : une ligne de dj_song_features réduite à ce qu'il faut pour COMPTER.
 * [usable] = embedding EffNet présent (seul cas où le morceau sert au DJ et à l'index) — voir DjReadiness.countsOf.
 */
data class DjAnalyzedRow(
    @ColumnInfo(name = "song_id") val songId: Long,
    @ColumnInfo(name = "usable") val usable: Boolean,
)

@Dao
interface DjSongFeaturesDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DjSongFeaturesEntity)

    @Query("SELECT * FROM dj_song_features WHERE song_id = :songId")
    suspend fun getBySongId(songId: Long): DjSongFeaturesEntity?

    @Query("SELECT * FROM dj_song_features WHERE song_id IN (:songIds)")
    suspend fun getBySongIds(songIds: List<Long>): List<DjSongFeaturesEntity>

    @Query("SELECT * FROM dj_song_features")
    suspend fun getAll(): List<DjSongFeaturesEntity>

    /** Chansons présentes dans songs (via jointure côté repository) mais absentes ici. */
    @Query("SELECT song_id FROM dj_song_features")
    suspend fun getAnalyzedSongIds(): List<Long>

    @Query("SELECT COUNT(*) FROM dj_song_features")
    suspend fun count(): Int

    /**
     * Lignes réduites à (song_id, embedding exploitable ?) — base UNIQUE des compteurs (voir DjReadiness.countsOf). Les
     * embeddings ne sont jamais chargés : la requête reste légère même avec plusieurs milliers de morceaux.
     */
    @Query("SELECT song_id AS song_id, (effnet_embedding_json IS NOT NULL) AS usable FROM dj_song_features")
    suspend fun getAnalyzedRows(): List<DjAnalyzedRow>

    /** Version OBSERVABLE de [getAnalyzedRows] : se réémet à chaque écriture (écran Préférences › DJ IA). */
    @Query("SELECT song_id AS song_id, (effnet_embedding_json IS NOT NULL) AS usable FROM dj_song_features")
    fun observeAnalyzedRows(): Flow<List<DjAnalyzedRow>>

    /** Supprime les lignes de morceaux qui n'existent plus dans la bibliothèque (voir DjDeepAnalysisWorker, purge des orphelins). */
    @Query("DELETE FROM dj_song_features WHERE song_id IN (:songIds)")
    suspend fun deleteBySongIds(songIds: List<Long>): Int

    /**
     * Nombre de morceaux analysés, OBSERVABLE (se réémet à chaque ajout). Sert à l'écran Préférences › DJ IA : le compteur affiché
     * reflète la réalité dès l'ouverture, sans attendre que l'analyse ait démarré dans ce processus (avant : « 0 / n » tant que
     * le worker n'avait pas tourné, alors que des morceaux étaient déjà analysés).
     */
    @Query("SELECT COUNT(*) FROM dj_song_features")
    fun observeCount(): Flow<Int>

    @Query("UPDATE dj_song_features SET cluster_id = :clusterId WHERE song_id = :songId")
    suspend fun updateClusterId(songId: Long, clusterId: Int)

    @Query("SELECT * FROM dj_song_features WHERE cluster_id = :clusterId")
    suspend fun getByCluster(clusterId: Int): List<DjSongFeaturesEntity>

    // CORRECTIF (voir discussion — "bpm=0.0 pour tous les morceaux") : une fois qu'un
    // morceau est présent ici, DjDeepAnalysisWorker ne le retouche plus jamais (voir
    // getAnalyzedSongIds, utilisé pour filtrer les morceaux "restants"). Si son bpm a été
    // écrit à 0 (ShuffleAnalysisWorker pas encore passé, ou pas encore de bpm fiable), il
    // reste bloqué à 0 pour toujours, même si song_features est renseignée plus tard. Ces
    // deux requêtes permettent une passe de "réparation" ciblée (grille de battements
    // seulement, sans refaire tout le travail IA déjà fait) — voir repairStaleBeatGrids()
    // dans DjDeepAnalysisWorker.
    //
    // CORRECTIF (voir discussion — "Last Last" plante le processus PENDANT sa propre
    // réparation") : beat_grid_confidence = -1 est un SENTINEL réservé aux morceaux mis à
    // l'écart définitivement par DjCrashGuard (impossible à obtenir par un calcul normal,
    // toujours dans [0,1]) — exclu explicitement pour ne plus jamais retenter leur
    // réparation (qui recréerait le même crash indéfiniment).
    @Query("SELECT song_id FROM dj_song_features WHERE (bpm <= 0 OR beat_grid_confidence <= 0) AND beat_grid_confidence != -1")
    suspend fun getSongIdsWithMissingBeatGrid(): List<Long>

    @Query(
        "UPDATE dj_song_features SET bpm = :bpm, beat_phase_ms = :beatPhaseMs, " +
                "beat_grid_confidence = :beatGridConfidence WHERE song_id = :songId",
    )
    suspend fun updateBeatGrid(songId: Long, bpm: Float, beatPhaseMs: Float, beatGridConfidence: Float)
}