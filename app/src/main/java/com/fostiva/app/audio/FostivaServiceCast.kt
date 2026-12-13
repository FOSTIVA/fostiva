package com.fostiva.app.audio

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.cast.CastStatus
import timber.log.Timber

/**
 * Fostiva — Service de lecture : liens avec les enceintes réseau (Sonos / UPnP) via CastBridge.
 *
 * DÉCOUPAGE de FostivaMediaService : code déplacé À L'IDENTIQUE en fonctions d'extension.
 */

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.castActive(): Boolean =
    castBridge.castStatus.value.let { it is CastStatus.Ready || it is CastStatus.Connecting || it is CastStatus.Casting }

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.castHooksMuted(): Boolean = android.os.SystemClock.elapsedRealtime() < castHooksMutedUntil

/**
 * Branche le service sur CastBridge (enceintes réseau) : coupure du son local, contrôle du lecteur local
 * (seek / pause / lecture / enchaînement demandés depuis l'enceinte) et état fourni à l'enceinte.
 * Appelé une fois par FostivaMediaService.onCreate().
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.setupCastHooks() {
    // Brancher le callback mute/unmute de CastBridge sur ExoPlayer
    // true = muter (son vers enceinte), false = unmuter (son vers téléphone)
    castBridge.setMuteCallback { mute ->
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            player.volume = if (mute) 0f else 1f
            // v10 : EN CAST, le lecteur local est muet et ne doit plus réagir au focus audio du téléphone.
            // Avant : une notification (ou tout autre son du téléphone) faisait perdre le focus →
            // ExoPlayer se mettait en pause (ou baissait son volume) → onIsPlayingChanged(false) →
            // l'enceinte recevait un Pause alors que le cast n'avait aucun rapport avec le téléphone.
            // On désactive donc la gestion du focus (et du « becoming noisy ») tant que le cast est actif,
            // puis on la rétablit au retour sur le haut-parleur du téléphone.
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                !mute,
            )
            player.setHandleAudioBecomingNoisy(!mute)
            Timber.d("CastBridge muteCallback → mute=$mute, volume=${player.volume}, gestion du focus audio=${!mute}")
            djLogger.log(
                com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK,
                "[Cast] muteCallback mute=$mute → volume local=${player.volume}, focus audio géré par ExoPlayer=${!mute} (notifications sans effet sur l'enceinte quand mute=true)",
            )
        }
    }

    // v12 : SONOS EST L'HORLOGE — le téléphone suit. CastBridge demande ici de recaler/réparer/pauser/avancer le lecteur local.
    // (log du 26/10 : le lecteur local muet se figeait à ≈ 61 s en arrière-plan — 336 UNDERRUN, 14 morceaux sur 16)
    // Toutes ces actions sont SILENCIEUSES : pas de statistique de Seek arrière, pas d'écho Pause/Play vers l'enceinte.
    castBridge.setLocalPlayerControl(object : com.fostiva.app.cast.CastBridge.LocalPlayerControl {
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private fun log(msg: String) = djLogger.log(com.fostiva.app.dj.util.DjLogger.Category.PLAYBACK, "[Cast] $msg")
        private fun muteHooks() {
            val until = android.os.SystemClock.elapsedRealtime() + FostivaMediaService.CAST_SILENT_WINDOW_MS
            castHooksMutedUntil = until
            suppressCastSeekStatsUntil = until
        }
        private fun state() = "playbackState=${player.playbackState} playWhenReady=${player.playWhenReady} isPlaying=${player.isPlaying} " +
                "suppression=${player.playbackSuppressionReason} position=${player.currentPosition}ms durée=${player.duration}ms " +
                "volume=${player.volume} item=${player.currentMediaItem?.mediaId} suivantDispo=${queueManager.hasNext}"

        override fun seekLocal(positionMs: Long, hard: Boolean) {
            main.post {
                if (armedLink != null || currentItemIsPartial()) {
                    log("seekLocal(${positionMs}ms) ignoré : mix armé / extrait partiel en cours")
                    return@post
                }
                val target = positionMs.coerceAtLeast(0L)
                log("seekLocal → ${target}ms (hard=$hard) | avant : ${state()}")
                muteHooks()
                if (hard) {
                    // Redémarre aussi la sortie audio (AudioTrack figé) : pause → seek → reprise, sans écho vers l'enceinte
                    val wasPlaying = player.playWhenReady
                    player.playWhenReady = false
                    player.seekTo(target)
                    player.playWhenReady = wasPlaying
                } else {
                    player.seekTo(target)
                }
                emitState()
            }
        }

        override fun pauseLocal() {
            main.post {
                log("pauseLocal (pause faite sur l'enceinte par un tiers) | ${state()}")
                muteHooks()
                player.pause()
                emitState()
            }
        }

        override fun playLocal() {
            main.post {
                log("playLocal (reprise faite sur l'enceinte / reprise sur le téléphone) | ${state()}")
                muteHooks()
                player.play()
                emitState()
            }
        }

        override fun advanceLocal(expectedSongId: Long) {
            main.post {
                log("advanceLocal(attendu=$expectedSongId) — Sonos a fini/enchaîné ce morceau | ${state()}")
                if (queueManager.hasNext) {
                    val nextId = queueManager.peekNext()?.id
                    if (expectedSongId < 0L || nextId == expectedSongId) {
                        next(natural = true)   // fin naturelle côté enceinte : en répétition « une fois », rejoue puis revient au mode normal
                    } else {
                        log("advanceLocal refusé : le morceau suivant de la file ($nextId) n'est plus celui que Sonos joue ($expectedSongId)")
                        castBridge.onLocalAdvanceRefused(expectedSongId)
                    }
                } else {
                    closeCurrentTrack(logicalPositionMs(), naturalEnd = true)
                    castBridge.onPlaybackStopped()
                    emitState()
                }
            }
        }
    })

    // v5 : le cast doit pouvoir resynchroniser l'enceinte (position/état du lecteur local) après un re-rendu EQ.
    // Lecture depuis le StateFlow (thread-safe) : CastBridge tourne sur Dispatchers.IO, ExoPlayer exige le thread principal.
    castBridge.setPlayerStateProviders(
        position = { FostivaMediaService._playbackState.value.positionMs },
        playing  = { FostivaMediaService._playbackState.value.isPlaying },
    )
}