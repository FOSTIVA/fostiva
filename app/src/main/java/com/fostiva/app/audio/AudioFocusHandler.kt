package com.fostiva.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Audio : Gestionnaire du focus audio Android
 *
 * Implémente [AudioManager.OnAudioFocusChangeListener] pour gérer
 * les interruptions audio conformément aux bonnes pratiques Android :
 *
 * | Événement               | Comportement Fostiva                        |
 * |-------------------------|--------------------------------------------|
 * | Appel entrant           | Pause immédiate, reprise auto après l'appel |
 * | Notification sonore     | Ducking (volume −50%), reprise volume plein |
 * | Autre app audio (court) | Pause, reprise auto si focus retrouvé       |
 * | Autre app audio (long)  | Pause, PAS de reprise automatique           |
 *
 * Usage :
 * ```kotlin
 * // Avant de démarrer la lecture
 * if (audioFocusHandler.requestFocus()) {
 *     vlcMediaPlayer.play(song)
 * }
 *
 * // À l'arrêt du service
 * audioFocusHandler.abandonFocus()
 * ```
 *
 * [VlcMediaPlayer] est fourni via [setPlayer] pour éviter une dépendance
 * circulaire à l'injection (AudioFocusHandler ← VlcMediaPlayer ← AudioModule).
 */
@Singleton
class AudioFocusHandler @Inject constructor(
    @ApplicationContext private val context: Context,
) : AudioManager.OnAudioFocusChangeListener {

    // ── Dépendances ───────────────────────────────────────────────────

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Injecté après construction pour éviter la dépendance circulaire. */
    private var player: VlcMediaPlayer? = null

    /**
     * Fournit la référence au lecteur VLC.
     * Doit être appelé dans [FostivaMediaService.onCreate] après l'injection Hilt.
     */
    fun setPlayer(vlcMediaPlayer: VlcMediaPlayer) {
        player = vlcMediaPlayer
    }

    // ── État interne ──────────────────────────────────────────────────

    /** True si le focus audio est actuellement détenu par Fostiva. */
    private var hasFocus: Boolean = false

    /**
     * True si la lecture était en cours avant une interruption.
     * Utilisé pour décider de la reprise automatique.
     */
    private var wasPlayingBeforeInterruption: Boolean = false

    /**
     * True si l'interruption est de type transitoire (courte durée).
     * Permet la reprise automatique à la fin de l'interruption.
     */
    private var isTransientLoss: Boolean = false

    /**
     * True si le ducking est actif (volume réduit pour une notification).
     */
    private var isDucking: Boolean = false

    // ── Volume de ducking ─────────────────────────────────────────────

    companion object {
        /** Volume normal : plein (100%). */
        private const val VOLUME_FULL = 100

        /** Volume de ducking : 50% lors d'une notification sonore. */
        private const val VOLUME_DUCK = 50
    }

    // ── Requête de focus ─────────────────────────────────────────────

    /**
     * Demande le focus audio au système Android.
     *
     * @return True si le focus est obtenu et que la lecture peut démarrer.
     */
    fun requestFocus(): Boolean {
        if (hasFocus) return true

        val result = audioManager.requestAudioFocus(buildFocusRequest())

        return when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                hasFocus = true
                Timber.d("AudioFocus : obtenu")
                true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                // Focus accordé plus tard via onAudioFocusChange
                Timber.d("AudioFocus : différé")
                false
            }
            else -> {
                Timber.w("AudioFocus : refusé (result=$result)")
                false
            }
        }
    }

    /**
     * Abandonne le focus audio. Doit être appelé :
     *   - Quand l'utilisateur appuie sur Stop
     *   - Dans [FostivaMediaService.onDestroy]
     */
    fun abandonFocus() {
        if (!hasFocus) return
        audioManager.abandonAudioFocusRequest(buildFocusRequest())
        hasFocus = false
        isDucking = false
        Timber.d("AudioFocus : abandonné")
    }

    // ── Callbacks de changement de focus ─────────────────────────────

    override fun onAudioFocusChange(focusChange: Int) {
        Timber.d("AudioFocus → focusChange=$focusChange")
        when (focusChange) {

            // ─ Gain du focus ────────────────────────────────────────
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                if (isDucking) {
                    // Rétablir le volume plein après ducking
                    player?.setVolume(VOLUME_FULL)
                    isDucking = false
                    Timber.d("AudioFocus GAIN : fin ducking → volume plein")
                } else if (wasPlayingBeforeInterruption && isTransientLoss) {
                    // Reprendre automatiquement après interruption courte
                    player?.play()
                    Timber.d("AudioFocus GAIN : reprise automatique")
                }
                wasPlayingBeforeInterruption = false
                isTransientLoss = false
            }

            // ─ Perte définitive du focus ────────────────────────────
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                isTransientLoss = false
                val isPlaying = player?.isCurrentlyPlaying ?: false
                if (isPlaying) {
                    wasPlayingBeforeInterruption = true
                    player?.pause()
                    Timber.d("AudioFocus LOSS : pause — reprise manuelle requise")
                }
            }

            // ─ Perte transitoire (appel, autre app courte durée) ────
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                isTransientLoss = true
                val isPlaying = player?.isCurrentlyPlaying ?: false
                if (isPlaying) {
                    wasPlayingBeforeInterruption = true
                    player?.pause()
                    Timber.d("AudioFocus LOSS_TRANSIENT : pause (reprise auto possible)")
                }
            }

            // ─ Perte avec ducking (notification sonore) ─────────────
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (!isDucking) {
                    isDucking = true
                    player?.setVolume(VOLUME_DUCK)
                    Timber.d("AudioFocus LOSS_TRANSIENT_CAN_DUCK : ducking → volume $VOLUME_DUCK%")
                }
            }
        }
    }

    // ── Helpers privés ────────────────────────────────────────────────

    /**
     * Construit la requête de focus audio avec les attributs Fostiva.
     * USAGE : lecture de musique, durée indéterminée.
     */
    private fun buildFocusRequest(): AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(false) // On gère le ducking manuellement
            .setOnAudioFocusChangeListener(this)
            .build()
}
