package com.fostiva.app.dj.analysis

import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicLong

/**
 * Fostiva — DJ IA : coordination des analyses lourdes en arrière-plan (décodage audio, DSP, inférence TFLite/ONNX,
 * reconstruction de l'index). Objet statique (comme [com.fostiva.app.dj.transition.MixLoadGate]) : consultable
 * depuis n'importe quel Worker sans changer ses dépendances.
 *
 * CONTEXTE (voir log-20261101_003000 / log-20261101_102630) : DjDeepAnalysisWorker et ShuffleAnalysisWorker tournaient
 * EN MÊME TEMPS, chacun décodant le même morceau de son côté (3 décodages complets par morceau, 40 s en moyenne,
 * pics à 121 s pour un seul décodage). Règles désormais :
 *
 *  1. UN SEUL créneau CPU lourd à la fois ([exclusive]) : jamais deux analyses ni une analyse + une reconstruction
 *     d'index en parallèle, quel que soit le worker. File FIFO équitable. NON réentrant : un bloc passé à
 *     [exclusive] ne doit pas rappeler [exclusive].
 *  2. Le pipeline principal (DjDeepAnalysisWorker) possède la « location » ([beginDeepRun] / [renewDeepLease]) pendant qu'il
 *     travaille et réalise lui-même l'étape bpm/tonalité de ShuffleAnalysisWorker avec le MÊME décodage : le morceau n'est
 *     décodé qu'UNE fois. ShuffleAnalysisWorker s'efface tant que la location est valide ([isDeepPipelineActive]).
 *     CORRECTIF (revue de stabilité — « Forcer l'analyse » = REPLACE) : la location est maintenant rattachée à une EXÉCUTION
 *     précise (jeton [beginDeepRun]). Avant, l'exécution remplacée (annulée) rendait la location dans son `finally`, parfois
 *     APRÈS le démarrage de son remplaçante : la remplaçante perdait sa location et ShuffleAnalysisWorker se relançait
 *     en parallèle. Désormais seule l'exécution propriétaire peut renouveler / rendre la location ([endDeepRun]).
 *  3. Décodage unique : le PCM mono du morceau entier est décodé une fois à son taux natif ; les extraits 90 s
 *     (mel 16 kHz pour EffNet/MusiCNN, 44,1 kHz pour bpm/tonalité) en sont tirés par [excerpt] (découpe + même
 *     ré-échantillonnage linéaire qu'avant → mêmes entrées pour les modèles).
 */
object AnalysisPipeline {

    private val slot = Mutex()

    @Volatile
    private var holder: String = "—"

    @Volatile
    private var deepLeaseUntil: Long = 0L

    /** Jeton de l'exécution de DjDeepAnalysisWorker qui possède actuellement la location (0 = personne). */
    @Volatile
    private var deepOwnerToken: Long = 0L

    private val tokenSequence = AtomicLong(0L)

    /** Durée de validité de la location du pipeline principal ; renouvelée à chaque morceau. */
    private const val DEEP_LEASE_MS = 5 * 60_000L

    /**
     * Exécute [block] en possession exclusive du créneau d'analyse. [onContended] est appelé (une fois le créneau
     * obtenu) si l'attente a dépassé 500 ms — pour journaliser « attente de Xs, occupé par … ».
     */
    suspend fun <T> exclusive(
        owner: String,
        onContended: (waitedMs: Long, heldBy: String) -> Unit = { _, _ -> },
        block: suspend () -> T,
    ): T {
        val start = System.currentTimeMillis()
        val heldBy = holder
        slot.lock() // annulable pendant l'attente
        try {
            val waited = System.currentTimeMillis() - start
            if (waited > 500L) onContended(waited, heldBy)
            holder = owner
            return block()
        } finally {
            holder = "—"
            slot.unlock()
        }
    }

    /** Propriétaire actuel du créneau (diagnostic). */
    fun currentHolder(): String = holder

    /**
     * Début d'une exécution de DjDeepAnalysisWorker : prend la location et renvoie le JETON de cette exécution.
     * Une exécution plus récente (ex. « Forcer l'analyse » qui remplace la précédente) devient propriétaire : l'ancienne perd
     * tout droit de renouveler ou de rendre la location.
     */
    fun beginDeepRun(): Long {
        val token = tokenSequence.incrementAndGet()
        deepOwnerToken = token
        deepLeaseUntil = System.currentTimeMillis() + DEEP_LEASE_MS
        return token
    }

    /** true si [token] est encore l'exécution propriétaire (aucune exécution plus récente n'a pris le relais). */
    fun isDeepRunCurrent(token: Long): Boolean = token != 0L && deepOwnerToken == token

    /** Renouvelle la location — sans effet si [token] n'est plus propriétaire (exécution remplacée). */
    fun renewDeepLease(token: Long) {
        if (isDeepRunCurrent(token)) deepLeaseUntil = System.currentTimeMillis() + DEEP_LEASE_MS
    }

    /**
     * Fin d'une exécution : rend la location SEULEMENT si [token] en est encore propriétaire. Renvoie true dans ce cas (l'appelant
     * peut alors relancer ShuffleAnalysisWorker pour le reste), false si une exécution plus récente a pris le relais (rien à faire).
     */
    fun endDeepRun(token: Long): Boolean {
        if (!isDeepRunCurrent(token)) return false
        deepOwnerToken = 0L
        deepLeaseUntil = 0L
        return true
    }

    /** true tant que DjDeepAnalysisWorker travaille (il réalise alors lui-même l'étape bpm/tonalité). */
    fun isDeepPipelineActive(): Boolean = System.currentTimeMillis() < deepLeaseUntil

    /**
     * true si le morceau tient dans la limite de décodage (voir [PcmDecoder.MAX_DECODE_MS]). Au-delà, le PCM entier
     * serait tronqué : les extraits « au milieu » se font alors par les anciens décodages ciblés (seek).
     */
    fun canShare(durationMs: Long): Boolean = durationMs in 1..PcmDecoder.MAX_DECODE_MS

    /** Extrait prêt pour une étape d'analyse, avec ses repères (pour les logs). */
    class Excerpt(val audio: DecodedAudio, val startMs: Long, val durationMs: Long, val whole: Boolean)

    /**
     * Tire d'un décodage complet l'extrait représentatif (au milieu, [excerptMs]) ré-échantillonné à [targetRate] ;
     * morceau plus court que [minForExcerptMs] : le morceau entier. Le centrage utilise la durée RÉELLEMENT décodée
     * (plus fiable que la durée MediaStore).
     */
    fun excerpt(full: DecodedAudio, targetRate: Int, excerptMs: Long, minForExcerptMs: Long): Excerpt {
        val totalMs = (full.pcm16Mono.size / 2) * 1000L / full.sampleRate
        return if (totalMs > minForExcerptMs) {
            val start = ((totalMs - excerptMs) / 2).coerceAtLeast(0L)
            Excerpt(PcmDecoder.resample(PcmDecoder.slice(full, start, excerptMs), targetRate), start, excerptMs, whole = false)
        } else {
            Excerpt(PcmDecoder.resample(full, targetRate), 0L, totalMs, whole = true)
        }
    }
}