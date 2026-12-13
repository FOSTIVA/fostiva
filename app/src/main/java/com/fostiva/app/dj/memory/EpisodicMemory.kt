package com.fostiva.app.dj.memory

import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.data.entity.DjEpisodeEntity
import com.fostiva.app.dj.data.repository.DjEventRepository
import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : mémoire épisodique légère ("tu adorais tel artiste il y a
 * plusieurs mois, plus écouté depuis"). Job PÉRIODIQUE (pas de calcul temps réel),
 * appelé par exemple une fois par semaine (voir DjPlaybackController). Voir
 * PLAN_DJ_AI_Fostiva.md §5/§6.
 */
@Singleton
class EpisodicMemory @Inject constructor(
    private val eventRepository: DjEventRepository,
    private val songRepository: SongRepository,
    private val logger: DjLogger,
) {
    companion object {
        private const val LOOKBACK_MS = 180L * 24 * 3600 * 1000 // 6 mois
        private const val DORMANT_THRESHOLD_MS = 30L * 24 * 3600 * 1000 // pas revu depuis 30 jours
        private const val MIN_PLAYS_FOR_AFFINITY = 5
    }

    /** Détecte les affinités fortes puis abandonnées, à partir de dj_event. */
    suspend fun detectDormantAffinities() {
        val since = System.currentTimeMillis() - LOOKBACK_MS
        val events = eventRepository.getRecentEvents(since).filter { it.eventType == "PLAYED_FULL" }
        if (events.size < MIN_PLAYS_FOR_AFFINITY) return

        val bySong = events.groupBy { it.songId }
        val artistPlays = mutableMapOf<String, MutableList<Long>>() // artist -> timestamps
        for ((songId, playEvents) in bySong) {
            val artist = songRepository.findById(songId)?.artist ?: continue
            artistPlays.getOrPut(artist) { mutableListOf() }.addAll(playEvents.map { it.timestamp })
        }

        val now = System.currentTimeMillis()
        for ((artist, timestamps) in artistPlays) {
            if (timestamps.size < MIN_PLAYS_FOR_AFFINITY) continue
            val lastSeen = timestamps.max()
            val isDormant = (now - lastSeen) > DORMANT_THRESHOLD_MS
            val affinity = (timestamps.size.toFloat() / MIN_PLAYS_FOR_AFFINITY).coerceAtMost(3f) / 3f

            eventRepository.upsertEpisode(
                DjEpisodeEntity(
                    entityType = "artist",
                    entityValue = artist,
                    affinityScore = affinity,
                    lastSeenAt = lastSeen,
                    status = if (isDormant) "DORMANT" else "ACTIVE",
                ),
            )
        }
        logger.log(DjLogger.Category.EXTRACTION, "EpisodicMemory : ${artistPlays.size} artistes évalués")
    }

    /** Quelques morceaux d'un épisode dormant, à proposer occasionnellement en candidats faibles. */
    suspend fun resurfaceCandidates(limit: Int = 5): List<Long> {
        val dormant = eventRepository.getDormantEpisodes(limit = 3)
        if (dormant.isEmpty()) return emptyList()
        // Prend l'épisode dormant avec la plus forte affinité, propose ses morceaux les plus joués.
        val chosen = dormant.maxByOrNull { it.affinityScore } ?: return emptyList()
        val since = System.currentTimeMillis() - LOOKBACK_MS
        val events = eventRepository.getRecentEvents(since).filter { it.eventType == "PLAYED_FULL" }
        val candidateIds = events.groupBy { it.songId }
            .mapValues { it.value.size }
            .entries.sortedByDescending { it.value }
            .mapNotNull { (songId, _) ->
                val song = songRepository.findById(songId)
                if (song?.artist == chosen.entityValue) songId else null
            }
            .take(limit)
        return candidateIds
    }
}
