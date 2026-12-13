package com.fostiva.app.dj.transition

import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.dj.analysis.MusicalCompatibility
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Fostiva — F-Mix : politique par intensité + score de « risque de cacophonie ».
 *
 * Principe (validé) : plus le risque est élevé, plus on DESCEND dans l'échelle des gabarits
 * (BASS_KEEP → BLEND_BASS_SWAP → FILTER_ECHO_OUT / PHRASE_CUT → SMART_FADE → NATURAL_SEQUENCE) : on dégrade volontairement,
 * jamais l'inverse. Tout est règle pure et testable ; les seuils seront à ajuster avec les logs réels.
 */
internal object MixPolicy {

    class Level(
        /** Écart de tempo total toléré |ratio−1| entre A et B (réparti symétriquement : chacun en fait la moitié environ). */
        val maxStretch: Double,
        /** Confiance de grille minimale ([BeatAnalysis.confidence], du bruit blanc donne ≈ 0,5). */
        val confMin: Float,
        /** Longueurs de mix essayées dans l'ordre (en temps de la grille de sortie). */
        val mixBeatsOptions: List<Int>,
        /** Risque maximal accepté par gabarit ; ≤ 0 = gabarit désactivé à cette intensité. */
        val bassKeepMaxRisk: Float,
        val blendMaxRisk: Float,
        val echoMaxRisk: Float,
        val cutMaxRisk: Float,
        val fadeMs: Double,
        val echoBeats: Int,
        /** Le chevauchement des médiums (là où vivent les voix) est-il autorisé ? */
        val midOverlap: Boolean,
    )

    fun level(i: FMixIntensity): Level = when (i) {
        FMixIntensity.DOUX -> Level(
            maxStretch = 0.03, confMin = 0.75f, mixBeatsOptions = listOf(8, 4),
            bassKeepMaxRisk = 0f, blendMaxRisk = 0.22f, echoMaxRisk = 0f, cutMaxRisk = 0f,
            fadeMs = 5_000.0, echoBeats = 4, midOverlap = false,
        )
        FMixIntensity.NORMAL -> Level(
            maxStretch = 0.06, confMin = 0.68f, mixBeatsOptions = listOf(16, 8, 4),
            bassKeepMaxRisk = 0f, blendMaxRisk = 0.38f, echoMaxRisk = 0.60f, cutMaxRisk = 0.70f,
            fadeMs = 4_000.0, echoBeats = 4, midOverlap = true,
        )
        FMixIntensity.AUDACIEUX -> Level(
            maxStretch = 0.09, confMin = 0.60f, mixBeatsOptions = listOf(32, 16, 8),
            bassKeepMaxRisk = 0.30f, blendMaxRisk = 0.52f, echoMaxRisk = 0.70f, cutMaxRisk = 0.80f,
            fadeMs = 3_000.0, echoBeats = 8, midOverlap = true,
        )
    }
}

/** Composantes du risque (0 = sans risque, 1 = très risqué) et score global pondéré. */
class RiskReport(
    val score: Float,
    val tempo: Float,
    val grid: Float,
    val phrase: Float,
    val key: Float,
    val vocal: Float,
    val energy: Float,
    /** Similarité harmonique brute (0..1) ou null si une tonalité est inconnue. */
    val keySimilarity: Float?,
) {
    fun describe(): String =
        "risque=${"%.2f".format(score)} [tempo=${"%.2f".format(tempo)} grille=${"%.2f".format(grid)} phrase=${"%.2f".format(phrase)} " +
                "tonalité=${"%.2f".format(key)}${keySimilarity?.let { "(sim=${"%.2f".format(it)})" } ?: "(inconnue)"} " +
                "voix=${"%.2f".format(vocal)} énergie=${"%.2f".format(energy)}]"
}

internal object TransitionRisk {

    private const val W_TEMPO = 0.22f
    private const val W_GRID = 0.20f
    private const val W_PHRASE = 0.10f
    private const val W_KEY = 0.20f
    private const val W_VOCAL = 0.18f
    private const val W_ENERGY = 0.10f

    /** |ratio−1| minimal entre les grilles de A et de B, en considérant aussi les rapports ×0,5 et ×2. Renvoie (facteur k de B, ratio r). */
    fun bestTempoMapping(bpmA: Double, bpmB: Double): Pair<Double, Double> {
        var bestK = 1.0
        var bestR = bpmA / bpmB
        for (k in doubleArrayOf(1.0, 2.0, 0.5)) {
            val r = bpmA / (bpmB * k)
            if (abs(ln(r)) < abs(ln(bestR))) { bestK = k; bestR = r }
        }
        return bestK to bestR
    }

    /** Similarité harmonique de deux tonalités locales par la roue de Camelot ([MusicalCompatibility.camelotSimilarity]) ; null si l'une est inconnue. */
    fun harmonicSimilarity(a: KeyInfo, b: KeyInfo): Float? {
        if (!a.known || !b.known) return null
        return MusicalCompatibility.camelotSimilarity(a.key, a.mode, b.key, b.mode)
    }

    fun assess(
        ratio: Double,
        confA: Float, confB: Float,
        strengthA: Float, strengthB: Float,
        keySim: Float?,
        voiceA: Float?, voiceB: Float?,
        energyDeltaDb: Double,
    ): RiskReport {
        val tempo = clamp01((abs(ratio - 1.0) / 0.09).toFloat())
        val grid = clamp01(((0.88f - min(confA, confB)) / (0.88f - 0.55f)))
        val phrase = clamp01(((0.30f - min(strengthA, strengthB)) / 0.25f))
        val key = if (keySim == null) 0.45f else clamp01((0.85f - keySim) / 0.55f)
        val vocal = when {
            voiceA != null && voiceB != null -> clamp01(voiceA * voiceB)
            voiceA != null || voiceB != null -> clamp01(0.5f * (voiceA ?: voiceB)!!)
            else -> 0.25f
        }
        val energy = clamp01((abs(energyDeltaDb) / 12.0).toFloat())
        val score = W_TEMPO * tempo + W_GRID * grid + W_PHRASE * phrase + W_KEY * key + W_VOCAL * vocal + W_ENERGY * energy
        return RiskReport(clamp01(score), tempo, grid, phrase, key, vocal, energy, keySim)
    }

    private fun clamp01(v: Float): Float = max(0f, min(1f, v))
}