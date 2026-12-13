package com.fostiva.app.audio

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.data.model.Song

/**
 * Fostiva — Audio : Mappeur état ExoPlayer → domaine
 *
 * Traduit les constantes ExoPlayer/Media3 ([Player.STATE_*],
 * [Player.REPEAT_MODE_*]) vers les modèles domaine Fostiva
 * ([PlaybackState], [RepeatMode], [ShuffleMode]).
 *
 * Fonctions pures — aucun effet de bord, faciles à tester.
 */
object PlaybackStateMapper {

    /**
     * Construit un [PlaybackState] depuis l'état courant d'ExoPlayer
     * et la piste fournie par [QueueManager].
     *
     * @param player        Instance ExoPlayer (lecture de l'état courant).
     * @param currentSong   Piste en cours selon [QueueManager].
     * @param shuffleMode   Mode aléatoire courant (géré par Fostiva, pas ExoPlayer).
     * @param positionOffsetMs  Décalage à ajouter à la position ExoPlayer quand l'item en cours est un EXTRAIT d'un
     *                      morceau (mixage DJ IA : segment de A, clip, reprise de B). 0 hors mixage.
     * @param durationOverrideMs Durée à afficher à la place de celle de l'item (la durée réelle du morceau) ; null = celle d'ExoPlayer.
     */
    fun map(
        player: Player,
        currentSong: Song?,
        shuffleMode: ShuffleMode,
        positionOffsetMs: Long = 0L,
        durationOverrideMs: Long? = null,
    ): PlaybackState {
        // Pas de piste chargée
        if (currentSong == null) return PlaybackState.Idle

        val positionMs = player.currentPosition.coerceAtLeast(0) + positionOffsetMs
        val durationMs = durationOverrideMs?.takeIf { it > 0 } ?: player.duration.takeIf { it > 0 } ?: currentSong.durationMs
        val repeatMode = mapRepeatMode(player.repeatMode)

        return when {
            player.playerError != null -> PlaybackState.Error(
                song    = currentSong,
                message = formatPlayerError(player.playerError!!),
            )

            player.isPlaying -> PlaybackState.Playing(
                song        = currentSong,
                positionMs  = positionMs,
                durationMs  = durationMs,
                shuffleMode = shuffleMode,
                repeatMode  = repeatMode,
            )

            player.playbackState == Player.STATE_BUFFERING ||
                    player.playbackState == Player.STATE_READY -> PlaybackState.Paused(
                song        = currentSong,
                positionMs  = positionMs,
                durationMs  = durationMs,
                shuffleMode = shuffleMode,
                repeatMode  = repeatMode,
            )

            else -> PlaybackState.Idle
        }
    }

    // ── RepeatMode ────────────────────────────────────────────────────

    fun mapRepeatMode(exoRepeatMode: Int): RepeatMode = when (exoRepeatMode) {
        Player.REPEAT_MODE_ONE -> RepeatMode.ONE
        Player.REPEAT_MODE_ALL -> RepeatMode.ALL
        else                   -> RepeatMode.OFF
    }

    fun toExoRepeatMode(repeatMode: RepeatMode): Int = when (repeatMode) {
        RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        RepeatMode.OFF -> Player.REPEAT_MODE_OFF
    }

    // ── Erreurs ───────────────────────────────────────────────────────

    private fun formatPlayerError(error: PlaybackException): String {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND      -> "Fichier introuvable."
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "Connexion réseau échouée."
            PlaybackException.ERROR_CODE_DECODING_FAILED        -> "Format audio non supporté."
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED         -> "Erreur de lecture du fichier."
            else -> error.localizedMessage ?: "Erreur de lecture inconnue."
        }
    }
}