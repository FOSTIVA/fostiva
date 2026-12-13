package com.fostiva.app.dj.stats.engine

import androidx.room.withTransaction
import com.fostiva.app.dj.data.DjDatabase
import com.fostiva.app.dj.data.dao.DjEventDao
import com.fostiva.app.dj.data.dao.StatsAggregateDao
import com.fostiva.app.dj.data.entity.DjEventEntity
import com.fostiva.app.dj.stats.SessionConfig
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Page Statistiques : met à jour les AGRÉGATS PRÉCALCULÉS (voir StatsAggregateEntities.kt).
 *
 * NOUVEAU FICHIER.
 *  - [record] : appelé par DjEventRepository APRÈS l'insertion du `dj_event` (déjà validée, dans sa propre transaction) ;
 *    les quatre tables sont modifiées dans UNE transaction, donc jamais à moitié à jour. Si cette étape échoue, l'événement
 *    n'est PAS perdu : le drapeau [dirty] force une reconstruction complète avant la prochaine lecture.
 *  - [rebuildAll] : reconstruit tout depuis `dj_event` (quelques requêtes SQL « INSERT … SELECT », sans boucle Kotlin).
 *  - [ensureConsistent] : appelé par StatsRepository avant chaque chargement ; ne fait un vrai travail qu'au premier appel
 *    du processus (compare le nombre de lectures des agrégats à celui de dj_event) ou si [dirty] est levé.
 *
 * Journalisation (catégorie STATS) : reconstruction (durée, volumes), dérive détectée, échec d'une mise à jour.
 */
@Singleton
class StatsAggregateWriter @Inject constructor(
    private val db: DjDatabase,
    private val eventDao: DjEventDao,
    private val dao: StatsAggregateDao,
    private val logger: DjLogger,
) {
    /** true = une mise à jour a échoué : reconstruire avant de relire. */
    @Volatile private var dirty = false

    /** true une fois la cohérence vérifiée dans ce processus. */
    @Volatile private var verifiedThisProcess = false

    /** Évite deux vérifications / reconstructions simultanées (le chargement de l'écran lance plusieurs lectures en parallèle). */
    private val consistencyMutex = Mutex()

    private fun isPlay(type: String) = type == "PLAYED_FULL" || type == "SKIPPED"

    private fun isImmediateReplay(e: DjEventEntity) =
        e.eventType == "SEEK_BACK" &&
                e.positionMs <= SessionConfig.IMMEDIATE_REPLAY_MAX_ARRIVAL_MS &&
                e.extraMs.toDouble() >= e.durationMs * SessionConfig.IMMEDIATE_REPLAY_MIN_JUMP_RATIO.toDouble()

    /** Répercute UN événement déjà enregistré dans les agrégats. Ne lève jamais d'exception. */
    suspend fun record(event: DjEventEntity) {
        try {
            val day = StatsDays.dayOf(event.timestamp)
            val play = isPlay(event.eventType)
            val replay = if (isImmediateReplay(event)) 1 else 0
            db.withTransaction {
                dao.ensureDay(day)
                dao.addToDay(
                    day = day,
                    playedFull = if (event.eventType == "PLAYED_FULL") 1 else 0,
                    skipped = if (event.eventType == "SKIPPED") 1 else 0,
                    seekBack = if (event.eventType == "SEEK_BACK") 1 else 0,
                    pausedLong = if (event.eventType == "PAUSED_LONG") 1 else 0,
                    favorited = if (event.eventType == "FAVORITED") 1 else 0,
                    immediateReplays = replay,
                    listenedMs = if (play) event.listenedMs else 0L,
                )
                if (play) {
                    dao.ensureDayHour(day, event.hourOfDay)
                    dao.incrementDayHour(day, event.hourOfDay)
                    dao.ensureSongDay(day, event.songId)
                    dao.addToSongDay(day, event.songId, event.listenedMs)
                }
                if (play || replay > 0) {
                    dao.ensureSong(event.songId)
                    dao.addToSong(event.songId, if (play) 1 else 0, replay, event.timestamp)
                }
            }
        } catch (e: Exception) {
            dirty = true
            logger.log(DjLogger.Category.STATS, "ERREUR mise à jour des agrégats (${e.message}) — reconstruction programmée avant la prochaine lecture")
        }
    }

    /** Vérifie (une fois par processus, ou si une mise à jour a échoué) que les agrégats reflètent dj_event ; sinon les reconstruit. */
    suspend fun ensureConsistent() {
        if (verifiedThisProcess && !dirty) return
        consistencyMutex.withLock {
            if (verifiedThisProcess && !dirty) return
            checkAndRebuild()
        }
    }

    private suspend fun checkAndRebuild() {
        val reason = when {
            dirty -> "une mise à jour précédente avait échoué"
            else -> {
                val events = eventDao.countPlaysInRange(0L, Long.MAX_VALUE)
                val aggregated = dao.totalPlays()
                if (events != aggregated) "dérive détectée (dj_event=$events lectures, agrégats=$aggregated)" else null
            }
        }
        if (reason != null) rebuildAll(reason) else logger.log(DjLogger.Category.STATS, "agrégats : cohérents avec dj_event (vérification au premier chargement du processus)")
        verifiedThisProcess = true
    }

    /** Efface puis recalcule les quatre tables depuis dj_event, dans une seule transaction. */
    suspend fun rebuildAll(reason: String) {
        logger.timed(DjLogger.Category.STATS, "reconstruction des agrégats") {
            logger.log(DjLogger.Category.STATS, "reconstruction des agrégats — raison : $reason")
            val tz = TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()
            db.withTransaction {
                dao.clearDaily(); dao.clearDayHour(); dao.clearSongDay(); dao.clearSong()
                dao.rebuildDaily(tz, SessionConfig.IMMEDIATE_REPLAY_MAX_ARRIVAL_MS, SessionConfig.IMMEDIATE_REPLAY_MIN_JUMP_RATIO)
                dao.rebuildDayHour(tz)
                dao.rebuildSongDay(tz)
                dao.rebuildSong(SessionConfig.IMMEDIATE_REPLAY_MAX_ARRIVAL_MS, SessionConfig.IMMEDIATE_REPLAY_MIN_JUMP_RATIO)
            }
            dirty = false
            logger.log(DjLogger.Category.STATS, "agrégats reconstruits : ${dao.countDays()} jour(s), ${dao.totalPlays()} lecture(s)")
        }
    }
}

/** Conversion horodatage → numéro de jour LOCAL (même règle partout : écriture, reconstruction, lecture). */
object StatsDays {
    fun dayOf(timestampMs: Long): Long =
        (timestampMs + TimeZone.getDefault().getOffset(timestampMs)) / 86_400_000L
}