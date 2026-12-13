package com.fostiva.app.audio

import android.content.Context
import android.net.Uri
import com.fostiva.app.data.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Audio : Wrapper libVLC
 *
 * Singleton Hilt encapsulant le lecteur libVLC. Expose les commandes
 * de lecture (play, pause, stop, seek) et les événements du moteur
 * via [StateFlow].
 *
 * NOTE : La dépendance libVLC (`org.videolan.android:libvlc-all`) doit être
 * ajoutée dans build.gradle.kts et le dépôt Maven VideoLAN configuré dans
 * settings.gradle.kts. En attendant, cette classe est un stub fonctionnel
 * qui compile sans la dépendance native.
 *
 * Pour activer libVLC :
 *   1. Ajouter le dépôt : maven { url = uri("https://maven.videolan.org/repository/all") }
 *   2. Ajouter la dépendance : implementation("org.videolan.android:libvlc-all:3.6.0")
 *   3. Décommenter les blocs LibVLC / MediaPlayer ci-dessous.
 *
 * FIX : song.uri → song.filePath (champ correct dans le modèle Song).
 */
@Singleton
class VlcMediaPlayer @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    // ── État exposé ───────────────────────────────────────────────────

    /** Piste en cours de lecture. */
    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    /** True si le lecteur est en train de jouer. */
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    /** Position de lecture en millisecondes. */
    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    /** Durée totale de la piste en millisecondes. */
    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    /** True si le lecteur est en train de mettre en mémoire tampon. */
    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    /**
     * Événements ponctuels émis par le moteur VLC.
     * Observé par [FostivaMediaService] pour déclencher la navigation.
     */
    private val _event = MutableStateFlow<VlcEvent>(VlcEvent.Idle)
    val event: StateFlow<VlcEvent> = _event.asStateFlow()

    // ── Volume interne ────────────────────────────────────────────────
    private var currentVolume: Int = 100

    // ════════════════════════════════════════════════════════════════════
    // Commandes de lecture
    // ════════════════════════════════════════════════════════════════════

    /**
     * Charge et démarre la lecture d'une [Song].
     *
     * FIX : utilise [Song.filePath] (et non song.uri qui n'existe pas).
     *
     * @param song Piste à jouer.
     */
    fun play(song: Song) {
        try {
            _currentSong.value = song
            _isPlaying.value   = true
            _isBuffering.value = false
            _event.value       = VlcEvent.Playing

            // ── Intégration libVLC (décommenter quand libvlc-all est disponible) ──
            //
            // val media = Media(libVLC, Uri.parse(song.filePath)).apply {
            //     addOption(":network-caching=1500")
            //     addOption(":file-caching=1000")
            // }
            // player.media = media
            // media.release()
            // player.play()

            Timber.d("VLC play → ${song.title} (${song.filePath})")
        } catch (e: Exception) {
            Timber.e(e, "VLC : échec play() pour ${song.filePath}")
            _event.value = VlcEvent.Error("Impossible de lire : ${song.title}")
        }
    }

    /**
     * Reprend la lecture si le lecteur est en pause.
     */
    fun play() {
        if (!_isPlaying.value) {
            _isPlaying.value = true
            _event.value = VlcEvent.Playing
            // player.play()
        }
    }

    /**
     * Met en pause la lecture.
     */
    fun pause() {
        if (_isPlaying.value) {
            _isPlaying.value = false
            _event.value = VlcEvent.Paused
            // player.pause()
        }
    }

    /**
     * Bascule entre lecture et pause.
     */
    fun togglePlayPause() {
        if (_isPlaying.value) pause() else play()
    }

    /**
     * Arrête complètement la lecture et libère le média courant.
     */
    fun stop() {
        _isPlaying.value = false
        _positionMs.value = 0L
        _event.value = VlcEvent.Stopped
        // player.stop()
    }

    /**
     * Déplace la position de lecture.
     *
     * @param positionMs Position cible en millisecondes.
     */
    fun seekTo(positionMs: Long) {
        val duration = _durationMs.value
        if (duration <= 0) return
        val clamped = positionMs.coerceIn(0, duration)
        _positionMs.value = clamped
        // player.time = clamped
        Timber.d("VLC seekTo → ${clamped}ms")
    }

    /**
     * Retourne la position de lecture actuelle en millisecondes.
     */
    fun getCurrentPositionMs(): Long = _positionMs.value

    /**
     * Retourne la durée totale du média courant en millisecondes.
     */
    fun getDurationMs(): Long = _durationMs.value

    // ── Volume ───────────────────────────────────────────────────────

    /**
     * Règle le volume du lecteur (0–100).
     *
     * @param volume Niveau entre 0 (muet) et 100 (plein volume).
     */
    fun setVolume(volume: Int) {
        currentVolume = volume.coerceIn(0, 100)
        // player.volume = currentVolume
    }

    /** Retourne le volume courant (0–100). */
    fun getVolume(): Int = currentVolume

    // ── ID de session audio ──────────────────────────────────────────

    /**
     * Retourne l'ID de session audio Android de libVLC.
     * Retourne 0 si aucun média n'est chargé.
     */
    fun getAudioSessionId(): Int {
        // return player.audioSessionId
        return 0
    }

    // ── État interne ─────────────────────────────────────────────────

    /** True si le lecteur est actuellement en train de jouer. */
    val isCurrentlyPlaying: Boolean get() = _isPlaying.value

    // ── Libération ───────────────────────────────────────────────────

    /**
     * Libère les ressources libVLC.
     * Doit être appelé dans [FostivaMediaService.onDestroy].
     */
    fun release() {
        try {
            stop()
            // player.setEventListener(null)
            // player.release()
            Timber.d("VlcMediaPlayer libéré")
        } catch (e: Exception) {
            Timber.e(e, "VlcMediaPlayer : erreur lors de la libération")
        }
    }
}

// ════════════════════════════════════════════════════════════════════════
// Événements VLC
// ════════════════════════════════════════════════════════════════════════

/**
 * Événements ponctuels émis par [VlcMediaPlayer].
 * Observés par [FostivaMediaService] pour orchestrer la navigation de file.
 */
sealed class VlcEvent {
    data object Idle       : VlcEvent()
    data object Playing    : VlcEvent()
    data object Paused     : VlcEvent()
    data object Stopped    : VlcEvent()
    /** Fin naturelle d'une piste — déclenche le passage à la suivante. */
    data object EndReached : VlcEvent()
    data class  Error(val message: String) : VlcEvent()
}