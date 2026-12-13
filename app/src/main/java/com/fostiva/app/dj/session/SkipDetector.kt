package com.fostiva.app.dj.session

import com.fostiva.app.dj.data.entity.DjEventEntity
import com.fostiva.app.dj.data.repository.DjEventRepository
import com.fostiva.app.dj.stats.SessionConfig
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : capture d'événements PERMANENTE, quel que soit le mode de lecture
 * (Linéaire/Shuffle/Smart Shuffle/DJ IA) — voir PLAN_DJ_AI_Fostiva.md §0.1.
 *
 * Appelé depuis FostivaMediaService (observation seule, jamais de contrôle de la
 * lecture hors mode DJ IA). Un skip est détecté par comparaison position/durée au
 * moment de la transition — pas seulement par la raison de transition ExoPlayer, qui
 * peut être ambiguë selon la façon dont l'utilisateur a déclenché le changement.
 *
 * PAGE STATISTIQUES — [recordSeekBack] et [recordPauseLong] étaient déclarés en
 * commentaire dans DjEventEntity mais jamais réellement émis nulle part dans le
 * code avant cette page : voir FostivaMediaService.PlayerListener pour les deux
 * nouveaux points d'instrumentation (onPositionDiscontinuity / onIsPlayingChanged).
 *
 * CORRECTIF CRITIQUE (voir discussion — "les stats s'arrêtent de compter en
 * arrière-plan après un moment alors que la musique continue") : [scope]
 * utilisait `CoroutineScope(Dispatchers.IO)` SANS SupervisorJob. En coroutines,
 * un Job "normal" propage l'échec d'un enfant vers le PARENT et annule tout le
 * scope — donc si UNE SEULE insertion échouait (erreur SQLite transitoire,
 * pression mémoire pendant une longue session en arrière-plan, etc.), TOUS les
 * `scope.launch { }` suivants devenaient des no-op silencieux pour le reste du
 * cycle de vie du process, sans crash ni log visible. Un SupervisorJob isole
 * chaque lancement : l'échec d'un enregistrement n'affecte jamais les suivants.
 * Le try/catch autour de chaque corps de coroutine journalise l'erreur au lieu
 * de la laisser remonter silencieusement.
 */
@Singleton
class SkipDetector @Inject constructor(
    private val eventRepository: DjEventRepository,
    private val logger: DjLogger,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Fostiva — Page Statistiques : CORRECTIF doublon (voir aussi le correctif dans
    // FostivaMediaService.onMediaItemTransition, qui traite la cause racine). Filet
    // de sécurité supplémentaire : si un même (songId, position, durée) était
    // malgré tout soumis deux fois à quelques millisecondes d'intervalle — par
    // exemple depuis un autre point d'appel futur — on ignore le doublon plutôt
    // que de fausser silencieusement tous les compteurs de statistiques.
    @Volatile private var lastTransitionSignature: String? = null
    @Volatile private var lastTransitionAtMs: Long = 0L

    companion object {
        private const val DEDUP_WINDOW_MS = 2_000L
    }

    /**
     * À appeler à chaque transition de morceau (naturelle ou provoquée) et à chaque
     * pause prolongée. [wasNaturalEnd] = true si ExoPlayer a signalé une fin de
     * lecture normale (reason AUTO), false sinon (seek/next explicite).
     */
    fun recordTransition(
        previousSongId: Long?,
        positionMs: Long,
        durationMs: Long,
        wasNaturalEnd: Boolean,
        playbackMode: String,
        audioOutput: String,
        // PAGE STATISTIQUES : temps de lecture réel (voir DjEventEntity.listenedMs) et
        // horodatage réel de l'écoute (≠ maintenant pour une récupération après kill).
        listenedMs: Long = positionMs,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val songId = previousSongId ?: return
        if (durationMs <= 0L) return

        val signature = "$songId:$positionMs:$durationMs"
        val now = System.currentTimeMillis()
        if (signature == lastTransitionSignature && (now - lastTransitionAtMs) < DEDUP_WINDOW_MS) {
            logger.log(
                DjLogger.Category.EVENT,
                "transition dupliquée ignorée: song=$songId position=$positionMs/$durationMs " +
                        "(probable double callback onMediaItemTransition — voir FostivaMediaService)",
            )
            return
        }
        lastTransitionSignature = signature
        lastTransitionAtMs = now

        val ratio = positionMs.toFloat() / durationMs.toFloat()
        val eventType = if (wasNaturalEnd || ratio >= SessionConfig.FULL_LISTEN_RATIO_THRESHOLD) "PLAYED_FULL" else "SKIPPED"

        scope.launch {
            try {
                eventRepository.recordEvent(
                    buildEvent(
                        songId, eventType, positionMs, durationMs, playbackMode, audioOutput,
                        listenedMs = listenedMs.coerceAtLeast(0L), timestampMs = timestampMs,
                    ),
                )
                logger.log(DjLogger.Category.EVENT, "song=$songId type=$eventType ratio=${"%.2f".format(ratio)} écouté=${listenedMs}ms mode=$playbackMode")
            } catch (e: Exception) {
                logger.log(DjLogger.Category.EVENT, "ERREUR recordTransition(song=$songId): ${e.message}")
            }
        }
    }

    /**
     * PAGE STATISTIQUES — retour en arrière significatif (≥ [SessionConfig.MIN_SEEK_BACK_JUMP_MS],
     * déjà filtré par l'appelant). [seekJumpMs] = amplitude du saut (position avant − position
     * après), utilisé a posteriori pour distinguer un "replay immédiat" (voir §9 de la
     * relecture externe) d'un simple retour de quelques secondes en arrière.
     */
    fun recordSeekBack(
        songId: Long,
        positionMs: Long,
        durationMs: Long,
        seekJumpMs: Long,
        playbackMode: String,
        audioOutput: String,
    ) {
        if (durationMs <= 0L) return
        scope.launch {
            try {
                eventRepository.recordEvent(
                    buildEvent(songId, "SEEK_BACK", positionMs, durationMs, playbackMode, audioOutput, extraMs = seekJumpMs),
                )
                logger.log(DjLogger.Category.EVENT, "song=$songId type=SEEK_BACK saut=${seekJumpMs}ms mode=$playbackMode")
            } catch (e: Exception) {
                logger.log(DjLogger.Category.EVENT, "ERREUR recordSeekBack(song=$songId): ${e.message}")
            }
        }
    }

    /** [pauseDurationMs] = durée de la pause (≥ [SessionConfig.PAUSE_LONG_THRESHOLD_MS]), stockée dans extra_ms. */
    fun recordPauseLong(
        songId: Long,
        positionMs: Long,
        durationMs: Long,
        pauseDurationMs: Long,
        playbackMode: String,
        audioOutput: String,
    ) {
        scope.launch {
            try {
                eventRepository.recordEvent(
                    buildEvent(songId, "PAUSED_LONG", positionMs, durationMs, playbackMode, audioOutput, extraMs = pauseDurationMs),
                )
                logger.log(DjLogger.Category.EVENT, "song=$songId type=PAUSED_LONG durée=${pauseDurationMs}ms mode=$playbackMode")
            } catch (e: Exception) {
                logger.log(DjLogger.Category.EVENT, "ERREUR recordPauseLong(song=$songId): ${e.message}")
            }
        }
    }

    fun recordFavorite(songId: Long, positionMs: Long, durationMs: Long, playbackMode: String, audioOutput: String) {
        scope.launch {
            try {
                eventRepository.recordEvent(buildEvent(songId, "FAVORITED", positionMs, durationMs, playbackMode, audioOutput))
            } catch (e: Exception) {
                logger.log(DjLogger.Category.EVENT, "ERREUR recordFavorite(song=$songId): ${e.message}")
            }
        }
    }

    private fun buildEvent(
        songId: Long,
        eventType: String,
        positionMs: Long,
        durationMs: Long,
        playbackMode: String,
        audioOutput: String,
        extraMs: Long = 0L,
        listenedMs: Long = 0L,
        timestampMs: Long = System.currentTimeMillis(),
    ): DjEventEntity {
        val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val isWeekend = cal.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY || cal.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY
        return DjEventEntity(
            songId = songId,
            eventType = eventType,
            positionMs = positionMs,
            durationMs = durationMs,
            playbackMode = playbackMode,
            audioOutput = audioOutput,
            hourOfDay = hour,
            isWeekend = isWeekend,
            timestamp = timestampMs,
            extraMs = extraMs,
            listenedMs = listenedMs,
        )
    }
}