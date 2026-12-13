package com.fostiva.app.timer

import android.content.Context
import android.os.SystemClock
import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.audio.MediaServiceConnection
import com.fostiva.app.audio.TrackEvent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Minuteur d'arrêt : coupe la musique (FONDU de volume sur 3 s puis PAUSE) selon DEUX
 * critères, indépendants et combinables :
 *   - la DURÉE (temps choisi écoulé) ;
 *   - le NOMBRE DE MORCEAUX À SUIVRE (v2) : N = nombre de morceaux qui passent APRÈS celui en cours ;
 *     la musique s'arrête à la fin du N-ième (N = 0 : à la fin du morceau en cours).
 * Si les deux sont définis, le PREMIER atteint coupe la musique et annule l'autre. Rien ne démarre
 * avant l'appui sur « Démarrer » (le compteur de morceaux part du morceau en cours à cet instant).
 *
 * ════════════════════════════════════════════════════════════════════
 * CHOIX DE CONCEPTION
 * ════════════════════════════════════════════════════════════════════
 *
 * 1. SINGLETON (et non un état de PlayerScreen/ViewModel) :
 *    FostivaApp (ui) affiche PlayerScreen via `when (selectedTab)` — l'écran quitte donc la
 *    composition dès qu'on change d'onglet. Le minuteur vit tant que le processus vit ; l'écran
 *    Lecture ne fait que l'observer. Quand l'utilisateur retire l'app du multitâche, le service
 *    de lecture survit (voir FostivaMediaService.onTaskRemoved) et le minuteur avec lui : même
 *    processus.
 *
 * 2. ÉCHÉANCE ABSOLUE ([SystemClock.elapsedRealtime]) : `delay()` s'appuie sur l'horloge « uptime »
 *    qui s'arrête pendant le sommeil profond. On stocke donc l'instant de fin et on recalcule le
 *    temps restant à chaque réveil. Si le réveil a du retard, c'est loggé (« retard=…ms »).
 *
 * 3. AFFICHAGE EN MINUTES, ARRONDI AU-DESSUS (jamais de secondes — « informer, pas stresser »).
 *    La boucle ne se réveille qu'à chaque changement de minute.
 *
 * 4. COUPURE : [FostivaMediaService.fadeOutAndPause] — fondu de [FADE_MS] ms sur le volume local
 *    puis pause via [FostivaMediaService.pause] (hook CAST inclus : l'enceinte reçoit l'ordre de
 *    pause). Si une enceinte réseau est active, le service fait une pause directe (le volume local
 *    y est déjà à 0, un fondu serait inaudible — voir le KDoc du service).
 *    Repli sur [MediaServiceConnection.pause] si l'instance du service est absente.
 *
 * 5. PERSISTANCE (voir discussion) : l'échéance est écrite dans SharedPreferences (date réelle,
 *    car elapsedRealtime n'a pas de sens d'un processus à l'autre après un redémarrage de
 *    l'appareil). [restoreIfAny] est appelé par FostivaApp.onCreate → le minuteur est relancé dès le
 *    démarrage du processus, PAS seulement quand on ouvre la page Lecture.
 *    LIMITE À CONNAÎTRE : si Android tue le processus, le service de lecture (même processus)
 *    meurt aussi et la musique s'arrête de toute façon ; le système ne le relance (START_STICKY)
 *    qu'à vide. La persistance sert donc surtout si une lecture est relancée dans le nouveau
 *    processus (touche média Bluetooth, Android Auto…) avant l'échéance : le minuteur la coupera.
 *    Un minuteur déjà échu pendant que le processus était mort est simplement abandonné (loggé).
 *
 * 6. CRITÈRE « MORCEAUX » (v2) — voir [onTrackEvent] et [armEndWatch] :
 *    - Chaque DÉMARRAGE de morceau signalé par le service ([FostivaMediaService.trackEvents]) décrémente
 *      le compteur : suivant (⏭), saut dans la file, enchaînement naturel ET répétition d'un morceau
 *      comptent chacun pour un morceau. Le compteur ne descend pas sous 0 : si l'utilisateur passe au
 *      morceau suivant alors que le dernier était déjà armé, le nouveau morceau devient « le dernier ».
 *    - Quand le compteur vaut 0, le morceau en cours est le dernier : on surveille son temps restant et
 *      on lance le MÊME fondu que le minuteur de durée ([FADE_MS]) pour que la pause tombe juste avant
 *      la fin du morceau, sans jamais laisser démarrer le suivant. Si le morceau a moins de temps
 *      restant que le fondu, le fondu est raccourci.
 *    - Si la file se termine avant d'atteindre la limite (événement [TrackEvent.QueueEnded]), la
 *      musique s'arrête d'elle-même : le minuteur est simplement terminé (loggé).
 *    - Le compteur de morceaux n'est PAS persisté (la file ne survit pas à un redémarrage du processus) ;
 *      seule la durée l'est (point 5).
 *
 * Tout est tracé dans [SleepTimerLog] (catégorie TIMER du fichier de log commun).
 */
@Singleton
class SleepTimerManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: MediaServiceConnection,
    private val log: SleepTimerLog,
) {

    /**
     * @property isActive          un minuteur est en cours (critère durée et/ou critère morceaux)
     * @property totalMs           durée choisie au démarrage (0 si pas de critère durée)
     * @property remainingMinutes  temps restant en minutes, ARRONDI AU-DESSUS (0 si pas de critère durée)
     * @property endAtElapsedMs    échéance en [SystemClock.elapsedRealtime] (0 si pas de critère durée)
     * @property hasTime           le critère DURÉE est actif
     * @property songsLeft         null = critère MORCEAUX inactif ; sinon nombre de morceaux qui doivent
     *                             encore démarrer après celui en cours (0 = le morceau en cours est le dernier)
     */
    data class State(
        val isActive: Boolean = false,
        val totalMs: Long = 0L,
        val remainingMinutes: Int = 0,
        val endAtElapsedMs: Long = 0L,
        val hasTime: Boolean = false,
        val songsLeft: Int? = null,
    ) {
        companion object { val Inactive = State() }
    }

    companion object {
        /** Durée minimale : 1 minute. */
        const val MIN_MS = 60_000L

        /** Durée maximale : 23 h 59 (limite des deux molettes heures/minutes). */
        const val MAX_MS = (23 * 60 + 59) * 60_000L

        /** Durée du fondu de volume avant la pause. */
        const val FADE_MS = 3_000L

        /** Nombre maximal de morceaux à suivre (deux molettes dizaines/unités : 00 à 99). */
        const val MAX_SONGS = 99

        /** Marge avant la fin du morceau pour lancer la coupure si le service ne peut pas la calculer. */
        private const val END_MARGIN_MS = 1_000L

        private const val MINUTE_MS = 60_000L

        /** Marge ajoutée au réveil pour passer proprement sous la frontière de minute. */
        private const val WAKE_MARGIN_MS = 20L

        private const val PREFS = "fostiva_sleep_timer"
        private const val KEY_END_EPOCH = "end_epoch_ms"
        private const val KEY_TOTAL = "total_ms"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val _state = MutableStateFlow(State.Inactive)
    val state: StateFlow<State> = _state.asStateFlow()

    private var countdownJob: Job? = null
    /** Écoute des événements de morceau ([TrackEvent]) — actif seulement avec le critère morceaux. */
    private var eventJob: Job? = null
    /** Surveillance du temps restant du DERNIER morceau (compteur à 0). */
    private var endWatchJob: Job? = null
    private var restored = false

    init {
        log.banner("SleepTimerManager créé — minuteur inactif (restauration éventuelle à suivre)")
    }

    // ── API publique ──────────────────────────────────────────────────

    /**
     * Démarre (ou REMPLACE) le minuteur. [durationMs] = 0 : pas de critère durée. [songsToFollow] = null :
     * pas de critère morceaux ; 0 = arrêt à la fin du morceau en cours. Au moins un des deux est requis.
     * [source] = d'où vient l'ordre (« roues », « proposition_10min »…), pour le log.
     */
    fun start(durationMs: Long, songsToFollow: Int?, source: String) {
        val hasTime = durationMs > 0L
        val songs = songsToFollow?.coerceIn(0, MAX_SONGS)
        if (!hasTime && songs == null) {
            log.w("Start", "ignoré — ni durée ni nombre de morceaux fournis (source=$source)")
            return
        }
        val clamped = if (hasTime) durationMs.coerceIn(MIN_MS, MAX_MS) else 0L
        if (hasTime && clamped != durationMs) {
            log.w("Start", "durée demandée ${durationMs}ms hors bornes [$MIN_MS ; $MAX_MS] → ramenée à ${clamped}ms")
        }
        if (songs != null && songs != songsToFollow) {
            log.w("Start", "nombre de morceaux demandé $songsToFollow hors bornes [0 ; $MAX_SONGS] → ramené à $songs")
        }

        val previous = _state.value
        cancelJobs()

        val now = SystemClock.elapsedRealtime()
        val endAt = now + clamped
        val ps = FostivaMediaService.playbackState.value

        log.section("Démarrage du minuteur")
        log.i(
            "Start",
            "critère durée=${if (hasTime) "${formatTimerHm(ceilMinutes(clamped))} (${clamped}ms)" else "aucun"} " +
                    "critère morceaux=${describeSongs(songs)} source=$source " +
                    "remplace_un_minuteur_actif=${previous.isActive}" +
                    (if (previous.isActive) " (avant : ${describe(previous)})" else "") +
                    " | lecture: état=${ps::class.simpleName} isPlaying=${ps.isPlaying} morceau='${ps.currentSong?.title}'",
        )

        _state.value = State(
            isActive = true,
            totalMs = clamped,
            remainingMinutes = if (hasTime) ceilMinutes(clamped) else 0,
            endAtElapsedMs = if (hasTime) endAt else 0L,
            hasTime = hasTime,
            songsLeft = songs,
        )

        if (hasTime) {
            persist(endEpochMs = System.currentTimeMillis() + clamped, totalMs = clamped)
            countdownJob = scope.launch { runCountdown(endAt, clamped) }
        } else {
            clearPersisted()
        }
        if (songs != null) startSongTracking(songs)
    }

    /** Annule le minuteur en cours (sans toucher à la lecture). [reason] = raison, pour le log. */
    fun cancel(reason: String) {
        val current = _state.value
        if (!current.isActive) {
            log.i("Cancel", "ignoré — aucun minuteur actif (raison=$reason)")
            return
        }
        cancelJobs()
        _state.value = State.Inactive
        clearPersisted()
        log.i("Cancel", "minuteur annulé (raison=$reason) — état avant annulation : ${describe(current)}")
    }

    /**
     * Relance un minuteur persisté (appelé par FostivaApp.onCreate, donc à CHAQUE démarrage de
     * processus). Sans effet s'il n'y a rien de persisté ou si un minuteur tourne déjà.
     */
    fun restoreIfAny() {
        if (restored) return
        restored = true

        val endEpoch = prefs.getLong(KEY_END_EPOCH, 0L)
        val total = prefs.getLong(KEY_TOTAL, 0L)
        if (endEpoch <= 0L || total <= 0L) {
            log.i("Restore", "aucun minuteur persisté")
            return
        }
        if (_state.value.isActive) {
            log.w("Restore", "un minuteur tourne déjà → restauration ignorée")
            return
        }

        val remaining = endEpoch - System.currentTimeMillis()
        log.section("Restauration du minuteur persisté")
        when {
            remaining <= 0L -> {
                log.i(
                    "Restore",
                    "minuteur échu depuis ${-remaining}ms pendant que le processus était arrêté " +
                            "(durée choisie ${formatTimerHm(ceilMinutes(total))}) → abandonné, rien à couper",
                )
                clearPersisted()
            }
            remaining > MAX_MS + MINUTE_MS -> {
                log.w("Restore", "échéance incohérente (reste ${remaining}ms > max) — horloge modifiée ? → abandonné")
                clearPersisted()
            }
            else -> {
                val endAt = SystemClock.elapsedRealtime() + remaining
                val ps = FostivaMediaService.playbackState.value
                _state.value = State(
                    isActive = true,
                    totalMs = total,
                    remainingMinutes = ceilMinutes(remaining),
                    endAtElapsedMs = endAt,
                    hasTime = true,
                )
                log.i(
                    "Restore",
                    "minuteur relancé — reste ≈${formatTimerHm(ceilMinutes(remaining))} (${remaining}ms) " +
                            "sur ${formatTimerHm(ceilMinutes(total))} (critère durée seul : le compteur de morceaux n'est pas persisté) " +
                            "| lecture: état=${ps::class.simpleName} isPlaying=${ps.isPlaying}",
                )
                countdownJob = scope.launch { runCountdown(endAt, total) }
            }
        }
    }

    // ── Décompte ──────────────────────────────────────────────────────

    private suspend fun runCountdown(endAt: Long, totalMs: Long) {
        var lastMinutes = -1
        while (true) {
            val remaining = endAt - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break

            val minutes = ceilMinutes(remaining)
            if (minutes != lastMinutes) {
                lastMinutes = minutes
                _state.value = _state.value.copy(remainingMinutes = minutes)
                // Log « utile » seulement (toutes les 5 min, puis chaque minute sur la fin).
                if (minutes <= 5 || minutes % 5 == 0) {
                    log.i("Tick", "reste ≈$minutes min (affiché ${formatTimerHm(minutes)})")
                }
            }

            // Prochain réveil = quand le temps restant passe sous la frontière de la minute
            // inférieure. Pour la dernière minute, c'est l'échéance elle-même.
            val untilNextChange = remaining - (minutes - 1) * MINUTE_MS
            delay(untilNextChange + WAKE_MARGIN_MS)
        }
        stopMusic(
            cause = "durée écoulée",
            detail = "durée choisie=${formatTimerHm(ceilMinutes(totalMs))} retard=${SystemClock.elapsedRealtime() - endAt}ms",
            fadeMs = FADE_MS,
        )
    }

    // ── Critère « morceaux » ──────────────────────────────────────────

    private fun startSongTracking(initialLeft: Int) {
        // Abonnement AVANT tout : Main.immediate démarre le collecteur tout de suite, aucun événement n'est manqué.
        eventJob = scope.launch { FostivaMediaService.trackEvents.collect { onTrackEvent(it) } }
        if (initialLeft == 0) {
            log.i("Songs", "N=0 → le morceau en cours est le dernier")
            armEndWatch("morceau en cours")
        } else {
            log.i("Songs", "compte à rebours : $initialLeft morceau(x) à suivre après le morceau en cours")
        }
    }

    private fun onTrackEvent(event: TrackEvent) {
        val current = _state.value
        val left = current.songsLeft ?: return
        when (event) {
            is TrackEvent.SongStarted -> {
                val newLeft = (left - 1).coerceAtLeast(0)
                _state.value = current.copy(songsLeft = newLeft)
                log.i(
                    "Songs",
                    "morceau démarré id=${event.songId} répétition=${event.repeated} : à suivre $left → $newLeft" +
                            (if (left == 0) " (limite déjà atteinte : ce morceau devient le dernier)" else ""),
                )
                if (newLeft == 0) armEndWatch("id=${event.songId}") else endWatchJob?.cancel()
            }
            TrackEvent.QueueEnded -> {
                log.i(
                    "Songs",
                    "la file s'est terminée avant la limite (à suivre restant : $left) → la musique s'est arrêtée d'elle-même, minuteur terminé",
                )
                finishWithoutCut("file terminée")
            }
        }
    }

    /**
     * Le morceau en cours est le DERNIER : surveille son temps restant et lance la coupure (même fondu que
     * le minuteur de durée) juste avant sa fin. Ne déclenche que pendant la lecture : en pause, on attend.
     */
    private fun armEndWatch(label: String) {
        endWatchJob?.cancel()
        endWatchJob = scope.launch {
            log.i("Songs", "dernier morceau armé ($label) : coupure avec fondu juste avant sa fin")
            while (true) {
                val service = FostivaMediaService.instance
                val playing = FostivaMediaService.playbackState.value.isPlaying
                val remaining = service?.currentSongRemainingMs() ?: -1L
                val lead = service?.songEndCutLeadMs(FADE_MS) ?: (FADE_MS + END_MARGIN_MS)
                if (playing && remaining in 0..lead) {
                    stopMusic(
                        cause = "fin du dernier morceau",
                        detail = "reste ${remaining}ms dans le morceau (seuil ${lead}ms)",
                        fadeMs = (remaining - 250L).coerceIn(300L, FADE_MS),
                    )
                    return@launch
                }
                delay(if (!playing || remaining < 0L) 1_000L else (remaining - lead).coerceIn(50L, 1_000L))
            }
        }
    }

    // ── Coupure ───────────────────────────────────────────────────────

    /** Coupe la musique (fondu [fadeMs] puis pause), termine le minuteur (les DEUX critères). */
    private fun stopMusic(cause: String, detail: String, fadeMs: Long) {
        val service = FostivaMediaService.instance
        val ps = FostivaMediaService.playbackState.value
        val before = _state.value

        log.section("Minuteur déclenché")
        log.i(
            "Expiry",
            "cause=$cause ($detail) | état avant: ${describe(before)} | " +
                    "service=${if (service != null) "présent" else "ABSENT"} " +
                    "état=${ps::class.simpleName} isPlaying=${ps.isPlaying} morceau='${ps.currentSong?.title}'",
        )

        // Le premier critère atteint annule l'autre (jobs, état, persistance) AVANT la coupure.
        cancelJobs()
        _state.value = State.Inactive
        clearPersisted()

        try {
            if (ps.isPlaying) {
                if (service != null) {
                    val faded = service.fadeOutAndPause(fadeMs)
                    log.i(
                        "Expiry",
                        if (faded) "fondu de ${fadeMs}ms lancé, pause à la fin (FostivaMediaService.fadeOutAndPause)"
                        else "pause directe effectuée par le service (cast actif ou lecture déjà arrêtée — détails dans les logs PLAYBACK)",
                    )
                } else {
                    connection.pause()
                    log.w("Expiry", "service absent → pause directe via MediaServiceConnection (repli, sans fondu)")
                }
            } else {
                log.i("Expiry", "la lecture n'était déjà plus en cours → rien à couper")
            }
        } catch (e: Exception) {
            log.e("Expiry", "échec de la coupure (fondu/pause)", e)
        }
        log.i("Expiry", "minuteur remis à l'état inactif (jobs arrêtés, persistance effacée)")

        // Preuve dans le log que la coupure a bien eu lieu : relue APRÈS la fin du fondu.
        scope.launch {
            delay(fadeMs + 1_500L)
            val after = FostivaMediaService.playbackState.value
            log.i("Expiry", "vérification +${fadeMs + 1_500L}ms : état=${after::class.simpleName} isPlaying=${after.isPlaying}")
            if (after.isPlaying) log.w("Expiry", "la lecture est ENCORE en cours après le fondu + la pause")
        }
    }

    /** Fin du minuteur sans rien couper (la musique s'est arrêtée seule). */
    private fun finishWithoutCut(reason: String) {
        cancelJobs()
        _state.value = State.Inactive
        clearPersisted()
        log.i("Songs", "minuteur terminé sans coupure ($reason) — jobs arrêtés, persistance effacée")
    }

    private fun cancelJobs() {
        countdownJob?.cancel(); countdownJob = null
        eventJob?.cancel(); eventJob = null
        endWatchJob?.cancel(); endWatchJob = null
    }

    private fun describeSongs(songs: Int?): String = when (songs) {
        null -> "aucun"
        0 -> "0 (arrêt à la fin du morceau en cours)"
        else -> "$songs morceau(x) à suivre"
    }

    private fun describe(s: State): String =
        "durée=${if (s.hasTime) "≈${s.remainingMinutes} min restantes sur ${formatTimerHm(ceilMinutes(s.totalMs))}" else "aucune"}, " +
                "morceaux=${describeSongs(s.songsLeft)}"

    // ── Persistance ───────────────────────────────────────────────────

    private fun persist(endEpochMs: Long, totalMs: Long) {
        runCatching {
            prefs.edit().putLong(KEY_END_EPOCH, endEpochMs).putLong(KEY_TOTAL, totalMs).apply()
        }.onSuccess {
            log.i("Persist", "échéance enregistrée (epoch=$endEpochMs, durée=${totalMs}ms)")
        }.onFailure {
            log.e("Persist", "échec de l'enregistrement de l'échéance (le minuteur marche mais ne survivra pas à un redémarrage du processus)", it)
        }
    }

    private fun clearPersisted() {
        runCatching { prefs.edit().remove(KEY_END_EPOCH).remove(KEY_TOTAL).apply() }
            .onFailure { log.e("Persist", "échec de l'effacement de l'échéance persistée", it) }
    }

    private fun ceilMinutes(ms: Long): Int = ((ms + MINUTE_MS - 1) / MINUTE_MS).toInt()
}

/** « 1:05 », « 0:45 », « 12:00 » — heures:minutes, sans secondes, sans zéro de tête sur les heures. */
fun formatTimerHm(totalMinutes: Int): String {
    val safe = totalMinutes.coerceAtLeast(0)
    return "${safe / 60}:${(safe % 60).toString().padStart(2, '0')}"
}