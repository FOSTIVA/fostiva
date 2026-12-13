package com.fostiva.app.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Fostiva — Entité Room : Features audio v2 (Smart Shuffle DJ Autonome)
 *
 * Table : song_features
 *
 * VERSION 2 — Nouveaux champs :
 *   - spectral_centroid, spectral_rolloff, spectral_flux, zcr
 *   - chroma_json (FloatArray[12] sérialisé JSON)
 *   - chroma_variance
 *   - harmonic_ratio
 *   - loudness
 *   - has_vocals
 *   - valence, arousal
 *   - tempo_confidence
 *
 * FostivaDatabase.version = 2 + fallbackToDestructiveMigration() → migration auto.
 *
 * VERSION 3 — DJ IA : ajout de effnet_embedding_json / musicnn_tags_json
 *   (nullable — piste analysée par le calcul maison seul tant que l'IA n'a pas
 *   tourné, ou si les modèles ne sont pas installés). FostivaDatabase.version = 3.
 */
@Entity(
    tableName = "song_features",
    foreignKeys = [
        ForeignKey(
            entity      = SongEntity::class,
            parentColumns = ["id"],
            childColumns  = ["song_id"],
            onDelete    = ForeignKey.CASCADE,
        )
    ],
    indices = [Index(value = ["song_id"], unique = true)],
)
data class SongFeaturesEntity(

    @PrimaryKey
    @ColumnInfo(name = "song_id")
    val songId: Long,

    // ── Rythme ────────────────────────────────────────────────────────
    @ColumnInfo(name = "bpm")
    val bpm: Float,

    @ColumnInfo(name = "tempo_confidence")
    val tempoConfidence: Float = 0.5f,

    // ── MFCC ──────────────────────────────────────────────────────────
    @ColumnInfo(name = "mfcc_json")
    val mfccJson: String,

    // ── Spectre ───────────────────────────────────────────────────────
    @ColumnInfo(name = "spectral_centroid")
    val spectralCentroid: Float = 0.5f,

    @ColumnInfo(name = "spectral_rolloff")
    val spectralRolloff: Float = 0.5f,

    @ColumnInfo(name = "spectral_flux")
    val spectralFlux: Float = 0.5f,

    @ColumnInfo(name = "zcr")
    val zeroCrossingRate: Float = 0.5f,

    // ── Harmonie ─────────────────────────────────────────────────────
    @ColumnInfo(name = "chroma_json")
    val chromaJson: String = "[]",

    @ColumnInfo(name = "chroma_variance")
    val chromaVariance: Float = 0f,

    @ColumnInfo(name = "key")
    val musicalKey: String?,

    @ColumnInfo(name = "mode")
    val mode: String?,

    // ── Énergie ───────────────────────────────────────────────────────
    @ColumnInfo(name = "energy")
    val energyRms: Float,

    @ColumnInfo(name = "harmonic_ratio")
    val harmonicRatio: Float = 0.5f,

    @ColumnInfo(name = "loudness")
    val loudnessLufs: Float = 0.5f,

    // ── Voix ──────────────────────────────────────────────────────────
    @ColumnInfo(name = "has_vocals")
    val hasVocals: Boolean = false,

    // ── Émotion ───────────────────────────────────────────────────────
    @ColumnInfo(name = "valence")
    val valence: Float = 0.5f,

    @ColumnInfo(name = "arousal")
    val arousal: Float = 0.5f,

    // ── DJ IA (v3) — EffNet-Discogs + MusiCNN, nullable (opt-in) ───────
    @ColumnInfo(name = "effnet_embedding_json")
    val effnetEmbeddingJson: String? = null,

    @ColumnInfo(name = "musicnn_tags_json")
    val musicnnTagsJson: String? = null,

    // ── Métadonnées ───────────────────────────────────────────────────
    @ColumnInfo(name = "version")
    val analysisVersion: Int,

    @ColumnInfo(name = "analyzed_at")
    val analyzedAt: Long,
)