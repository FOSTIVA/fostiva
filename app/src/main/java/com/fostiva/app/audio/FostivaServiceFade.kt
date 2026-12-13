package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Fostiva — Service de lecture : fondu de sortie (minuteur d'arrêt) et annulation d'un fondu.
 *
 * DÉCOUPAGE de FostivaMediaService : les trois fonctions publiques (fadeOutAndPause, currentSongRemainingMs,
 * songEndCutLeadMs) restent dans le service sous leur nom, et délèguent ici à des fonctions d'extension
 * (doFadeOutAndPause, remainingMsOfCurrentSong, endCutLeadMs) — leurs appelants ne changent pas.
 */

/**
 * Fostiva — Minuteur d'arrêt : baisse progressivement le volume du lecteur sur [durationMs]
 * (30 paliers, courbe quadratique : la fin du fondu est douce, sans « coupure »), puis met en
 * PAUSE via [pause] (donc hook CAST inclus) et RESTAURE le volume d'origine.
 *
 * CAS PARTICULIER — ENCEINTE RÉSEAU ACTIVE (CastStatus ≠ Idle) : le volume ExoPlayer est déjà à
 * 0 (le son sort de l'enceinte, voir le callback mute de CastBridge), un fondu local serait
 * donc INAUDIBLE. On fait alors une pause directe (loggée). Fondu sur l'enceinte elle-même =
 * lire puis restaurer son volume via UPnP, avec le risque de la laisser muette si la
 * restauration échoue : non fait sans accord explicite.
 *
 * Un appui sur play/pause pendant le fondu l'annule proprement ([cancelFade]).
 *
 * @return true si un fondu a été lancé, false si pause directe
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.doFadeOutAndPause(durationMs: Long = 3_000L): Boolean {
    val log = { msg: String ->
        djLogger.log(com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK, "[Fondu] $msg")
    }

    val castStatus = castBridge.castStatus.value
    if (castStatus !is com.fostiva.app.cast.CastStatus.Idle) {
        log("cast actif (${castStatus::class.simpleName}) → volume local déjà à 0, fondu inaudible : pause directe")
        pause()
        return false
    }
    if (!player.isPlaying) {
        log("lecture déjà arrêtée → pause directe sans fondu")
        pause()
        return false
    }

    cancelFade("nouveau fondu demandé")
    // Une rampe de sortie du fondu classique (fin de morceau) peut déjà avoir baissé le volume : on l'abandonne
    // et on restaure le volume AVANT de le mémoriser, sinon il resterait bas après la pause.
    classicFader.cancelAll(restore = true, reason = "minuteur d'arrêt (fondu manuel prioritaire)")
    fadeBaseVolume = player.volume
    log("début — durée=${durationMs}ms volumeInitial=$fadeBaseVolume morceau='${FostivaMediaService._playbackState.value.currentSong?.title}'")

    fadeJob = mainScope.launch {
        val steps  = 30
        val stepMs = (durationMs / steps).coerceAtLeast(10L)
        for (i in 1..steps) {
            if (!player.isPlaying) {
                // Le morceau a pris fin / la lecture s'est arrêtée toute seule pendant le fondu.
                fadeJob = null
                player.volume = fadeBaseVolume
                log("interrompu au palier $i/$steps : la lecture s'est arrêtée d'elle-même — volume restauré ($fadeBaseVolume)")
                return@launch
            }
            val remaining = 1f - i / steps.toFloat()
            player.volume = fadeBaseVolume * remaining * remaining
            delay(stepMs)
        }
        fadeJob = null          // avant pause() : sinon pause() croirait annuler un fondu
        pause()
        player.volume = fadeBaseVolume
        log("terminé — pause effectuée, volume restauré à $fadeBaseVolume")
    }
    return true
}

/**
 * Temps restant (ms) dans le morceau LOGIQUE en cours (même mesure que la barre de progression, ponts de mix
 * inclus), -1 si la durée est inconnue. À appeler depuis le thread principal (lecture ExoPlayer).
 * Utilisé par le minuteur « par morceaux » pour couper juste avant la fin du dernier morceau.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.remainingMsOfCurrentSong(): Long {
    val duration = logicalDurationMs()
    if (duration <= 0L) return -1L
    return (duration - logicalPositionMs()).coerceAtLeast(0L)
}

/**
 * Temps restant (ms) sous lequel le minuteur « par morceaux » doit lancer la coupure du dernier morceau.
 * Sans enceinte réseau : [fadeMs] + 1 s, pour que le fondu (et la pause) soient terminés juste avant la fin
 * ET lancés avant la rampe de sortie du fondu classique. Avec enceinte réseau, [fadeOutAndPause] fait une
 * pause directe (pas de fondu audible) : on coupe donc tout près de la fin.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.endCutLeadMs(fadeMs: Long): Long = if (castActive()) 400L else fadeMs + 1_000L

/** Abandonne un fondu en cours et restaure le volume d'origine (no-op s'il n'y en a pas). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.cancelFade(reason: String) {
    val job = fadeJob ?: return
    fadeJob = null
    job.cancel()
    player.volume = fadeBaseVolume
    djLogger.log(
        com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
        "[Fondu] annulé ($reason) — volume restauré à $fadeBaseVolume",
    )
}