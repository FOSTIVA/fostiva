package com.fostiva.app.dj.playback

import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.dj.analysis.DjReadiness
import com.fostiva.app.dj.data.repository.DjFeaturesRepository
import com.fostiva.app.dj.data.repository.DjGraphRepository
import com.fostiva.app.dj.memory.EpisodicMemory
import com.fostiva.app.dj.session.DjLookaheadConfig
import com.fostiva.app.dj.session.DjSessionController
import com.fostiva.app.dj.session.SessionWindowTracker
import com.fostiva.app.dj.session.UserSequenceStore
import com.fostiva.app.dj.util.DjLogger
import com.fostiva.app.i18n.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import javax.inject.Inject
import javax.inject.Singleton

sealed class DjToastEvent(val message: UiText) {
    /** "DJ IA prêt — transition en cours" : émis dès que prêt, PENDANT que le morceau en cours continue de jouer. */
    object Ready : DjToastEvent(UiText.res(R.string.toast_dj_ready))
    /** "DJ IA activé" : émis au moment où le DJ IA prend réellement la main. */
    object Activated : DjToastEvent(UiText.res(R.string.toast_dj_activated))
}

/**
 * Fostiva — DJ IA : POINT D'ENTRÉE UNIQUE du module v2 (RÉÉCRIT — prédictif par séance).
 *
 * ════════════════════════════════════════════════════════════════════
 * v2 — PRÉDICTION À 5 MORCEAUX, PAR TENDANCE DE SÉANCE (voir discussion)
 * ════════════════════════════════════════════════════════════════════
 * Cycle d'utilisation (voir PlayerViewModel) :
 *   1. [onSongStarted] / [onTrackClosed] : appelés par FostivaMediaService pour TOUT morceau, dans
 *      tous les modes → alimentent la chronologie de la séance ([SessionWindowTracker]).
 *   2. [takeOver] : active le DJ IA (une fois [isReady]).
 *   3. [predictNext] : appelé en boucle par PlayerViewModel jusqu'à avoir [DjLookaheadConfig.LOOKAHEAD_SIZE]
 *      prédictions dans le tampon. Chaque prédiction = moyenne roulante des
 *      [DjLookaheadConfig.WINDOW_SIZE] derniers morceaux de la séance, INCLUANT les prédictions déjà
 *      faites mais pas encore jouées. Début de séance : fenêtre de 1, 2, … puis 7 (jamais de morceau
 *      d'une séance précédente — voir [SessionWindowTracker]).
 *
 * MIXAGE : le DJ IA ne fait que CHOISIR le morceau suivant. Le mixage lui-même (DJ IA, file manuelle, playlists) est préparé
 * à l'avance, hors ligne, par dj/transition/ (TransitionManager → TransitionRenderer) puis joué par le lecteur UNIQUE de
 * FostivaMediaService : ce contrôleur n'en sait rien. L'ancien BeatSyncCrossfader (deux ExoPlayer, jamais branché) a été supprimé.
 */
@Singleton
class DjPlaybackController @Inject constructor(
    private val featuresRepository: DjFeaturesRepository,
    private val graphRepository: DjGraphRepository,
    private val sessionController: DjSessionController,
    private val songRepository: SongRepository,
    private val episodicMemory: EpisodicMemory,
    private val tracker: SessionWindowTracker,
    private val sequenceStore: UserSequenceStore,
    private val logger: DjLogger,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _toastEvents = MutableStateFlow<DjToastEvent?>(null)
    val toastEvents: StateFlow<DjToastEvent?> = _toastEvents

    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive

    /**
     * Verrou UNIQUE (singleton) de la section « prédire puis ajouter au tampon ». PlayerViewModel est instancié plusieurs fois
     * (page Lecture, détail playlist, FostivaApp) et chaque instance avait SA garde anti-concurrence : deux passages pouvaient donc
     * tourner en parallèle, prédire le même morceau (classement déterministe) et l'ajouter deux fois. Ce verrou, partagé par toutes
     * les instances, les met en file ; chaque passage relit alors le tampon à jour.
     */
    val topUpMutex = Mutex()

    private val recentExcludeIds: MutableList<Long> = mutableListOf()

    /** Morceaux que l'utilisateur a REJETÉS (retirés de la file / skippés tôt) : jamais reproposés dans cette session de l'app. */
    private val rejectedIds: MutableList<Long> = mutableListOf()

    /** Enchaînement A→B en cours d'écoute, en attente d'être confirmé ou annulé à la clôture de B. */
    private class PendingSequence(val prevId: Long?, val songId: Long, val manual: Boolean)
    @Volatile private var pending: PendingSequence? = null

    init {
        logger.log(
            DjLogger.Category.PLAYBACK,
            "DjPlaybackController v2 : prédiction ${DjLookaheadConfig.LOOKAHEAD_SIZE} morceaux à l'avance, moyenne roulante sur " +
                    "${DjLookaheadConfig.WINDOW_SIZE} morceaux de la séance (jouées + file manuelle + prédites), profondeur planificateur=${DjLookaheadConfig.PLANNER_DEPTH}",
        )
        // Réglages d'influence (personnalisation allégée) — tracés pour pouvoir relire une séance sans ouvrir le code.
        logger.log(
            DjLogger.Category.PERSONALIZATION,
            "Influence de l'historique : contexte de séance poids=${DjLookaheadConfig.SESSION_CONTEXT_WEIGHT} décroissance=${DjLookaheadConfig.SESSION_CONTEXT_DECAY} " +
                    "(${DjLookaheadConfig.SESSION_CONTEXT_SIZE} morceaux max), boost d'enchaînement utilisateur max=${DjLookaheadConfig.MAX_SEQUENCE_BOOST}, " +
                    "personnalisation apprise plafonnée à ±${com.fostiva.app.dj.analysis.DjModelConstants.PERSONALIZATION_MAX_RELATIVE_ADJUSTMENT} du score de base",
        )
    }

    @Volatile private var lastReadyLogged: Boolean? = null

    /**
     * Disponibilité du DJ IA (règle unique : [DjReadiness] — 70 % de la bibliothèque analysée OU 4 000 morceaux, et index à jour).
     * Journalisée à chaque CHANGEMENT d'état (pas à chaque appel : il est interrogé à chaque passage de remplissage du tampon).
     */
    suspend fun readiness(): DjReadiness.Status {
        val analyzed = featuresRepository.count()
        val indexed = graphRepository.indexedSongCount()
        val library = songRepository.getAllSongsByIdMap().values.count { !it.isMissing }
        val status = DjReadiness.evaluate(analyzed, indexed, library)
        if (lastReadyLogged != status.ready) {
            lastReadyLogged = status.ready
            logger.log(
                DjLogger.Category.PLAYBACK,
                "DISPONIBILITÉ DJ IA : ${if (status.ready) "AUTORISÉ" else "REFUSÉ (analyse insuffisante)"} — ${status.logLine()}",
            )
        }
        return status
    }

    suspend fun isReady(): Boolean = readiness().ready

    fun notifyReadyToast() { _toastEvents.value = DjToastEvent.Ready }

    // ── Suivi de séance (TOUS les modes) ──────────────────────────────

    /**
     * Un morceau vient de démarrer (n'importe quel mode). Non bloquant : le calcul/commit est asynchrone.
     * [previousSongId] = morceau qui jouait juste avant ; [fromManualQueue] = ce morceau sort de la file que
     * l'UTILISATEUR a construite (et non d'une liste, du shuffle ou du DJ IA).
     * L'enchaînement previous→songId est mémorisé et ne sera confirmé/annulé qu'à la clôture ([onTrackClosed]).
     */
    fun onSongStarted(songId: Long, previousSongId: Long? = null, fromManualQueue: Boolean = false) {
        // Le précédent n'est pertinent que s'il a été VRAIMENT écouté (un rejet précoce a déjà été retiré de la séance).
        val prevKept = previousSongId != null && tracker.allPlayed().lastOrNull() == previousSongId
        val newSession = tracker.onSongStarted(songId)
        val prev = if (prevKept && !newSession) previousSongId else null
        pending = PendingSequence(prev, songId, fromManualQueue)
        logger.log(
            DjLogger.Category.PERSONALIZATION,
            "onSongStarted(song=$songId) enchaînement ${prev ?: "∅"} → $songId (${if (fromManualQueue) "choisi MANUELLEMENT par l'utilisateur" else "automatique/liste"}) " +
                    "— en attente de la clôture pour confirmer ou annuler" +
                    (if (previousSongId != null && prev == null) " [précédent ignoré : ${if (newSession) "nouvelle séance" else "rejet précoce ou absent de la séance"}]" else ""),
        )
        scope.launch {
            try {
                if (newSession) sessionController.resetSession()
                sessionController.commitPlayed(songId)
            } catch (e: Exception) {
                logger.logError(DjLogger.Category.SESSION, "onSongStarted(song=$songId) : échec du commit de l'état de session", e)
            }
        }
    }

    /**
     * Un morceau vient d'être quitté (skip, fin, arrêt). Retire un rejet précoce de la fenêtre et RÉSOUT l'enchaînement :
     *  - rejet précoce → l'enchaînement précédent→B est remis à l'état normal (boost éventuel annulé, qu'il vienne d'un ajout
     *    manuel ou d'un motif répété par le DJ IA) ;
     *  - B choisi manuellement et écouté → boost de l'enchaînement (confirmation).
     */
    fun onTrackClosed(songId: Long, listenedMs: Long, durationMs: Long, naturalEnd: Boolean) {
        val early = tracker.onTrackClosed(songId, listenedMs, durationMs, naturalEnd)
        val p = pending
        if (p == null || p.songId != songId) return
        pending = null
        val a = p.prevId ?: return
        if (early) {
            sequenceStore.reject(a, songId, "rejet précoce (écouté ${listenedMs}ms)")
            if (!p.manual) {
                // B n'était pas un choix manuel (liste/DJ IA) : on apprend aussi un négatif de transition classique.
                scope.launch { runCatching { sessionController.notifyOutcome(songId, false) } }
            }
        } else if (p.manual) {
            sequenceStore.confirm(a, songId)
        }
    }

    /**
     * L'utilisateur a REJETÉ explicitement une proposition automatique (retrait de la file) : on annule tout boost
     * de [predecessorId]→[songId], on apprend un négatif (personnalisation + transition) et on ne la reproposera plus.
     */
    fun onAutoSongRejected(predecessorId: Long?, songId: Long, reason: String) {
        synchronized(rejectedIds) {
            rejectedIds.add(songId)
            while (rejectedIds.size > 60) rejectedIds.removeAt(0)
        }
        logger.log(DjLogger.Category.PERSONALIZATION, "proposition REJETÉE : $songId (précédée de ${predecessorId ?: "∅"}) — $reason")
        if (predecessorId != null) sequenceStore.reject(predecessorId, songId, reason)
        scope.launch { runCatching { sessionController.notifyOutcome(songId, false) } }
    }

    // ── Activation / prédiction ───────────────────────────────────────

    /** Active le DJ IA à partir du morceau en cours (le morceau continue de jouer sans coupure). */
    suspend fun takeOver(currentSongId: Long): Boolean {
        // Garde défensive : quel que soit l'appelant, l'activation est impossible sous le seuil d'analyse (voir DjReadiness).
        val status = readiness()
        if (!status.ready) {
            logger.logWarn(DjLogger.Category.PLAYBACK, "takeOver(currentSongId=$currentSongId) REFUSÉ — DJ IA non disponible : ${status.logLine()}")
            return false
        }
        logger.log(DjLogger.Category.PLAYBACK, "takeOver(currentSongId=$currentSongId) — séance=${tracker.allPlayed().size} morceau(x) joué(s)")
        sessionController.restoreOrStart()
        _isActive.value = true
        _toastEvents.value = DjToastEvent.Activated
        logger.log(DjLogger.Category.SESSION, "DJ IA activé (prédictions à venir via predictNext)")
        return true
    }

    /**
     * Prédit UN morceau de plus pour le tampon. [plannedAheadIds] = prédictions déjà dans le tampon
     * (dans l'ordre) ; elles font partie de la fenêtre. [extraExclude] = morceaux déjà dans la file.
     * Retourne null si le DJ IA n'est pas actif.
     */
    suspend fun predictNext(
        plannedAheadIds: List<Long>,
        extraExclude: Set<Long>,
        fallbackCurrentId: Long?,
        queuedManualIds: List<Long> = emptyList(),
    ): Song? {
        if (!_isActive.value) return null
        val t0 = System.currentTimeMillis()
        val played = tracker.allPlayed().ifEmpty { listOfNotNull(fallbackCurrentId) }   // chronologie courte (profil), distincte de sessionPlayed (exclusion)
        // La fenêtre de moyenne = ce qui a été JOUÉ (y compris les morceaux ajoutés à la main) + les morceaux que
        // l'utilisateur a déjà mis en file (ils passeront avant la prochaine prédiction) + les prédictions déjà faites
        // (chaînées : n+2 se base sur n et n+1…). Une proposition retirée de la file n'y figure donc plus jamais.
        val ahead = queuedManualIds + plannedAheadIds
        val timeline = played + ahead
        val window = timeline.takeLast(DjLookaheadConfig.WINDOW_SIZE)
        val aheadInWindow = ahead.size.coerceAtMost(window.size)
        val playedInWindow = window.size - aheadInWindow
        val manualInWindow = (aheadInWindow - plannedAheadIds.size).coerceAtLeast(0)
        logger.log(
            DjLogger.Category.PLAYBACK,
            "predictNext — prédiction n°${plannedAheadIds.size + 1}/${DjLookaheadConfig.LOOKAHEAD_SIZE} : fenêtre roulante de ${window.size} " +
                    "($playedInWindow jouée(s) + $manualInWindow en file manuelle + ${aheadInWindow - manualInWindow} prédite(s)) = " +
                    "${window.mapIndexed { i, id -> if (i < playedInWindow) "▶$id" else if (i < playedInWindow + manualInWindow) "♪$id" else "→$id" }}",
        )
        // EXCLUSIONS. Règle « aucune répétition dans la séance » : tous les morceaux déjà lancés dans la séance d'écoute en cours
        // (tracker.sessionPlayed, du plus ancien au plus récent) sont exclus des choix AUTOMATIQUES — avant : seulement les 40 derniers.
        // Les morceaux de la file, les prédictions en attente et les rejets restent exclus quoi qu'il arrive.
        val sessionPlayed = tracker.sessionPlayed()
        val baseExclude = HashSet<Long>().apply {
            addAll(extraExclude); addAll(plannedAheadIds); addAll(recentExcludeIds)
            synchronized(rejectedIds) { addAll(rejectedIds) }
        }

        // Une tentative complète (classement DJ IA, filet « candidat supprimé/manquant », repli aléatoire) avec une exclusion donnée.
        suspend fun attempt(exclude: HashSet<Long>): Song? {
            // Le classement écarte déjà les morceaux supprimés ou « manquants » ; ceci est un 2e filet : si un candidat
            // n'est plus utilisable (supprimé juste avant, fichier marqué manquant), on l'exclut et on prédit à nouveau.
            var chosen = sessionController.predictNext(timeline, ahead, exclude)
            var resolved: Song? = null
            var retries = 0
            while (chosen != null) {
                val s = songRepository.findById(chosen.songId)
                if (s != null && !s.isMissing) { resolved = s; break }
                logger.logWarn(
                    DjLogger.Category.PLAYBACK,
                    "predictNext : candidat ${chosen.songId} ${if (s == null) "SUPPRIMÉ de la bibliothèque" else "marqué MANQUANT (fichier introuvable)"} — écarté, nouvelle prédiction (${retries + 1}/$MAX_UNAVAILABLE_RETRIES)",
                )
                exclude.add(chosen.songId)
                if (++retries >= MAX_UNAVAILABLE_RETRIES) break
                chosen = sessionController.predictNext(timeline, ahead, exclude)
            }
            return if (resolved != null) {
                resolved
            } else if (chosen != null) {
                logger.log(DjLogger.Category.PLAYBACK, "predictNext : aucun candidat utilisable après $retries essai(s) — abandon")
                null
            } else {
                // Aucun candidat (morceaux de la fenêtre pas encore indexés, ou tout est exclu) : repli aléatoire, pour ne jamais laisser le tampon vide.
                val fallback = songRepository.getAllSongsByIdMap().values.filter { !it.isMissing && it.id !in exclude }.randomOrNull()
                logger.log(
                    DjLogger.Category.PLAYBACK,
                    "predictNext : aucun candidat DJ IA pour la fenêtre $window — repli ALÉATOIRE → ${fallback?.let { "'${it.title}'" } ?: "rien"}",
                )
                fallback
            }
        }

        // Niveaux de relâchement : d'abord TOUTE la séance exclue ; si plus rien n'est disponible (petite bibliothèque entièrement
        // écoutée), on réautorise les morceaux les PLUS ANCIENS en ne gardant exclus que les plus récents (moitié, quart, 10, 3, 1).
        val keepLevels = listOf(sessionPlayed.size, sessionPlayed.size / 2, sessionPlayed.size / 4, 10, 3, 1)
            .filter { it in 1..sessionPlayed.size }.distinct()
            .ifEmpty { listOf(0) }
        var song: Song? = null
        for ((index, keep) in keepLevels.withIndex()) {
            val exclude = HashSet<Long>(baseExclude).apply { addAll(sessionPlayed.takeLast(keep)) }
            if (index == 0) {
                logger.log(DjLogger.Category.PLAYBACK, "predictNext — exclusion : ${sessionPlayed.size} morceau(x) de la séance + ${baseExclude.size} (file, prédictions, rejets)")
            } else {
                logger.logWarn(
                    DjLogger.Category.PLAYBACK,
                    "predictNext — plus aucun morceau disponible hors séance : réautorisation des plus anciens (exclusion réduite aux $keep plus récents sur ${sessionPlayed.size})",
                )
            }
            song = attempt(exclude)
            if (song != null) break
        }
        if (song != null) pushExclude(song.id)
        logger.log(
            DjLogger.Category.PLAYBACK,
            "predictNext terminé en ${System.currentTimeMillis() - t0}ms → ${song?.let { "${it.id} '${it.title}' — ${it.artist}" } ?: "aucun morceau"}",
        )
        return song
    }

    /** Fin naturelle d'un morceau : rien à faire (le mixage est géré par FostivaMediaService via dj/transition/). Conservé pour compatibilité. */
    private companion object {
        /** Nombre maximal de nouvelles prédictions quand un candidat est supprimé / manquant. */
        const val MAX_UNAVAILABLE_RETRIES = 3
    }

    fun onNaturalEndReached() = Unit

    suspend fun notifyOutcome(songId: Long, positive: Boolean) = sessionController.notifyOutcome(songId, positive)

    suspend fun runMaintenanceIfDue() = episodicMemory.detectDormantAffinities()

    fun stop() {
        if (_isActive.value) logger.log(DjLogger.Category.SESSION, "DJ IA désactivé (stop)")
        _isActive.value = false
    }

    private fun pushExclude(songId: Long) {
        recentExcludeIds.add(songId)
        if (recentExcludeIds.size > 40) recentExcludeIds.removeAt(0)
    }

    /** Morceaux déjà lancés dans la séance d'écoute en cours (du plus ancien au plus récent) — pour les repli aléatoires. */
    fun sessionPlayedIds(): List<Long> = tracker.sessionPlayed()

    fun consumeToast(): DjToastEvent? {
        val value = _toastEvents.value
        _toastEvents.value = null
        return value
    }
}