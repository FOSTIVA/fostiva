package com.fostiva.app.audio

import android.content.ComponentName
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.fostiva.app.data.model.RepeatMode
import com.fostiva.app.data.model.ShuffleMode
import com.fostiva.app.data.model.Song
import com.google.common.util.concurrent.MoreExecutors
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Connexion au MediaService
 *
 * ════════════════════════════════════════════════════════════════════
 * CORRECTION CRASH — onAddMediaItems retournait une liste vide
 * ════════════════════════════════════════════════════════════════════
 *
 * PROBLÈME (version précédente) :
 *   playSongs() envoyait un MediaItem "déclencheur" (TRIGGER_PLAY_ID) via
 *   ctrl.setMediaItem() + ctrl.prepare() + ctrl.play().
 *   onAddMediaItems() interceptait ce déclencheur et retournait une liste vide.
 *   ExoPlayer recevait 0 items après prepare() → IllegalStateException → CRASH.
 *
 * SOLUTION — Deux canaux distincts selon la nature de la commande :
 *
 *   1. Commandes métier complexes (playSongs, addToQueue, playNext…) :
 *      → Appel DIRECT à FostivaMediaService.instance?.playSongs(…)
 *      → Garanti non-null car connect() démarre le service via MediaController,
 *        et onCreate() assigne instance = this AVANT que buildAsync() complète.
 *      → Si instance est null (délai de démarrage), on enfile dans pendingCmds.
 *
 *   2. Commandes transport standard (play/pause/next/seekTo) :
 *      → Via MediaController (ctrl.play(), ctrl.pause()…)
 *      → Ces commandes sont gérées nativement par Media3 / ExoPlayer.
 *      → Si le controller n'est pas encore prêt, on enfile dans pendingCmds.
 *
 * Cette séparation élimine le besoin de onAddMediaItems() et du MediaItem
 * déclencheur. ExoPlayer ne voit plus de commandes de navigation vides.
 */
@OptIn(UnstableApi::class)
@Singleton
class MediaServiceConnection @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    // ── État ──────────────────────────────────────────────────────────────────

    private var controllerFuture:
            com.google.common.util.concurrent.ListenableFuture<MediaController>? = null

    private var controller: MediaController? = null

    /** PlaybackState exposé via le Flow statique de FostivaMediaService. */
    val playbackState: StateFlow<com.fostiva.app.data.model.PlaybackState>
        get() = FostivaMediaService.playbackState

    // ── File de commandes en attente ──────────────────────────────────────────

    private val pendingCmds = ArrayDeque<() -> Unit>()

    private fun enqueue(tag: String, cmd: () -> Unit) {
        synchronized(pendingCmds) { pendingCmds.addLast(cmd) }
        Timber.w("$tag mis en attente (service pas encore prêt)")
    }

    private fun flushPending() {
        val cmds = synchronized(pendingCmds) {
            val copy = pendingCmds.toList(); pendingCmds.clear(); copy
        }
        if (cmds.isNotEmpty()) {
            Timber.d("Exécution de ${cmds.size} commande(s) en attente")
            cmds.forEach { runCatching(it) }
        }
    }

    // ── Connexion ─────────────────────────────────────────────────────────────

    fun connect() {
        if (controller?.isConnected == true) return

        val token = SessionToken(
            context,
            ComponentName(context, FostivaMediaService::class.java),
        )
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future

        future.addListener({
            runCatching {
                controller = future.get()
                Timber.i("MediaController connecté")
                // FostivaMediaService.instance est déjà set dans onCreate() du service,
                // qui s'exécute AVANT que buildAsync() se complète.
                flushPending()
            }.onFailure { Timber.e(it, "Échec connexion MediaController") }
        }, MoreExecutors.directExecutor())
    }

    fun disconnect() {
        controller?.release()
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        synchronized(pendingCmds) { pendingCmds.clear() }
        Timber.d("MediaController déconnecté")
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Exécute [cmd] sur le service directement.
     * Si instance est null (service pas encore démarré), on enfile.
     */
    private fun withService(tag: String, cmd: (FostivaMediaService) -> Unit) {
        val svc = FostivaMediaService.instance
        if (svc != null) {
            cmd(svc)
        } else {
            enqueue(tag) {
                FostivaMediaService.instance?.let { cmd(it) }
                    ?: Timber.e("$tag : service toujours null après connexion !")
            }
        }
    }

    /**
     * Exécute [cmd] sur le MediaController.
     * Si controller non connecté, on enfile.
     */
    private fun withController(tag: String, cmd: (MediaController) -> Unit) {
        val ctrl = controller
        if (ctrl != null && ctrl.isConnected) {
            cmd(ctrl)
        } else {
            enqueue(tag) {
                controller?.takeIf { it.isConnected }?.let { cmd(it) }
                    ?: Timber.e("$tag : controller toujours null après connexion !")
            }
        }
    }

    // ── Commandes de lecture ──────────────────────────────────────────────────

    /**
     * Lance la lecture d'une liste de chansons à partir de [startIndex].
     *
     * CORRECTION CRASH : appel direct au service, PAS via MediaController.
     * Évite le crash ExoPlayer causé par onAddMediaItems retournant [] vide.
     */
    fun playSongs(songs: List<Song>, startIndex: Int = 0, shuffleMode: ShuffleMode? = null, curated: Boolean = false) {
        if (songs.isEmpty()) return
        withService("playSongs") { it.playSongs(songs, startIndex, shuffleMode, curated) }
    }

    /**
     * ▶ sans rien de chargé (page Lecture, mini-lecteur) : reprend le dernier morceau mémorisé, sinon un favori / un morceau
     * au hasard. Même point d'entrée que le widget (voir FostivaServiceResume).
     */
    fun resumeOrStart(origin: String) {
        withService("resumeOrStart") { it.resumeOrStartSession(origin) }
    }

    fun playSmartQueue(songs: List<Song>, startSong: Song?) {
        withService("playSmartQueue") { it.playSmartQueue(songs, startSong) }
    }

    /** play/pause via MediaController — commandes transport standard. */
    fun play()  { withController("play")  { it.play() } }
    fun pause() { withController("pause") { it.pause() } }
    fun next()  { withService("next")     { it.next() } }

    fun previous(positionMs: Long = 0L) {
        withService("previous") { it.previous(positionMs) }
    }

    fun seekTo(positionMs: Long) {
        withController("seekTo") { it.seekTo(positionMs) }
    }

    fun setShuffleMode(mode: ShuffleMode) {
        withService("setShuffleMode") { it.setShuffleMode(mode) }
    }

    fun setRepeatMode(mode: RepeatMode) {
        withService("setRepeatMode") { it.setRepeatMode(mode) }
    }

    fun skipToQueueIndex(index: Int) {
        withService("skipToQueueIndex") { it.skipToQueueIndex(index) }
    }

    fun playNext(song: Song) {
        withService("playNext") { it.playNext(song) }
    }

    fun addToQueue(song: Song) {
        withService("addToQueue") { it.addToQueue(song) }
    }

    fun removeFromQueue(index: Int) {
        withService("removeFromQueue") { it.removeFromQueue(index) }
    }
}