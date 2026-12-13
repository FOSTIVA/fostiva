package com.fostiva.app.audio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.fostiva.app.MainActivity
import com.fostiva.app.R
import android.content.Context
import com.fostiva.app.cast.CastBridge
import com.fostiva.app.cast.CastStatus
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.transition.ClassicFader
import com.fostiva.app.dj.transition.MixAvailability
import com.fostiva.app.dj.transition.MixCapabilityGuard
import com.fostiva.app.dj.transition.MixDiagnostics
import com.fostiva.app.dj.transition.MixLoadGate
import com.fostiva.app.dj.transition.MixStatus
import com.fostiva.app.dj.transition.PreparedTransition
import com.fostiva.app.dj.transition.TransitionManager
import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.data.model.MixMode
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.PlayHistoryRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.widget.FostivaWidgetContent
import com.fostiva.app.widget.FostivaWidgetReceiver
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Fostiva — Service de lecture : construction d'ExoPlayer et de la MediaSession, enveloppe de commandes
 * ([QueueAwarePlayer]) et écouteur d'événements du lecteur ([createPlayerListener]).
 *
 * DÉCOUPAGE de FostivaMediaService : code déplacé À L'IDENTIQUE. [QueueAwarePlayer] reçoit le service en
 * paramètre ; l'écouteur est une fonction d'extension qui construit l'objet écouteur (accès direct au service).
 */

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.initPlayer() {
    val audioAttr = AudioAttributes.Builder()
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .setUsage(C.USAGE_MEDIA)
        .build()

    // v5 — ÉGALISEUR LOGICIEL : on remplace le sink audio par défaut par un DefaultAudioSink qui
    // contient l'EqAudioProcessor. Tout le PCM décodé (haut-parleur, Bluetooth, DJ IA, linéaire,
    // shuffle…) traverse l'EQ avant la sortie. (L'ancien EQ matériel n'était jamais attaché :
    // onAudioSessionIdChanged n'est jamais émis pour l'ID de session initial — voir BiquadEqDsp.)
    val renderersFactory = object : DefaultRenderersFactory(this) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink? = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(arrayOf(equalizerManager.audioProcessor))
            .build()
    }
    djLogger.log(
        com.fostiva.app.dj.util.DjLogger.Category.EQUALIZER,
        "initPlayer : ExoPlayer construit avec DefaultAudioSink + EqAudioProcessor (media3 1.5.1)",
    )

    player = ExoPlayer.Builder(this, renderersFactory)
        .setAudioAttributes(audioAttr, true)
        .setHandleAudioBecomingNoisy(true)
        // v10 : verrou CPU pendant la lecture — en cast le lecteur local est muet et le système
        // n'a plus de son à protéger : sans cela l'avancement local peut se figer écran éteint.
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    player.addListener(createPlayerListener())
    player.addAnalyticsListener(MixDiagnostics(djLogger))   // underruns, formats, discontinuités → fichier de logs
    wrappedPlayer = QueueAwarePlayer(player, this)
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.initMediaSession() {
    val pi = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    // Session de BIBLIOTHÈQUE (Media3) : le callback gère connexion, navigation, lecture demandée par la voiture, boutons
    // personnalisés et recherche vocale (voir auto/FostivaLibraryCallback — qui remplace l'ancien callback minimal d'ici).
    mediaSession = MediaLibraryService.MediaLibrarySession.Builder(this, wrappedPlayer, libraryCallback)
        .setSessionActivity(pi)
        .build()
}

// ── Commandes publiques ───────────────────────────────────────────

/**
 * ForwardingPlayer qui expose COMMAND_SEEK_TO_NEXT / COMMAND_SEEK_TO_PREVIOUS
 * selon l'état réel de QueueManager.
 */
@OptIn(UnstableApi::class)
internal class QueueAwarePlayer(player: ExoPlayer, private val service: FostivaMediaService) :
    androidx.media3.common.ForwardingPlayer(player) {

    override fun getAvailableCommands(): androidx.media3.common.Player.Commands {
        val base    = super.getAvailableCommands()
        val builder = androidx.media3.common.Player.Commands.Builder()
        for (i in 0 until base.size()) builder.add(base[i])

        if (service.queueManager.hasNext) {
            builder.add(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT)
            builder.add(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        } else {
            builder.remove(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT)
            builder.remove(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        }

        if (service.queueManager.hasPrevious) {
            builder.add(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS)
            builder.add(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        } else {
            builder.remove(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS)
            builder.remove(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        }

        // Entrée externe (Port) : pas de morceau suivant/précédent ni de déplacement dans le morceau
        if (service.isLineInMode()) {
            listOf(
                androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT,
                androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS,
                androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                androidx.media3.common.Player.COMMAND_SEEK_BACK,
                androidx.media3.common.Player.COMMAND_SEEK_FORWARD,
            ).forEach { builder.remove(it) }
        }

        return builder.build()
    }

    // Entrée externe : ▶/⏸ (UI, notification, boutons casque) pilotent la diffusion de l'entrée sur Sonos
    override fun play() {
        when {
            service.isLineInMode() -> service.castBridge.resumeLineIn()
            // ▶ depuis la voiture / un casque / l'assistant alors que rien n'est chargé : même reprise que le ▶ du téléphone.
            FostivaMediaService.playbackState.value is com.fostiva.app.data.model.PlaybackState.Idle ->
                service.resumeOrStartSession("contrôleur externe (voiture, casque, assistant)")
            else -> super.play()
        }
    }

    // ANDROID AUTO : la voiture envoie « mets ces éléments dans le lecteur » (setMediaItems…). Le moteur Fostiva possède la file
    // (QueueManager, modes, DJ IA) : il lance lui-même la lecture (FostivaLibraryCallback.onSetMediaItems) et le lecteur ne doit
    // JAMAIS recevoir la liste de la voiture, qui écraserait la piste en cours. Ces entrées sont donc ignorées (et journalisées).
    private fun ignoreExternalItems(what: String) {
        service.autoLog.w("Lecteur", "$what ignoré : la file appartient au moteur Fostiva (QueueManager)")
    }
    override fun setMediaItems(mediaItems: MutableList<androidx.media3.common.MediaItem>, resetPosition: Boolean) = ignoreExternalItems("setMediaItems")
    override fun setMediaItems(mediaItems: MutableList<androidx.media3.common.MediaItem>, startIndex: Int, startPositionMs: Long) = ignoreExternalItems("setMediaItems")
    override fun setMediaItem(mediaItem: androidx.media3.common.MediaItem) = ignoreExternalItems("setMediaItem")
    override fun setMediaItem(mediaItem: androidx.media3.common.MediaItem, startPositionMs: Long) = ignoreExternalItems("setMediaItem")
    override fun setMediaItem(mediaItem: androidx.media3.common.MediaItem, resetPosition: Boolean) = ignoreExternalItems("setMediaItem")
    override fun addMediaItem(mediaItem: androidx.media3.common.MediaItem) = ignoreExternalItems("addMediaItem")
    override fun addMediaItem(index: Int, mediaItem: androidx.media3.common.MediaItem) = ignoreExternalItems("addMediaItem")
    override fun addMediaItems(mediaItems: MutableList<androidx.media3.common.MediaItem>) = ignoreExternalItems("addMediaItems")
    override fun addMediaItems(index: Int, mediaItems: MutableList<androidx.media3.common.MediaItem>) = ignoreExternalItems("addMediaItems")
    override fun pause() {
        if (service.isLineInMode()) service.castBridge.pauseLineIn() else super.pause()
    }
    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (service.isLineInMode()) {
            if (playWhenReady) service.castBridge.resumeLineIn() else service.castBridge.pauseLineIn()
        } else if (playWhenReady && FostivaMediaService.playbackState.value is com.fostiva.app.data.model.PlaybackState.Idle) {
            service.resumeOrStartSession("contrôleur externe (voiture, casque, assistant)")
        } else super.setPlayWhenReady(playWhenReady)
    }

    // Notification / écran verrouillé / Bluetooth : métadonnées de la BIBLIOTHÈQUE portées par l'élément en cours (voir
    // FostivaServiceNotification.toNotificationMetadata), jamais celles que ExoPlayer relit dans les tags du fichier — elles
    // arrivent trop tard (course → « Fostiva est en cours d'exécution »), n'existent pas dans les WAV du mix et écraseraient un
    // titre corrigé dans l'éditeur de métadonnées. Repli sur ExoPlayer seulement pour un élément sans titre.
    override fun getMediaMetadata(): androidx.media3.common.MediaMetadata {
        val own = currentMediaItem?.mediaMetadata
        return if (own != null && own.title != null) own else super.getMediaMetadata()
    }

    // Mixage : ExoPlayer ne voit que des EXTRAITS ; le système (notification, écran verrouillé) doit voir le morceau entier.
    override fun getCurrentPosition(): Long = service.logicalPositionMs()
    override fun getContentPosition(): Long = service.logicalPositionMs()
    override fun getDuration(): Long =
        if (service.currentItemIsPartial()) (service.queueManager.currentSong?.durationMs ?: C.TIME_UNSET) else super.getDuration()
    override fun getContentDuration(): Long = getDuration()
    override fun seekTo(positionMs: Long) { service.seekTo(positionMs) }

    override fun seekToNextMediaItem()     { service.next() }
    override fun seekToNext()              { service.next() }
    override fun seekToPreviousMediaItem() { service.previous() }
    override fun seekToPrevious()          { service.previous() }
}

@OptIn(UnstableApi::class)
internal fun FostivaMediaService.createPlayerListener(): Player.Listener = object : Player.Listener {

    // Fostiva — Page Statistiques : détection PAUSED_LONG. Ces trois champs
    // mémorisent l'état au moment où la lecture s'arrête (pause explicite,
    // fin de file sans piste suivante) pour pouvoir mesurer la durée de la
    // pause à la reprise — voir onIsPlayingChanged ci-dessous. Un court arrêt
    // technique pendant loadAndPlay() (player.stop() puis play() quelques ms
    // plus tard) reste sous PAUSE_LONG_THRESHOLD_MS et ne génère donc jamais
    // d'événement : rien à filtrer explicitement.
    private var pausedAtMs: Long? = null
    private var pausedSongId: Long? = null
    private var pausedPositionMs: Long = 0L

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        seamPlayingChanged(isPlaying)
        if (isPlaying) {
            val since = pausedAtMs
            val songId = pausedSongId
            if (since != null && songId != null) {
                val elapsed = System.currentTimeMillis() - since
                val durationMs = logicalDurationMs()
                if (elapsed >= com.fostiva.app.dj.stats.SessionConfig.PAUSE_LONG_THRESHOLD_MS && durationMs > 0L) {
                    djSkipDetector.recordPauseLong(
                        songId = songId,
                        positionMs = pausedPositionMs,
                        durationMs = durationMs,
                        pauseDurationMs = elapsed,
                        playbackMode = if (djPlaybackController.isActive.value) "DJ_AI" else queueManager.currentShuffleMode.name,
                        audioOutput = "unknown",
                    )
                }
            }
            pausedAtMs = null
            pausedSongId = null
            // Reprise après une fin de file : le lecteur rejoue l'item déjà chargé
            // alors que le suivi avait été clôturé — on le rouvre pour ne pas perdre cette écoute.
            if (currentTrackSongId == null) {
                player.currentMediaItem?.mediaId?.toLongOrNull()?.let { id ->
                    openTrack(id, logicalDurationMs())
                }
            }
            // Chronomètre du temps d'écoute réel (voir currentTrackListenedMs).
            if (currentTrackSongId != null && trackPlayingSinceMs == null) {
                trackPlayingSinceMs = android.os.SystemClock.elapsedRealtime()
            }
            startProgressJob()
            if (!castHooksMuted()) castBridge.onPlaybackStarted()    // ← HOOK CAST (muet pendant une action silencieuse de CastBridge)
        } else {
            // Fige le temps d'écoute réel accumulé jusqu'à cette pause/arrêt. Si le morceau
            // a déjà été clôturé (loadAndPlay/fin naturelle), il n'y a plus rien à cumuler.
            trackPlayingSinceMs?.let { since ->
                if (currentTrackSongId != null) {
                    trackListenedAccumMs += (android.os.SystemClock.elapsedRealtime() - since).coerceAtLeast(0L)
                }
            }
            trackPlayingSinceMs = null
            pausedAtMs = System.currentTimeMillis()
            pausedSongId = queueManager.currentSong?.id
            pausedPositionMs = logicalPositionMs()
            progressJob?.cancel()
            if (!castHooksMuted()) castBridge.onPlaybackPaused()     // ← HOOK CAST (débouncé côté CastBridge ; muet pendant une action silencieuse)
        }
        broadcastPlaybackStateChanged(isPlaying)
        emitState()
    }

    // Fostiva — Page Statistiques : SEEK_BACK. Ne compte que les retours en
    // arrière AU SEIN du même morceau (mediaItemIndex inchangé) et d'amplitude
    // significative (voir SessionConfig.MIN_SEEK_BACK_JUMP_MS) — un simple
    // ajustement de quelques centaines de ms sur la barre de progression
    // n'est pas une "obsession" au sens du §9 de la relecture externe, et un
    // changement de mediaItemIndex correspond à previous()/next(), déjà
    // capturé par onMediaItemTransition.
    override fun onPositionDiscontinuity(
        oldPosition: androidx.media3.common.Player.PositionInfo,
        newPosition: androidx.media3.common.Player.PositionInfo,
        reason: Int,
    ) {
        // v12 : recalage silencieux demandé par CastBridge (le téléphone suit Sonos) : ni statistique « retour arrière », ni marquage de couture
        if (android.os.SystemClock.elapsedRealtime() < suppressCastSeekStatsUntil) return
        if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK ||
            reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) seamTaint()
        if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK &&
            oldPosition.mediaItemIndex == newPosition.mediaItemIndex
        ) {
            val backwardJumpMs = oldPosition.positionMs - newPosition.positionMs
            val songId = currentTrackSongId ?: queueManager.currentSong?.id
            val durationMs = logicalDurationMs()
            if (songId != null && durationMs > 0L &&
                backwardJumpMs >= com.fostiva.app.dj.stats.SessionConfig.MIN_SEEK_BACK_JUMP_MS
            ) {
                djSkipDetector.recordSeekBack(
                    songId = songId,
                    positionMs = newPosition.positionMs + itemOffsetMs(),
                    durationMs = durationMs,
                    seekJumpMs = backwardJumpMs,
                    playbackMode = if (djPlaybackController.isActive.value) "DJ_AI" else queueManager.currentShuffleMode.name,
                    audioOutput = "unknown",
                )
            }
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        when (state) {
            Player.STATE_READY -> emitState()
            Player.STATE_ENDED -> {
                // FIN NATURELLE : seul endroit qui la connaît avec certitude.
                castBridge.onNaturalEnd()   // v12 : CastBridge sait que le changement de morceau qui suit est une fin naturelle (attente de la fin côté Sonos / enchaînement sans silence)
                closeCurrentTrack(positionMs = logicalDurationMs(), naturalEnd = true)
                progressJob?.cancel()
                cancelHistoryJob()
                if (queueManager.hasNext) {
                    // Fondu classique : le suivant démarre à volume 0 et monte (voir loadAndPlay) ; la rampe de sortie vient de finir.
                    naturalEndPending = mixModePref != MixMode.OFF && !castActive() && queueManager.currentRepeatMode != RepeatMode.ONE
                    classicFader.cancelAll(restore = false, reason = "fin naturelle")
                    next(natural = true)   // en répétition « une fois » : rejoue le morceau une fois puis revient au mode normal
                } else {
                    classicFader.cancelAll(restore = true, reason = "fin de file")
                    castBridge.onPlaybackStopped()  // ← HOOK CAST
                    FostivaMediaService._trackEvents.tryEmit(TrackEvent.QueueEnded)   // minuteur « par morceaux » : plus rien à lire
                    emitState()
                }
            }
            else -> emitState()
        }
    }

    override fun onMediaItemTransition(
        mediaItem: androidx.media3.common.MediaItem?,
        reason   : Int,
    ) {
        // Les clôtures sont faites explicitement (loadAndPlay, STATE_ENDED,
        // next() en fin de file, onDestroy) — ce callback ne sert plus qu'à
        // une sécurité : si l'item change sans passer par loadAndPlay (contrôleur
        // externe), on clôture l'ancien morceau avec la dernière position connue
        // et on suit le nouveau. mediaId == id du morceau (voir loadAndPlay).
        if (mediaItem == null) return
        seamTransition(mediaItem)
        if (mediaItem.mediaId.startsWith(FostivaMediaService.MIX_ID_PREFIX)) {
            val link = mixLinks[mediaItem.mediaId]
            if (link != null) advanceThroughMix(link) else mixWarn("élément de mix inconnu (${mediaItem.mediaId}) — ignoré")
            emitState()
            return
        }
        if (bridgeInUse != null) onBridgeExited()
        val newId = mediaItem.mediaId.toLongOrNull()
        // Ni pont (préfixe « mix: ») ni morceau (id numérique) : ne devrait jamais arriver — tracé pour le diagnostic.
        if (newId == null) mixWarn("élément de lecture à l'identifiant inconnu « ${mediaItem.mediaId} » (ni morceau ni pont) — suivi inchangé")
        // Répétition du même morceau (RepeatMode.ONE) : ExoPlayer boucle sans passer par openTrack →
        // on le signale ici au minuteur « par morceaux » (une répétition compte pour un morceau).
        if (newId != null && reason == androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            FostivaMediaService._trackEvents.tryEmit(TrackEvent.SongStarted(newId, repeated = true))
            // CORRECTIF : « une fois » = UNE seule répétition. ExoPlayer vient de relancer le morceau ; sans cette ligne il le
            // referait à l'infini (REPEAT_MODE_ONE) et le bouton ne reviendrait jamais à l'état normal.
            if (queueManager.currentRepeatMode == RepeatMode.ONE) endRepeatOnce("ExoPlayer a relancé le morceau (transition REPEAT)")
        }
        val tracked = currentTrackSongId
        if (newId != null && tracked != newId) {
            if (tracked != null) {
                closeCurrentTrack(
                    positionMs = currentTickPositionMs,
                    naturalEnd = reason == androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                )
            }
            openTrack(newId, logicalDurationMs())
        }
        emitState()
    }

    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
        val song = queueManager.currentSong
        Timber.e(error, "ExoPlayer ERROR code=${error.errorCode} song='${song?.title}'")
        classicFader.cancelAll(restore = true, reason = "erreur du lecteur")
        seamTaint()
        cancelHistoryJob()
        progressJob?.cancel()
        // Fichier introuvable : pas un blocage → journal clair + passage au suivant (voir FostivaServiceMissing.kt).
        if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND && song != null) {
            if (skipUnavailableSong(song, "ExoPlayer a signalé un fichier introuvable (code ${error.errorCode})")) return
        }
        castBridge.onPlaybackStopped()    // ← HOOK CAST en cas d'erreur
        FostivaMediaService._playbackState.value = PlaybackState.Error(
            song    = song,
            message = when (error.errorCode) {
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                    "Fichier introuvable"
                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED ->
                    "Format non supporté"
                else -> error.localizedMessage ?: "Erreur (${error.errorCode})"
            },
        )
    }

    // v5 : onAudioSessionIdChanged supprimé — il servait à attacher l'ancien EQ matériel
    // (jamais déclenché pour l'ID de session initial). L'EQ est maintenant dans le pipeline audio.
}