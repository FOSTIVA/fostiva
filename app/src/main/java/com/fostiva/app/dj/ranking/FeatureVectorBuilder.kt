package com.fostiva.app.dj.ranking

import com.fostiva.app.dj.data.entity.DjKnnEdgeEntity
import com.fostiva.app.dj.data.entity.DjSongFeaturesEntity
import com.fostiva.app.dj.worldmodel.WorldModelState
import com.fostiva.app.dj.worldmodel.WorldModelUpdater
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : assemble le vecteur de features NOMMÉES utilisé par [DjRankingEngine]
 * et [PersonalizationEngine]. Chaque feature a un nom stable (utilisé comme clé dans les
 * poids de personnalisation) — voir PLAN_DJ_AI_Fostiva.md §5.
 */
@Singleton
class FeatureVectorBuilder @Inject constructor(
    private val worldModelUpdater: WorldModelUpdater,
) {
    object Keys {
        const val BASE_INDEX_SCORE = "base_index_score"
        const val TRAJECTORY_COHERENCE = "trajectory_coherence"
        const val ARTIST_FATIGUE_PENALTY = "artist_fatigue_penalty"
        const val ALBUM_FATIGUE_PENALTY = "album_fatigue_penalty"
        const val GENRE_FATIGUE_PENALTY = "genre_fatigue_penalty"
        const val OUTCOME_BONUS = "outcome_bonus"

        val ALL = listOf(
            BASE_INDEX_SCORE, TRAJECTORY_COHERENCE, ARTIST_FATIGUE_PENALTY,
            ALBUM_FATIGUE_PENALTY, GENRE_FATIGUE_PENALTY, OUTCOME_BONUS,
        )
    }

    /** Poids de base (avant personnalisation) — somme volontairement proche de 1 pour un score lisible. */
    val defaultWeights: Map<String, Float> = mapOf(
        Keys.BASE_INDEX_SCORE to 0.45f,
        Keys.TRAJECTORY_COHERENCE to 0.25f,
        Keys.ARTIST_FATIGUE_PENALTY to 0.15f,
        Keys.ALBUM_FATIGUE_PENALTY to 0.05f,
        Keys.GENRE_FATIGUE_PENALTY to 0.05f,
        Keys.OUTCOME_BONUS to 0.05f,
    )

    /**
     * AJOUT (DJ IA prédictif — voir discussion) : même vecteur de features NOMMÉES (mêmes clés,
     * donc les deltas de personnalisation déjà appris restent valides), mais la composante
     * [Keys.BASE_INDEX_SCORE] est maintenant l'AFFINITÉ du candidat avec le PROFIL MOYEN de la
     * fenêtre roulante de séance (voir SessionProfiles.raw + normalizePool) au lieu du score d'une arête
     * KNN depuis UN seul morceau. [worldModel] doit déjà porter l'énergie/valence MOYENNES de la fenêtre.
     */
    fun buildForSession(
        sessionAffinity: Float,
        candidateEnergy: Float,
        candidateValence: Float,
        candidateArtist: String?,
        candidateAlbum: String?,
        candidateGenre: String?,
        worldModel: WorldModelState,
        outcomeBonus: Float,
    ): Map<String, Float> {
        val trajectoryCoherence = worldModelUpdater.trajectoryCoherence(worldModel, candidateEnergy, candidateValence)
        return mapOf(
            Keys.BASE_INDEX_SCORE to sessionAffinity.coerceIn(0f, 1f),
            Keys.TRAJECTORY_COHERENCE to trajectoryCoherence,
            Keys.ARTIST_FATIGUE_PENALTY to (1f - (worldModel.artistFatigue[candidateArtist] ?: 0f)),
            Keys.ALBUM_FATIGUE_PENALTY to (1f - (worldModel.albumFatigue[candidateAlbum] ?: 0f)),
            Keys.GENRE_FATIGUE_PENALTY to (1f - (worldModel.genreFatigue[candidateGenre] ?: 0f)),
            Keys.OUTCOME_BONUS to ((outcomeBonus + 0.1f) / 0.2f).coerceIn(0f, 1f),
        )
    }

    fun build(
        edge: DjKnnEdgeEntity,
        candidateFeatures: DjSongFeaturesEntity?,
        candidateArtist: String?,
        candidateAlbum: String?,
        candidateGenre: String?,
        worldModel: WorldModelState,
        outcomeBonus: Float,
    ): Map<String, Float> {
        val normalizedIndexScore = ((edge.score + 1f) / 2f).coerceIn(0f, 1f)

        // Correction (voir discussion) : danceability est un vrai modèle Softmax dédié —
        // préféré au proxy dérivé des tags mood/thème.
        val candidateMoodMap = com.fostiva.app.dj.analysis.MoodThemeTags.parse(candidateFeatures?.moodThemeJson)
        val trajectoryCoherence = worldModelUpdater.trajectoryCoherence(
            worldModel,
            candidateEnergy = candidateFeatures?.danceability
                ?: com.fostiva.app.dj.analysis.MoodThemeTags.energyProxy(candidateMoodMap),
            candidateValence = com.fostiva.app.dj.analysis.MoodThemeTags.valenceProxy(candidateMoodMap),
        )

        return mapOf(
            Keys.BASE_INDEX_SCORE to normalizedIndexScore,
            Keys.TRAJECTORY_COHERENCE to trajectoryCoherence,
            Keys.ARTIST_FATIGUE_PENALTY to (1f - (worldModel.artistFatigue[candidateArtist] ?: 0f)),
            Keys.ALBUM_FATIGUE_PENALTY to (1f - (worldModel.albumFatigue[candidateAlbum] ?: 0f)),
            Keys.GENRE_FATIGUE_PENALTY to (1f - (worldModel.genreFatigue[candidateGenre] ?: 0f)),
            Keys.OUTCOME_BONUS to ((outcomeBonus + 0.1f) / 0.2f).coerceIn(0f, 1f), // normalisé [-0.1,0.1] -> [0,1]
        )
    }
}