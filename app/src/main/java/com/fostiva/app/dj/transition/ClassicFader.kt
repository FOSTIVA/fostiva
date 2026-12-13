package com.fostiva.app.dj.transition

import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Fostiva — fondu CLASSIQUE, sans chevauchement : A baisse, puis B démarre à volume 0 et monte. Le plus simple et le plus fiable :
 * aucun décodage préalable, aucun second lecteur, uniquement le volume du lecteur.
 *
 * Fiabilité : en fin naturelle, le volume cible est RECALCULÉ à chaque pas à partir de la position réelle du lecteur (jamais incrémenté) ;
 * si le thread principal accroche, la rampe se rattrape ; si l'utilisateur recule dans le morceau, le volume revient à 1 tout seul.
 * Le volume est remis à 1 à chaque changement d'élément, skip, arrêt. Tous les pas sont à ≈ 40 ms.
 *
 * Utilisé : (1) en mode « Fondu classique » à chaque fin naturelle ; (2) en mode F-Mix partout où aucun pont n'est prêt (première
 * transition, ajout/réordonnancement, morceau non prêt à temps, appareil trop faible…) ; (3) sur skip manuel (court : 300 ms + 300 ms).
 */
class ClassicFader(
    private val scope: CoroutineScope,
    private val logger: DjLogger,
    private val setVolume: (Float) -> Unit,
    private val getVolume: () -> Float,
) {
    private var naturalJob: Job? = null
    private var inJob: Job? = null
    private var skipJob: Job? = null

    val isFadingOut: Boolean get() = naturalJob?.isActive == true || skipJob?.isActive == true

    /** Une rampe (sortie, entrée ou skip) est en cours. */
    val isBusy: Boolean get() = isFadingOut || inJob?.isActive == true

    /** Fin naturelle : lance (une seule fois) la rampe de sortie pilotée par [remainingMs]. Appelé depuis le tick de progression. */
    fun ensureNaturalFadeOut(remainingMs: () -> Long, isPlaying: () -> Boolean, fadeMs: Long, tag: String) {
        if (naturalJob?.isActive == true) return
        naturalJob = scope.launch {
            logger.log(DjLogger.Category.PLAYBACK, "FONDU classique : sortie démarrée ($tag) — reste ${remainingMs()}ms, rampe ${fadeMs}ms")
            var finished = false
            while (isActive) {
                val rem = remainingMs()
                if (!isPlaying()) break                                   // le tick relancera la rampe à la reprise
                if (rem > fadeMs + 700L) { setVolume(1f); logger.log(DjLogger.Category.PLAYBACK, "FONDU classique : sortie interrompue (position reculée, volume rétabli)"); break }
                setVolume(outGain(rem, fadeMs))
                if (rem <= 0L && !finished) { finished = true; logger.log(DjLogger.Category.PLAYBACK, "FONDU classique : volume à 0 en fin de morceau ($tag)") }
                if (rem <= -1_500L) break
                delay(STEP_MS)
            }
        }
    }

    /** Démarre B à volume 0 puis monte sur [fadeMs] (basé sur le temps écoulé). À appeler juste avant/après le démarrage de la lecture. */
    fun fadeIn(fadeMs: Long, tag: String) {
        inJob?.cancel()
        setVolume(0f)
        inJob = scope.launch {
            val t0 = System.currentTimeMillis()
            logger.log(DjLogger.Category.PLAYBACK, "FONDU classique : entrée démarrée ($tag, ${fadeMs}ms)")
            while (isActive) {
                val el = System.currentTimeMillis() - t0
                if (el >= fadeMs) break
                setVolume(inGain(el, fadeMs))
                delay(STEP_MS)
            }
            if (isActive) { setVolume(1f); logger.log(DjLogger.Category.PLAYBACK, "FONDU classique : entrée terminée ($tag)") }
        }
    }

    /** Skip manuel : baisse le volume actuel jusqu'à 0 sur [fadeMs] (temps écoulé), puis exécute [action] (qui démarre le morceau suivant). */
    fun fadeOutThen(fadeMs: Long, tag: String, action: () -> Unit) {
        skipJob?.cancel()
        naturalJob?.cancel()
        val v0 = getVolume().coerceIn(0f, 1f)
        skipJob = scope.launch {
            val t0 = System.currentTimeMillis()
            while (isActive) {
                val el = System.currentTimeMillis() - t0
                if (el >= fadeMs) break
                setVolume(v0 * outGain(max(0L, fadeMs - el), fadeMs))
                delay(STEP_MS)
            }
            if (isActive) {
                setVolume(0f)
                skipJob = null
                action()
            }
        }
    }

    /** Un nouveau changement de morceau arrive pendant un fondu de skip : on supprime l'attente (le volume est déjà bas). */
    fun cancelSkipFade(): Boolean {
        val was = skipJob?.isActive == true
        skipJob?.cancel(); skipJob = null
        return was
    }

    /** Annule toutes les rampes ; [restore] remet le volume à 1 (sauf si l'appelant sait que le volume doit rester coupé, ex. Cast). */
    fun cancelAll(restore: Boolean, reason: String) {
        val any = isFadingOut || inJob?.isActive == true
        naturalJob?.cancel(); inJob?.cancel(); skipJob?.cancel()
        naturalJob = null; inJob = null; skipJob = null
        if (restore) setVolume(1f)
        if (any) logger.log(DjLogger.Category.PLAYBACK, "FONDU classique : annulé ($reason)${if (restore) ", volume rétabli" else ""}")
    }

    companion object {
        private const val STEP_MS = 40L

        /** Gain de sortie : 1 quand il reste ≥ [fadeMs], 0 à la fin ; courbe égal-puissance (cos). */
        fun outGain(remainingMs: Long, fadeMs: Long): Float {
            if (fadeMs <= 0L) return if (remainingMs > 0) 1f else 0f
            val u = 1.0 - min(1.0, max(0.0, remainingMs.toDouble() / fadeMs))   // 0 → début de rampe, 1 → fin
            return cos(u * PI / 2.0).toFloat()
        }

        /** Gain d'entrée : 0 au démarrage, 1 après [fadeMs] ; courbe égal-puissance (sin). */
        fun inGain(elapsedMs: Long, fadeMs: Long): Float {
            if (fadeMs <= 0L) return 1f
            val u = min(1.0, max(0.0, elapsedMs.toDouble() / fadeMs))
            return sin(u * PI / 2.0).toFloat()
        }
    }
}