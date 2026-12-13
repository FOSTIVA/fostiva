package com.fostiva.app.dj.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.fostiva.app.util.AppVersion

/**
 * Fostiva — DJ IA v3 : features profondes d'un morceau (base séparée [DjDatabase]).
 *
 * Cette table NE duplique PAS le travail de song_features (base principale) : les
 * embeddings EffNet/MusiCNN sont copiés depuis SongFeaturesEntity (déjà calculés par
 * le pipeline Smart Shuffle existant) plutôt que recalculés — voir DjDeepAnalysisWorker.
 * Seules les données réellement NOUVELLES sont calculées ici : grille de battements,
 * segmentation structurelle, sorties des têtes de classification pré-entraînées.
 */
@Entity(tableName = "dj_song_features")
data class DjSongFeaturesEntity(

    @PrimaryKey
    @ColumnInfo(name = "song_id")
    val songId: Long,

    @ColumnInfo(name = "effnet_embedding_json")
    val effnetEmbeddingJson: String? = null,

    @ColumnInfo(name = "musicnn_tags_json")
    val musicnnTagsJson: String? = null,

    @ColumnInfo(name = "bpm")
    val bpm: Float = 0f,

    @ColumnInfo(name = "beat_phase_ms")
    val beatPhaseMs: Float = 0f,

    @ColumnInfo(name = "beat_grid_confidence")
    val beatGridConfidence: Float = 0f,

    @ColumnInfo(name = "safe_exit_point_ms")
    val safeExitPointMs: Long = -1L,

    @ColumnInfo(name = "safe_entry_point_ms")
    val safeEntryPointMs: Long = -1L,

    @ColumnInfo(name = "structure_confidence")
    val structureConfidence: Float = 0f,

    @ColumnInfo(name = "discogs_top_style")
    val discogsTopStyle: String? = null,

    @ColumnInfo(name = "discogs_style_json")
    val discogsStyleJson: String? = null,

    // ── Correction (voir discussion) : pas de têtes binaires par humeur ni de
    // danceability dédié — un seul modèle multi-label (Sigmoid, 56 tags) couvre
    // l'humeur/thème, un autre les instruments détectés. Voir MoodThemeTags pour
    // l'exploitation (lecture par nom de tag, jamais par colonne fixe).
    @ColumnInfo(name = "mood_theme_json")
    val moodThemeJson: String? = null,

    @ColumnInfo(name = "instrument_json")
    val instrumentJson: String? = null,

    /** P(danceable) — modèle Softmax dédié (trouvé séparément du zoo, voir DjModelConstants). */
    @ColumnInfo(name = "danceability")
    val danceability: Float? = null,

    /**
     * Tonalité (fondamentale + mode) lue dans song_features (KeyDetector) : sert au DJ IA à préférer des enchaînements
     * harmoniquement compatibles — donc mixables sans cacophonie (voir SessionProfiles.raw, composante « key »).
     */
    @ColumnInfo(name = "musical_key")
    val musicalKey: String? = null,

    @ColumnInfo(name = "musical_mode")
    val musicalMode: String? = null,

    @ColumnInfo(name = "cluster_id")
    val clusterId: Int? = null,

    @ColumnInfo(name = "analysis_version")
    val analysisVersion: Int = AppVersion.DJ_ANALYSIS,

    @ColumnInfo(name = "analyzed_at")
    val analyzedAt: Long = System.currentTimeMillis(),
)