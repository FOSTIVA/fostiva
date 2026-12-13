package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.data.model.MixMode
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.analysis.DjModelConstants
import timber.log.Timber

/**
 * Fostiva — Service de lecture : chargement et démarrage d'un morceau (avec fondu éventuel).
 *
 * DÉCOUPAGE de FostivaMediaService : code déplacé À L'IDENTIQUE en fonctions d'extension.
 */

/**
 * Point d'entrée de TOUT changement de morceau. Fondu classique : sur un changement MANUEL (skip, ajout, choix dans la file…)
 * pendant la lecture, le morceau quitté baisse en 300 ms puis le suivant démarre en 300 ms ; en fin naturelle, le suivant
 * démarre à volume 0 et monte sur 3 s (la sortie a déjà été faite par la rampe de fin). Jamais en mode « Sans transitions ».
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.loadAndPlay(song: Song) {
    val hadSkipFade = classicFader.cancelSkipFade()
    if (!naturalEndPending && !hadSkipFade && shouldFadeOnManualSwitch()) {
        djLogger.log(
            com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
            "FONDU classique : changement manuel → sortie ${DjModelConstants.CLASSIC_SKIP_FADE_MS}ms puis '${song.title}'",
        )
        classicFader.fadeOutThen(DjModelConstants.CLASSIC_SKIP_FADE_MS, "changement manuel") { loadAndPlayNow(song, DjModelConstants.CLASSIC_SKIP_FADE_MS) }
        return
    }
    val fadeIn = when {
        naturalEndPending -> DjModelConstants.CLASSIC_FADE_IN_MS
        hadSkipFade -> DjModelConstants.CLASSIC_SKIP_FADE_MS
        else -> 0L
    }
    naturalEndPending = false
    loadAndPlayNow(song, fadeIn)
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.shouldFadeOnManualSwitch(): Boolean =
    mixModePref != MixMode.OFF && !castActive() && player.isPlaying && player.volume > 0.05f && currentTrackSongId != null && fadeJob == null

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.loadAndPlayNow(song: Song, fadeInMs: Long) {
    // Fichier absent (supprimé hors de l'app…) : on l'écrit dans les logs et on passe au suivant, sans toucher au lecteur.
    if (!isSongFileAvailable(song)) {
        if (skipUnavailableSong(song, "contrôle avant lecture : le fichier n'existe plus")) return
    } else {
        consecutiveUnavailableSkips = 0
    }
    val uri = resolveUri(song)
    Timber.i("loadAndPlay '${song.title}' → $uri")
    seamReset()

    // v5.1 : morceau qui jouait AVANT (capturé avant closeCurrentTrack qui le remet à null) — sert à apprendre les
    // enchaînements A→B que l'utilisateur construit lui-même dans la file (voir DjPlaybackController.onSongStarted).
    val previousSongId = currentTrackSongId ?: lastClosedSongId

    // Fostiva — Page Statistiques : clôture du morceau QUITTÉ, AVANT toute
    // modification du lecteur (position live exacte à cet instant). Si le
    // lecteur est en STATE_ENDED, la fin naturelle a déjà été clôturée par
    // onPlaybackStateChanged et ceci est un no-op (idempotent).
    closeCurrentTrack(
        positionMs = logicalPositionMs(),
        naturalEnd = player.playbackState == Player.STATE_ENDED,
    )

    player.stop()
    player.clearMediaItems()

    // Métadonnées de la bibliothèque dans le MediaItem : la notification système n'attend plus la relecture des tags (voir
    // FostivaServiceNotification.kt — cause du « Fostiva est en cours d'exécution » une fois sur deux).
    val mediaItem = androidx.media3.common.MediaItem.Builder()
        .setUri(uri)
        .setMediaId(song.id.toString())
        .setMediaMetadata(song.toNotificationMetadata())
        .build()
    notifLog("Morceau ${song.id} chargé — métadonnées fournies au système : ${song.describeNotificationMetadata()}")
    // Le nouveau morceau est suivi AVANT d'être donné au lecteur : le callback
    // onMediaItemTransition (synchrone) le retrouvera déjà en place.
    openTrack(song.id, song.durationMs)
    // v5 : séance d'écoute (fenêtre roulante du DJ IA) alimentée pour TOUT morceau, dans tous les modes.
    // fromManualQueue : QueueManager.currentIsManual est déjà à jour (next()/skipToIndex() ont eu lieu avant loadAndPlay).
    djPlaybackController.onSongStarted(
        song.id,
        previousSongId = if (learnSequences) previousSongId else null,
        fromManualQueue = learnSequences && queueManager.currentIsManual,
    )
    lastTrackChangeAtMs = android.os.SystemClock.elapsedRealtime()
    resetMixState()
    val link = pickMixFor(song)
    if (link != null) {
        armedLink = link
        pendingTail = true
        mixLinks[link.mixId] = link
        val p = link.prepared
        player.setMediaItems(listOf(pcmSegmentItem(song, p.fileA, 0L, p.cutAMs), mixItem(link)))
        mixLog(
            "MIX ARMÉ ${song.id} '${song.title}' → ${link.songB.id} '${link.songB.title}' (${p.mode.name}) : A (WAV exact ${p.durationAMs}ms) joué jusqu'à " +
                    "${p.cutAMs}ms, pont ${p.bridgeMs}ms (mix ${p.mixMs}ms à partir de ${p.mixStartInBridgeMs}ms), B repris à ${p.resumeBMs}ms " +
                    "(WAV exact ${p.durationBMs}ms), rendu en ${p.renderMs}ms — ${p.summary}",
        )
    } else {
        player.addMediaItem(mediaItem)
    }
    // Fondu classique : entrée progressive (le volume est mis à 0 AVANT que la lecture ne démarre) ou volume rétabli.
    if (fadeInMs > 0L && !castActive() && mixModePref != MixMode.OFF) classicFader.fadeIn(fadeInMs, "'${song.title}'")
    else classicFader.cancelAll(restore = true, reason = "morceau démarré sans fondu")
    player.prepare()
    player.play()
    maybePrepareUpcoming()
    scheduleNotificationCheck("morceau chargé")   // vérifie ~1,5 s plus tard que la notification affiche bien ce morceau

    // ── HOOK CAST : informer CastBridge du changement de piste ──
    castBridge.onSongChanged(song)
    // v5 : pré-rendu EQ du morceau SUIVANT pour la diffusion Sonos/UPnP (no-op si pas de diffusion ou EQ neutre).
    queueManager.peekNext()?.takeIf { it.id != song.id }?.let { castBridge.prefetchNext(it) }

    broadcastTrackChanged(song)
    startHistoryJob(song)
    emitState()
}