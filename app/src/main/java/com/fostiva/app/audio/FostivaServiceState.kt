package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.data.model.Song
import timber.log.Timber

/**
 * Fostiva — Service de lecture : position logique (morceau entier vs extrait de mix), URI des morceaux,
 * sauvegarde de la position et publication de l'état de lecture ([emitState] → FostivaMediaService.playbackState).
 *
 * DÉCOUPAGE de FostivaMediaService : code déplacé À L'IDENTIQUE en fonctions d'extension.
 */

/** Décalage (ms) entre la position de l'élément en cours dans ExoPlayer et la position réelle dans le morceau logique. */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.itemOffsetMs(): Long {
    val item = player.currentMediaItem ?: return 0L
    if (item.mediaId.startsWith(FostivaMediaService.MIX_ID_PREFIX)) return mixLinks[item.mediaId]?.prepared?.displayOffsetMs ?: 0L
    return item.clippingConfiguration.startPositionMs
}

/** true si l'élément en cours n'est qu'un extrait (segment coupé, pont, reprise de B). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.currentItemIsPartial(): Boolean {
    val item = player.currentMediaItem ?: return false
    if (item.mediaId.startsWith(FostivaMediaService.MIX_ID_PREFIX)) return true
    val c = item.clippingConfiguration
    return c.startPositionMs != 0L || c.endPositionMs != C.TIME_END_OF_SOURCE
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.logicalPositionMs(): Long = (player.currentPosition.coerceAtLeast(0L) + itemOffsetMs()).coerceAtLeast(0L)

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.logicalDurationMs(): Long =
    if (currentItemIsPartial()) (queueManager.currentSong?.durationMs ?: currentTrackDurationMs).coerceAtLeast(0L)
    else player.duration.takeIf { it > 0L } ?: 0L

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.logicalProgress(): Float {
    val d = logicalDurationMs()
    return if (d > 0L) (logicalPositionMs().toFloat() / d).coerceIn(0f, 1f) else 0f
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.resolveUri(song: Song): android.net.Uri =
    if (song.filePath.startsWith("content://"))
        android.net.Uri.parse(song.filePath)
    else
        android.net.Uri.fromFile(java.io.File(song.filePath))

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.savePlaybackPosition() {
    val pos = runCatching { logicalPositionMs() }.getOrDefault(0L)
    Timber.d("savePlaybackPosition pos=${pos}ms")
    // Enregistrement immédiat (pause, arrêt du service) du dernier morceau + position si le réglage est activé.
    runCatching { persistListenState(forcePosition = true) }
}

// ── Broadcast widget ──────────────────────────────────────────────

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.emitState() {
    // Fostiva — Page Statistiques : CORRECTIF (voir déclaration des champs plus
    // haut) — auto-réparation continue de currentTrackDurationMs tant qu'on
    // est sur le même morceau. Ne JAMAIS écraser avec une valeur invalide
    // (négative/0) : on garde la dernière valeur connue. Ce tick tourne toutes les 500ms tant que
    // la lecture est active, donc même si player.duration n'était pas encore
    // disponible pile à l'instant de la transition, il sera rattrapé au plus
    // tard 500ms après — au lieu de rester bloqué à 0 pour le reste de la
    // session (voir le bug observé avec le DJ IA : zéro dj_event enregistré).
    if (currentTrackSongId != null) {
        logicalDurationMs().takeIf { it > 0 }?.let { currentTrackDurationMs = it }
    }

    // Fostiva — Page Statistiques : rafraîchit la position live du morceau en
    // cours (voir refreshTickPosition() plus haut) — plus aucune détection
    // de transition ici, uniquement un instantané régulier.
    refreshTickPosition()

    // Fostiva — Page Statistiques : CORRECTIF D'ORIGINE (voir discussion —
    // "beaucoup de fichiers de logs comme si chaque entrée dans l'app était
    // un redémarrage complet") — persistance périodique (throttlée, voir
    // DanglingTrackStore.PERSIST_INTERVAL_MS) de l'état du morceau en cours,
    // pour permettre une récupération si le PROCESSUS ENTIER est tué par le
    // système avant la prochaine transition propre (confirmé par les logs :
    // plusieurs redémarrages complets par jour, l'un se terminant en pleine
    // analyse sans onDestroy()). Sans ça, cette portion d'écoute disparaît
    // silencieusement — voir onCreate() pour la récupération.
    val nowMs = System.currentTimeMillis()
    if (currentTrackSongId != null && currentTrackDurationMs > 0L &&
        nowMs - lastDanglingPersistAtMs >= com.fostiva.app.dj.stats.engine.DanglingTrackStore.PERSIST_INTERVAL_MS
    ) {
        lastDanglingPersistAtMs = nowMs
        danglingTrackStore.save(
            songId = currentTrackSongId!!,
            positionMs = currentTickPositionMs,
            durationMs = currentTrackDurationMs,
            playbackMode = if (djPlaybackController.isActive.value) "DJ_AI" else queueManager.currentShuffleMode.name,
            listenedMs = currentTrackListenedMs(),
        )
    }

    // Reprise de la lecture : publication du mode d'écoute + mémorisation (mode, dernier morceau, position) — voir FostivaServiceResume.
    persistListenState()

    val lineInPort = castBridge.lineInPort.value
    FostivaMediaService._playbackState.value = if (lineInPort != null) {
        lineInPlaybackState(lineInPort)
    } else PlaybackStateMapper.map(
        player      = player,
        currentSong = queueManager.currentSong,
        shuffleMode = queueManager.currentShuffleMode,
        positionOffsetMs = itemOffsetMs(),
        durationOverrideMs = if (currentItemIsPartial()) logicalDurationMs() else null,
    )
}
