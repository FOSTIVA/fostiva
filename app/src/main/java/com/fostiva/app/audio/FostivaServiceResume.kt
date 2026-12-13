package com.fostiva.app.audio

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Fostiva — Reprise de la lecture (Préférences › Reprise de la lecture), côté service.
 *
 *  • MODE D'ÉCOUTE (Linéaire / Shuffle / DJ IA) : mémorisé à chaque changement si « Mémoriser le mode d'écoute » est
 *    activé (défaut), restauré au démarrage du service. La RÉPÉTITION n'est jamais mémorisée.
 *  • DERNIER MORCEAU : si « Mémoriser le dernier morceau » est activé (défaut : non), l'identifiant du morceau et sa
 *    position sont enregistrés (au changement de morceau, toutes les 10 s au plus, à la pause et à l'arrêt du service).
 *  • ▶ SANS RIEN DE CHARGÉ (widget, page Lecture, mini-lecteur) : [resumeOrStartSession] reprend le morceau mémorisé,
 *    sinon un favori au hasard, sinon un morceau au hasard (voir [PlaybackResumePlanner]).
 *
 * Rien n'est chargé au lancement : le dernier morceau n'influence donc pas le DJ IA tant que l'utilisateur n'appuie pas sur ▶.
 * Journal : catégorie PLAYBACK, préfixe « [Reprise] ».
 */

/** Écritures DataStore hors du scope du service (qui est annulé dans onDestroy juste après la dernière sauvegarde). */
private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private const val POSITION_SAVE_INTERVAL_MS = 10_000L
private const val POSITION_SAVE_MIN_DELTA_MS = 2_000L
private const val END_OF_TRACK_MARGIN_MS = 3_000L
private const val RESUME_GUARD_MS = 1_500L

internal fun FostivaMediaService.resumeLog(message: String) =
    djLogger.log(DjLogger.Category.PLAYBACK, "[Reprise] $message")

/** Restaure le mode d'écoute au démarrage puis suit les deux interrupteurs en direct (aucun redémarrage nécessaire). */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.startResumePreferenceObserver() {
    mainScope.launch {
        rememberListenModePref = userPreferences.rememberListenMode.first()
        rememberLastSongPref   = userPreferences.rememberLastSong.first()

        if (rememberListenModePref) {
            val saved = userPreferences.lastListenMode.first()
            val before = queueManager.currentShuffleMode
            if (before != saved) queueManager.setShuffleMode(saved)
            resumeLog("mode d'écoute restauré au démarrage : ${saved.name} (avant : ${before.name}) — la répétition n'est jamais mémorisée")
        } else {
            resumeLog("mémorisation du mode d'écoute DÉSACTIVÉE : mode de départ ${queueManager.currentShuffleMode.name}")
        }
        resumeLog("mémorisation du dernier morceau ${if (rememberLastSongPref) "ACTIVÉE" else "désactivée"}")
        lastPersistedMode = queueManager.currentShuffleMode
        resumeObserverReady = true
        emitState()   // publie le mode restauré à l'interface (page Lecture)

        launch {
            userPreferences.rememberListenMode.drop(1).distinctUntilChanged().collect { enabled ->
                rememberListenModePref = enabled
                resumeLog("réglage « mémoriser le mode d'écoute » = $enabled")
                if (enabled) { lastPersistedMode = null; persistListenState() }
            }
        }
        userPreferences.rememberLastSong.drop(1).distinctUntilChanged().collect { enabled ->
            rememberLastSongPref = enabled
            lastPersistedSongId = null
            resumeLog("réglage « mémoriser le dernier morceau » = $enabled" + if (!enabled) " (morceau et position effacés par les préférences)" else "")
            if (enabled) persistListenState(forcePosition = true)
        }
    }
}

/**
 * Appelée à chaque [emitState] (≈ toutes les 500 ms en lecture) : publie le mode d'écoute à l'interface puis enregistre,
 * seulement si quelque chose a changé, le mode et/ou le dernier morceau + position. Très léger : simples comparaisons.
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.persistListenState(forcePosition: Boolean = false) {
    val mode = queueManager.currentShuffleMode
    FostivaMediaService._listenMode.value = mode
    if (!resumeObserverReady) return   // restauration pas encore faite : on n'écrase surtout pas la valeur mémorisée

    if (rememberListenModePref && mode != lastPersistedMode) {
        lastPersistedMode = mode
        persistScope.launch { userPreferences.setLastListenMode(mode) }
        resumeLog("mode d'écoute mémorisé : ${mode.name}")
    }

    if (!rememberLastSongPref) return
    val song = queueManager.currentSong ?: return
    val now = SystemClock.elapsedRealtime()
    val position = normalizedPositionMs()
    val songChanged = lastPersistedSongId != song.id
    val due = now - lastPersistedPositionAtMs >= POSITION_SAVE_INTERVAL_MS && abs(position - lastPersistedPositionMs) >= POSITION_SAVE_MIN_DELTA_MS
    if (songChanged || due || forcePosition) {
        val pos = if (songChanged && !forcePosition) 0L else position
        lastPersistedSongId = song.id
        lastPersistedPositionMs = pos
        lastPersistedPositionAtMs = now
        persistScope.launch { userPreferences.setLastPlaybackPosition(song.id, pos) }
        if (songChanged || forcePosition) resumeLog("dernier morceau mémorisé : song=${song.id} '${song.title}' à ${pos}ms")
    }
}

/** Position à mémoriser : 0 si on est dans les dernières secondes du morceau (on le reprendrait pour rien). */
@OptIn(UnstableApi::class)
private fun FostivaMediaService.normalizedPositionMs(): Long {
    val pos = runCatching { logicalPositionMs() }.getOrDefault(0L)
    val dur = runCatching { logicalDurationMs() }.getOrDefault(0L)
    return if (dur > 0 && pos > dur - END_OF_TRACK_MARGIN_MS) 0L else pos
}

/**
 * ▶ alors que rien n'est chargé : reprend le morceau mémorisé (à sa position) ou tire un favori / un morceau au hasard,
 * dans le mode d'écoute courant. Une seule reprise à la fois (anti double-appui).
 */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.resumeOrStartSession(origin: String) {
    if (resumeInProgress) { resumeLog("▶ ($origin) ignoré : une reprise est déjà en cours"); return }
    resumeInProgress = true
    mainScope.launch {
        try {
            val plan = resumePlanner.buildPlan()
            if (plan == null) { resumeLog("▶ ($origin) : rien à lancer (bibliothèque vide)"); return@launch }
            resumeLog(
                "▶ ($origin) → ${plan.source.label} · mode ${queueManager.currentShuffleMode.name} · file de ${plan.songs.size} morceau(x) · " +
                        "départ index ${plan.startIndex} à ${plan.positionMs}ms",
            )
            playSongs(plan.songs, plan.startIndex, shuffleMode = null, curated = false)
            if (plan.positionMs > 0L) seekTo(plan.positionMs)
        } catch (e: Exception) {
            djLogger.logError(DjLogger.Category.PLAYBACK, "[Reprise] ▶ ($origin) a échoué", e)
        } finally {
            delay(RESUME_GUARD_MS)   // laisse l'état « en lecture » se publier avant de ré-accepter un appui
            resumeInProgress = false
        }
    }
}

/** Vrai quand ▶ n'a rien à reprendre : aucun morceau courant ni élément chargé. */
@OptIn(UnstableApi::class)
internal fun FostivaMediaService.isNothingLoaded(): Boolean =
    queueManager.currentSong == null && player.mediaItemCount == 0