package com.fostiva.app.dj.worldmodel

import com.fostiva.app.dj.data.entity.DjSongFeaturesEntity
import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.exp

/**
 * Fostiva — DJ IA : règles de mise à jour du World Model après chaque morceau joué.
 * Toutes les décroissances sont exponentielles et déterministes (pas d'aléatoire) —
 * voir PLAN_DJ_AI_Fostiva.md §5.
 */
@Singleton
class WorldModelUpdater @Inject constructor(
    private val logger: DjLogger,
) {
    companion object {
        /** Demi-vie ~= 3 morceaux pour la fatigue artiste/album (répétition rapprochée pénalisée fort). */
        private const val ARTIST_DECAY = 0.75f
        private const val ALBUM_DECAY = 0.7f
        private const val GENRE_DECAY = 0.85f
        /** L'énergie/valence de session suit une moyenne mobile exponentielle (pas une décroissance pure). */
        private const val TRAJECTORY_SMOOTHING = 0.3f
    }

    fun update(
        state: WorldModelState,
        playedSongId: Long,
        artist: String?,
        album: String?,
        genre: String?,
        features: DjSongFeaturesEntity?,
        silent: Boolean = false,
    ): WorldModelState {
        // Correction (voir discussion) : danceability est un vrai modèle Softmax dédié
        // (trouvé séparément du zoo) — préféré au proxy dérivé des tags mood/thème,
        // qui ne sert de repli que si ce modèle n'est pas disponible.
        val moodMap = com.fostiva.app.dj.analysis.MoodThemeTags.parse(features?.moodThemeJson)
        val energy = features?.danceability
            ?: com.fostiva.app.dj.analysis.MoodThemeTags.energyProxy(moodMap).takeIf { moodMap.isNotEmpty() }
            ?: state.energy
        val valence = com.fostiva.app.dj.analysis.MoodThemeTags.valenceProxy(moodMap).takeIf { moodMap.isNotEmpty() } ?: state.valence
        val danceabilityProxy = features?.danceability ?: energy

        val newArtistFatigue = decayAndBump(state.artistFatigue, artist, ARTIST_DECAY)
        val newAlbumFatigue = decayAndBump(state.albumFatigue, album, ALBUM_DECAY)
        val newGenreFatigue = decayAndBump(state.genreFatigue, genre, GENRE_DECAY)

        val newRecent = (state.recentSongIds + playedSongId).takeLast(WorldModelState.RECENT_HISTORY_SIZE)

        val updated = state.copy(
            energy = lerp(state.energy, energy, TRAJECTORY_SMOOTHING),
            valence = lerp(state.valence, valence, TRAJECTORY_SMOOTHING),
            danceability = lerp(state.danceability, danceabilityProxy, TRAJECTORY_SMOOTHING),
            artistFatigue = newArtistFatigue,
            albumFatigue = newAlbumFatigue,
            genreFatigue = newGenreFatigue,
            recentSongIds = newRecent,
            songsPlayedInSession = state.songsPlayedInSession + 1,
        )

        if (!silent) {
            logger.log(
                DjLogger.Category.WORLDMODEL,
                "song=$playedSongId energy=${"%.2f".format(updated.energy)} valence=${"%.2f".format(updated.valence)} " +
                        "artistFatigue(${artist ?: "?"})=${"%.2f".format(newArtistFatigue[artist] ?: 0f)}",
            )
        }
        return updated
    }

    /** Fatigue de l'entité jouée = remontée à 1 puis tout le reste décroît naturellement au fil du temps. */
    private fun decayAndBump(current: Map<String, Float>, key: String?, decay: Float): Map<String, Float> {
        if (key == null) return current.mapValues { it.value * decay }.filterValues { it > 0.02f }
        val decayed = current.mapValues { it.value * decay }.toMutableMap()
        decayed[key] = 1f
        return decayed.filterValues { it > 0.02f }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    /** Score de cohérence [0,1] entre un candidat et une trajectoire cible simple (pas de rupture brutale). */
    fun trajectoryCoherence(state: WorldModelState, candidateEnergy: Float, candidateValence: Float): Float {
        val energyDelta = kotlin.math.abs(candidateEnergy - state.energy)
        val valenceDelta = kotlin.math.abs(candidateValence - state.valence)
        // Pénalise les sauts brusques (fonction en cloche autour d'un delta "doux").
        return (exp(-energyDelta.toDouble() * 2.5) * exp(-valenceDelta.toDouble() * 1.5)).toFloat().coerceIn(0f, 1f)
    }
}