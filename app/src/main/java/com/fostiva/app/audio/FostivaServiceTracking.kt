package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.launch

/**
 * Fostiva — Service de lecture : suivi d'écoute d'un morceau (DJ IA, statistiques, récupération après arrêt brutal).
 *
 * DÉCOUPAGE de FostivaMediaService (voir discussion — fichier devenu trop gros) : code déplacé À L'IDENTIQUE,
 * transformé en fonctions d'extension de [FostivaMediaService]. L'état (champs) reste dans la classe du service ;
 * les champs concernés sont `internal` pour être lisibles ici.
 *  - ouverture / clôture d'un morceau suivi, temps réellement écouté ;
 *  - récupération d'un morceau resté ouvert lors d'un arrêt précédent du processus (DanglingTrackStore).
 */

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.currentTrackListenedMs(): Long {
    val since = trackPlayingSinceMs
    val running = if (since != null) android.os.SystemClock.elapsedRealtime() - since else 0L
    return (trackListenedAccumMs + running).coerceAtLeast(0L)
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.refreshTickPosition() {
    currentTickPositionMs = logicalPositionMs()
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.currentModeName(): String =
    if (djPlaybackController.isActive.value) "DJ_AI" else queueManager.currentShuffleMode.name

/** Démarre le suivi d'un nouveau morceau (appelé AVANT que le lecteur ne le reçoive). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.openTrack(songId: Long, durationMs: Long) {
    FostivaMediaService._trackEvents.tryEmit(TrackEvent.SongStarted(songId, repeated = false))   // minuteur « par morceaux »
    currentTrackSongId = songId
    currentTrackDurationMs = durationMs.coerceAtLeast(0L)
    currentTickPositionMs = 0L
    trackListenedAccumMs = 0L
    // Le lecteur est à l'arrêt pendant loadAndPlay() : le chronomètre démarrera à
    // onIsPlayingChanged(true). Dans le cas d'une réouverture en cours de lecture
    // (voir PlayerListener), il démarre tout de suite.
    trackPlayingSinceMs = if (player.isPlaying) android.os.SystemClock.elapsedRealtime() else null
    lastDanglingPersistAtMs = System.currentTimeMillis()
    if (currentTrackDurationMs > 0L) {
        danglingTrackStore.save(
            songId = songId,
            positionMs = 0L,
            durationMs = currentTrackDurationMs,
            playbackMode = currentModeName(),
            listenedMs = 0L,
        )
    }
}

/**
 * Clôture le morceau en cours et enregistre son dj_event. Idempotent.
 * [naturalEnd] = true : le morceau est allé au bout (position = durée).
 * [notifyDj] = false pour une clôture sans décision de l'utilisateur
 * (arrêt du service) : ne doit pas influencer l'apprentissage du DJ IA.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.closeCurrentTrack(positionMs: Long, naturalEnd: Boolean, notifyDj: Boolean = true) {
    val songId = currentTrackSongId ?: return
    lastClosedSongId = songId // v5.1 : conservé pour l'apprentissage des enchaînements (fin naturelle = déjà clôturé avant loadAndPlay)
    val durationMs = currentTrackDurationMs.takeIf { it > 0L }
        ?: logicalDurationMs().takeIf { it > 0L }
        ?: 0L
    val listenedMs = currentTrackListenedMs()
    currentTrackSongId = null
    currentTrackDurationMs = 0L
    trackListenedAccumMs = 0L
    trackPlayingSinceMs = null
    danglingTrackStore.clear()

    if (durationMs <= 0L) {
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.EVENT,
            "clôture ignorée: song=$songId sans durée connue",
        )
        return
    }
    val finalPositionMs = if (naturalEnd) durationMs else positionMs.coerceIn(0L, durationMs)
    djSkipDetector.recordTransition(
        previousSongId = songId,
        positionMs = finalPositionMs,
        durationMs = durationMs,
        wasNaturalEnd = naturalEnd,
        playbackMode = currentModeName(),
        audioOutput = "unknown",
        listenedMs = listenedMs,
    )
    // v5 (DJ IA prédictif) : la chronologie de séance est alimentée dans TOUS les modes ; un rejet
    // précoce (skip < 30 s et < 50 % du morceau) est retiré de la fenêtre de moyenne roulante.
    // Fait même quand notifyDj=false (arrêt du service) : c'est de la comptabilité de séance, pas de l'apprentissage.
    djPlaybackController.onTrackClosed(songId, listenedMs, durationMs, naturalEnd)
    if (notifyDj && djPlaybackController.isActive.value) {
        val ratio = finalPositionMs.toFloat() / durationMs.toFloat()
        val positive = naturalEnd || ratio >= com.fostiva.app.dj.stats.SessionConfig.FULL_LISTEN_RATIO_THRESHOLD
        appScope.launch { djPlaybackController.notifyOutcome(songId, positive = positive) }
        if (naturalEnd) djPlaybackController.onNaturalEndReached()
    }
}

/**
 * Fostiva — Page Statistiques : CORRECTIF D'ORIGINE. Si un instantané
 * "orphelin" existe (voir DanglingTrackStore) — c'est-à-dire qu'un morceau
 * était en cours lors du DERNIER arrêt et qu'aucune transition propre ne
 * l'a jamais clôturé — on synthétise l'événement de clôture manquant avec
 * la dernière position connue (au pire ~8s de retard, voir
 * DanglingTrackStore.PERSIST_INTERVAL_MS) plutôt que de perdre cette
 * écoute silencieusement. Sécurité : ignore un instantané de plus de 24h
 * (root DB déjà nettoyée entre-temps, ou donnée trop ancienne pour être
 * pertinente).
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.recoverDanglingTrackIfAny() {
    val dangling = danglingTrackStore.read() ?: run {
        djLogger.log(com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK, "Aucun morceau orphelin trouvé (dernier arrêt propre).")
        return
    }
    danglingTrackStore.clear()

    val ageMs = System.currentTimeMillis() - dangling.updatedAtMs
    if (ageMs > 24 * 3600_000L || dangling.durationMs <= 0L) {
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "Morceau orphelin ignoré (trop ancien ou invalide) : songId=${dangling.songId} âge=${ageMs}ms",
        )
        return
    }

    // Aucune écoute réelle au dernier instantané (kill dans les premières secondes, ou morceau
    // chargé sans jamais avoir joué) : rien à récupérer — évite un « play » fantôme à 0 s.
    if (dangling.listenedMs <= 0L) {
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "Morceau orphelin sans écoute réelle enregistrée (songId=${dangling.songId}) — rien à récupérer.",
        )
        return
    }
    djLogger.log(
        com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
        "⚠ RÉCUPÉRATION : songId=${dangling.songId} était en cours au moment de l'arrêt précédent " +
                "(position≈${dangling.positionMs}/${dangling.durationMs}ms, mode=${dangling.playbackMode}, " +
                "instantané vieux de ${ageMs}ms) — création d'un dj_event de clôture pour ne pas perdre cette écoute.",
    )
    djSkipDetector.recordTransition(
        previousSongId = dangling.songId,
        positionMs = dangling.positionMs,
        durationMs = dangling.durationMs,
        wasNaturalEnd = false,
        playbackMode = dangling.playbackMode,
        audioOutput = "unknown",
        listenedMs = dangling.listenedMs,
        // Horodatage de la dernière activité connue, pas celui du redémarrage (sinon l'écoute
        // serait comptée à la mauvaise heure du jour / au mauvais jour).
        timestampMs = dangling.updatedAtMs,
    )
}