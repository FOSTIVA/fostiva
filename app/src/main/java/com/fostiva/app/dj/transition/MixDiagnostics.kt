package com.fostiva.app.dj.transition

import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.fostiva.app.dj.util.DjLogger

/**
 * Fostiva — F-Mix : instruments de mesure du lecteur, tout dans le fichier de logs commun. Avant, le log ne montrait que ce qui était
 * PLANIFIÉ ; ici on journalise ce qui est réellement JOUÉ :
 *  - sous-alimentation de l'AudioTrack (underrun) : preuve directe d'un manque de CPU ;
 *  - erreurs du sink audio ;
 *  - changements de format d'entrée audio et réutilisation (ou non) du décodeur : preuve d'un raccord sans reconfiguration ;
 *  - discontinuités de position (transition d'élément, seek) avec positions ancienne/nouvelle.
 */
@UnstableApi
class MixDiagnostics(private val logger: DjLogger) : AnalyticsListener {

    override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
        logger.logWarn(
            DjLogger.Category.PLAYBACK,
            "LECTEUR ⚠ UNDERRUN audio : tampon=${bufferSizeMs}ms (${bufferSize}o), ${elapsedSinceLastFeedMs}ms depuis la dernière alimentation " +
                    "(position=${eventTime.currentPlaybackPositionMs}ms, élément=${eventTime.windowIndex}) — le CPU n'a pas suivi",
        )
    }

    override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
        logger.logError(DjLogger.Category.PLAYBACK, "LECTEUR ⚠ erreur du sink audio (position=${eventTime.currentPlaybackPositionMs}ms)", audioSinkError)
    }

    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        val reuse = when (decoderReuseEvaluation?.result) {
            null -> "premier format"
            DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION -> "décodeur réutilisé SANS reconfiguration"
            DecoderReuseEvaluation.REUSE_RESULT_YES_WITH_RECONFIGURATION -> "décodeur réutilisé AVEC reconfiguration"
            else -> "décodeur NON réutilisé (réinitialisé)"
        }
        logger.log(
            DjLogger.Category.PLAYBACK,
            "LECTEUR format audio élément=${eventTime.windowIndex} : ${format.sampleMimeType} ${format.sampleRate}Hz ${format.channelCount}ch " +
                    "encodage=${format.pcmEncoding} — $reuse",
        )
    }

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        val r = when (reason) {
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> "transition automatique"
            Player.DISCONTINUITY_REASON_SEEK -> "seek"
            Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT -> "ajustement de seek"
            Player.DISCONTINUITY_REASON_SKIP -> "saut"
            Player.DISCONTINUITY_REASON_REMOVE -> "retrait"
            Player.DISCONTINUITY_REASON_INTERNAL -> "interne"
            else -> "raison=$reason"
        }
        logger.log(
            DjLogger.Category.PLAYBACK,
            "LECTEUR discontinuité ($r) : élément ${oldPosition.mediaItemIndex}@${oldPosition.positionMs}ms → ${newPosition.mediaItemIndex}@${newPosition.positionMs}ms",
        )
    }
}