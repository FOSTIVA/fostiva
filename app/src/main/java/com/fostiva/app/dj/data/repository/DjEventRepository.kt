package com.fostiva.app.dj.data.repository

import com.fostiva.app.dj.data.dao.DjEpisodeDao
import com.fostiva.app.dj.data.dao.DjEventDao
import com.fostiva.app.dj.data.entity.DjEpisodeEntity
import com.fostiva.app.dj.data.entity.DjEventEntity
import com.fostiva.app.dj.stats.engine.StatsAggregateWriter
import com.fostiva.app.dj.stats.engine.StatsAggregationEngine
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DjEventRepository @Inject constructor(
    private val eventDao: DjEventDao,
    private val episodeDao: DjEpisodeDao,
    private val statsAggregationEngine: StatsAggregationEngine,
    private val statsAggregateWriter: StatsAggregateWriter,
    private val logger: DjLogger,
) {
    /**
     * CORRECTIF (voir discussion — perte silencieuse de statistiques en
     * arrière-plan) : l'agrégation de session ([StatsAggregationEngine]) est
     * isolée dans son propre try/catch — un souci là-dedans ne doit JAMAIS
     * empêcher l'insertion du `dj_event` lui-même (déjà faite au moment où on
     * l'atteint) ni remonter jusqu'à l'appelant. Voir aussi SkipDetector qui
     * protège désormais son scope avec un SupervisorJob pour la même raison.
     */
    suspend fun recordEvent(event: DjEventEntity) = withContext(Dispatchers.IO) {
        eventDao.insert(event)
        logger.logDb(
            "INSERT", "dj_event",
            "songId=${event.songId} type=${event.eventType} position=${event.positionMs}/${event.durationMs}ms " +
                    "écouté=${event.listenedMs}ms extra=${event.extraMs}ms mode=${event.playbackMode} sortie=${event.audioOutput} " +
                    "heure=${event.hourOfDay} weekend=${event.isWeekend}",
        )
        // PAGE STATISTIQUES — agrégats précalculés (jour / heure / morceau) : l'écran Statistiques les lit au lieu de
        // regrouper tout l'historique à chaque ouverture. Isolé : ne lève jamais, un échec déclenche une reconstruction
        // (voir StatsAggregateWriter) et ne fait JAMAIS perdre l'événement ci-dessus.
        statsAggregateWriter.record(event)
        // PAGE STATISTIQUES — détection de session, voir StatsAggregationEngine.
        // Ne touche jamais au comportement du moteur DJ IA : simple observateur
        // supplémentaire après l'insertion, comme SkipDetector lui-même.
        try {
            statsAggregationEngine.onEvent(event)
        } catch (e: Exception) {
            logger.log(DjLogger.Category.STATS, "ERREUR StatsAggregationEngine.onEvent : ${e.message}")
        }
    }

    suspend fun getRecentEvents(sinceMs: Long): List<DjEventEntity> = withContext(Dispatchers.IO) {
        val result = eventDao.getSince(sinceMs)
        logger.logDb("SELECT WHERE timestamp>=", "dj_event", "depuis=$sinceMs trouvés=${result.size}")
        result
    }

    suspend fun getEventsForSong(songId: Long, limit: Int = 20): List<DjEventEntity> =
        withContext(Dispatchers.IO) { eventDao.getForSong(songId, limit) }

    /**
     * Purge utilitaire (NON appelée automatiquement) — la purge hebdomadaire demandée
     * par l'utilisateur concerne les FICHIERS de log (voir DjLogger, qui la fait déjà
     * tout seul au démarrage), PAS les événements en base : la mémoire épisodique a
     * besoin de plusieurs mois d'historique pour fonctionner (voir EpisodicMemory).
     * Disponible si un futur écran de réglages veut proposer un nettoyage manuel.
     */
    suspend fun purgeOlderThanOneWeek() = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        eventDao.deleteOlderThan(cutoff)
        logger.logDb("DELETE WHERE timestamp<", "dj_event", "avant=$cutoff (purge manuelle)")
    }

    suspend fun eventCount(): Int = withContext(Dispatchers.IO) {
        val c = eventDao.count()
        logger.logDb("COUNT", "dj_event", "total=$c")
        c
    }

    // ── Mémoire épisodique ───────────────────────────────────────────
    suspend fun upsertEpisode(episode: DjEpisodeEntity) = withContext(Dispatchers.IO) {
        episodeDao.upsert(episode)
        logger.logDb(
            "UPSERT", "dj_episode",
            "type=${episode.entityType} valeur=${episode.entityValue} affinité=${episode.affinityScore} statut=${episode.status}",
        )
    }

    suspend fun findEpisode(type: String, value: String): DjEpisodeEntity? =
        withContext(Dispatchers.IO) { episodeDao.find(type, value) }

    suspend fun getDormantEpisodes(limit: Int = 10): List<DjEpisodeEntity> = withContext(Dispatchers.IO) {
        val result = episodeDao.getDormantCandidates(limit)
        logger.logDb("SELECT WHERE status=DORMANT", "dj_episode", "trouvés=${result.size}")
        result
    }

    suspend fun getAllEpisodes(): List<DjEpisodeEntity> = withContext(Dispatchers.IO) { episodeDao.getAll() }
}