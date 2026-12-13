package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.ShuffleMode
import kotlinx.coroutines.launch

/**
 * Fostiva — Service de lecture : mode « entrée externe » (entrée Aux d'un Port Sonos diffusée par CastBridge).
 *
 * DÉCOUPAGE de FostivaMediaService : code déplacé À L'IDENTIQUE en fonctions d'extension.
 */

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.isLineInMode(): Boolean = castBridge.lineInPort.value != null

/** true (et trace) si la commande doit être ignorée parce que l'entrée externe est diffusée. */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.ignoreInLineIn(action: String): Boolean {
    if (!isLineInMode()) return false
    djLogger.log(
        com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
        "[Cast] $action ignoré : l'entrée externe d'un Port est diffusée (aucun morceau à changer)",
    )
    return true
}

/** Une commande qui lance de la musique du téléphone met fin à l'entrée externe (retour au mode normal). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.leaveLineInForPhoneMusic(action: String) {
    if (!isLineInMode()) return
    djLogger.log(
        com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
        "[Cast] $action pendant l'entrée externe → retour au mode normal avant de lancer la musique du téléphone",
    )
    castBridge.clearOutput()
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.lineInPlaybackState(port: com.fostiva.app.data.model.Speaker): PlaybackState {
    val song = com.fostiva.app.cast.LineInSong.build(port)
    return if (castBridge.lineInPlaying.value) {
        PlaybackState.Playing(song, 0L, 0L, ShuffleMode.OFF, RepeatMode.OFF)
    } else {
        PlaybackState.Paused(song, 0L, 0L, ShuffleMode.OFF, RepeatMode.OFF)
    }
}

/**
 * Observe l'entrée externe : à l'entrée dans le mode, le lecteur local est mis en pause (il ne doit
 * ni avancer ni enregistrer d'écoutes en silence) ; chaque changement (entrée/sortie du mode,
 * lecture/pause) republie l'état au lecteur, au mini-lecteur et au widget.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.startLineInObserver() {
    mainScope.launch {
        castBridge.lineInPort.collect { port ->
            if (port != null) {
                djLogger.log(
                    com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
                    "[Cast] Entrée externe '${port.name}' ACTIVE → lecteur local mis en pause, affichage « ${com.fostiva.app.cast.LineInSong.TITLE} »",
                )
                player.pause()
                cancelHistoryJob()
            } else {
                djLogger.log(
                    com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
                    "[Cast] Entrée externe terminée (ou jamais active) → retour au mode normal (morceaux)",
                )
            }
            emitState()
            broadcastPlaybackStateChanged(player.isPlaying)
        }
    }
    mainScope.launch {
        castBridge.lineInPlaying.collect {
            if (isLineInMode()) {
                emitState()
                broadcastPlaybackStateChanged(player.isPlaying)
            }
        }
    }
}