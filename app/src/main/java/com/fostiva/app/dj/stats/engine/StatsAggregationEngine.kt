package com.fostiva.app.dj.stats.engine

import com.fostiva.app.dj.data.dao.ListeningSessionDao
import com.fostiva.app.dj.data.entity.DjEventEntity
import com.fostiva.app.dj.data.entity.ListeningSessionEntity
import com.fostiva.app.dj.stats.SessionConfig
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Page Statistiques : la SEULE chose réellement "incrémentale" du moteur
 * de statistiques.
 *
 * Choix d'architecture (voir discussion) : `stats_daily` et `stats_lifetime` du
 * cahier des charges ne sont PAS matérialisées en tables séparées ici. `dj_event`
 * est indexé (timestamp, song_id, event_type — voir DjEventEntity) et n'est jamais
 * purgé, donc les agrégats (totaux, tops, comptes distincts par période) sont
 * calculés à la lecture directement sur `dj_event` par
 * com.fostiva.app.dj.stats.StatsRepository — à l'échelle d'une bibliothèque
 * personnelle (dizaines de milliers d'événements par an), c'est largement assez
 * rapide pour un écran consulté occasionnellement, et ça évite tout risque de
 * dérive entre un compteur mis en cache et la réalité des événements.
 *
 * La détection de SESSION reste en revanche fondamentalement séquentielle (elle
 * dépend de l'écart avec l'événement précédent, pas d'une simple somme) — c'est le
 * seul état qui a vraiment besoin d'être maintenu événement par événement, d'où
 * cette classe dédiée.
 */
@Singleton
class StatsAggregationEngine @Inject constructor(
    private val sessionDao: ListeningSessionDao,
    private val logger: DjLogger,
) {
    // Sérialise les mises à jour de session : deux événements de transition très
    // rapprochés (ex. skip rapide en rafale) sont traités par des coroutines
    // distinctes (voir SkipDetector, chaque record* lance sa propre coroutine) —
    // sans ce verrou, une lecture-modification-écriture concurrente pourrait
    // perdre un incrément de songsPlayedCount ou dupliquer une session.
    private val mutex = Mutex()

    /**
     * À appeler après CHAQUE insertion d'un [DjEventEntity] dans dj_event (voir
     * DjEventRepository.recordEvent). Ne fait rien pour les événements qui ne
     * représentent pas une lecture effective (SEEK_BACK isolé, PAUSED_LONG,
     * FAVORITED) — seuls PLAYED_FULL/SKIPPED font battre une session.
     */
    suspend fun onEvent(event: DjEventEntity) {
        if (event.eventType != "PLAYED_FULL" && event.eventType != "SKIPPED") return

        mutex.withLock {
            // Temps réellement écouté (et non la position de sortie, faussée par une avance du curseur).
            val estimatedStart = (event.timestamp - event.listenedMs).coerceAtMost(event.timestamp)
            val last = sessionDao.getMostRecent()

            if (last == null || estimatedStart - last.endedAtMs > SessionConfig.SESSION_GAP_MS) {
                sessionDao.insert(
                    ListeningSessionEntity(
                        startedAtMs = estimatedStart,
                        endedAtMs = event.timestamp,
                        songsPlayedCount = 1,
                    ),
                )
                logger.log(
                    DjLogger.Category.SESSION,
                    "Nouvelle session d'écoute démarrée (écart > ${SessionConfig.SESSION_GAP_MS}ms)",
                )
            } else {
                sessionDao.update(
                    last.copy(
                        endedAtMs = event.timestamp,
                        songsPlayedCount = last.songsPlayedCount + 1,
                    ),
                )
            }
        }
    }
}