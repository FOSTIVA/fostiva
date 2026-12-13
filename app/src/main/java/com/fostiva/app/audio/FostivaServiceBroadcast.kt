package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.data.model.Song
import com.fostiva.app.widget.FostivaWidgetReceiver
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Fostiva — Service de lecture : informations diffusées vers l'extérieur — widget (changement de morceau, état
 * lecture/pause, favoris), suivi de progression et enregistrement de l'historique d'écoute.
 *
 * DÉCOUPAGE de FostivaMediaService : code déplacé À L'IDENTIQUE en fonctions d'extension.
 */

/**
 * Observe les favoris en base. Dès qu'ils changent — depuis l'application (cœur de la page de
 * lecture, menu ⋮…) comme depuis le widget — on mémorise le nouvel ensemble et on rediffuse tout
 * de suite l'état au widget : son cœur reste synchronisé avec la base, même en pause (sans
 * cela il n'aurait été rafraîchi qu'au prochain play/pause ou changement de piste).
 * Annulé avec [mainScope] dans onDestroy().
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.startFavoritesObserver() {
    mainScope.launch {
        songRepository.observeFavorites()
            .map { favorites -> favorites.map { it.id }.toSet() }
            .distinctUntilChanged()
            .collect { ids ->
                favoriteIds = ids
                broadcastPlaybackStateChanged(player.isPlaying)
            }
    }
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.broadcastTrackChanged(song: Song) {
    val progress = logicalProgress()
    sendBroadcast(
        FostivaWidgetReceiver.buildTrackChangedIntent(
            this, song.id, song.displayTitle,
            song.artist, song.artworkPath, true, progress,
            isFavorite = song.id in favoriteIds,
        )
    )
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.broadcastPlaybackStateChanged(isPlaying: Boolean) {
    // Entrée externe : le widget affiche le morceau synthétique (et l'état ▶/⏸ de l'entrée)
    val lineInPort = castBridge.lineInPort.value
    val song = (if (lineInPort != null) com.fostiva.app.cast.LineInSong.build(lineInPort) else queueManager.currentSong) ?: return
    val playing  = if (lineInPort != null) castBridge.lineInPlaying.value else isPlaying
    val progress = if (lineInPort != null) 0f else logicalProgress()
    sendBroadcast(
        FostivaWidgetReceiver.buildTrackChangedIntent(
            this, song.id, song.displayTitle,
            song.artist, song.artworkPath, playing, progress,
            isFavorite = song.id in favoriteIds,
        )
    )
}

// ── Jobs ──────────────────────────────────────────────────────────

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.startProgressJob() {
    progressJob?.cancel()
    progressJob = mainScope.launch {
        // NOUVEAU — la barre de progression du grand widget ne
        // recevait jusqu'ici une valeur qu'au changement de piste ou
        // au play/pause : elle restait figée pendant toute la durée
        // de la lecture. On rediffuse maintenant la progression au
        // widget régulièrement (~1s, soit un tick sur deux de la
        // boucle 500ms utilisée pour l'état interne de l'UI) — assez
        // fluide visuellement, sans surcharger AppWidgetManager avec
        // des mises à jour deux fois plus fréquentes que nécessaire.
        var tick = 0
        while (isActive) {
            emitState()
            maintainMix()
            if (tick % 2 == 0) {
                broadcastPlaybackStateChanged(true)
            }
            tick++
            delay(500)
        }
    }
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.startHistoryJob(song: Song) {
    historyJob?.cancel()
    historyJob = appScope.launch {
        delay(30_000)
        if (isActive) runCatching { playHistoryRepository.recordPlay(song.id) }
            .onFailure { Timber.e(it, "historyJob failed") }
    }
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.cancelHistoryJob() { historyJob?.cancel(); historyJob = null }

// ══ Mode « entrée externe » (entrée Aux d'un Port Sonos) ══════════════════════════
// Tant que castBridge.lineInPort est non-null, le lecteur affiche un morceau SYNTHÉTIQUE
// (cast/LineInSong : titre « Entrée externe appartenant au réseau d'enceintes », artiste = nom du
// Port). Suivant / précédent / déplacement dans le morceau sont sans effet ; ▶/⏸ pilotent la
// diffusion de l'entrée sur Sonos. Le lecteur local est mis en pause pendant ce mode.
// Retour automatique au mode normal (morceaux) quand lineInPort redevient null :
// arrêt, groupe dissous, erreur ou perte de la source.