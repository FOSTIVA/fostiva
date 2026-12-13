package com.fostiva.app.dj.transition

import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Fostiva — F-Mix : gabarits de transition (de l'audacieux au sûr). Le planificateur choisit le plus ambitieux dont le risque
 * ([TransitionRisk]) reste sous le seuil de l'intensité choisie, sinon descend d'un cran.
 */
enum class TransitionMode(val label: String) {
    /** B entre en percussions/aigus puis médiums pendant que A GARDE ses graves ; échange des graves tardif, sur la phrase. */
    BASS_KEEP("keep de basse"),
    /** Fondu enchaîné par bandes (graves échangés au milieu), tempo rapproché symétriquement. */
    BLEND_BASS_SWAP("blend + échange de basses"),
    /** B entre pleine bande sur son temps 1, A perd ses graves et s'efface en filtre + écho. */
    FILTER_ECHO_OUT("sortie filtre + écho"),
    /** Coupe nette de A sur une frontière de mesure, B entre sur son temps 1 (micro-fondu anti-clic). */
    PHRASE_CUT("coupe sur phrase"),
    /** Fondu court égal-puissance sans grille (grilles non fiables). */
    SMART_FADE("fondu court"),
    /** Aucun mix préparé : le lecteur applique le fondu classique. */
    NATURAL_SEQUENCE("aucun mix"),
}

/**
 * Plan de mixage (positions dans le repère EXACT des WAV).
 *  - [mixStartAMs] : instant natif de A où le mix commence (début de mesure) ; [entryBMs] : instant natif de B qui entre à ce moment ;
 *  - [mixMs] : durée du mix en temps de SORTIE ; [speedA]/[speedB] : vitesse de lecture pendant le mix (1,0 = native) ;
 *  - [rampInMs] : glissement de tempo de A avant l'entrée de B ; [rampOutMs] : retour de B à 1,0 après la sortie de A ;
 *  - [periodOutMs] : période d'un temps en sortie (délai d'écho, courbes).
 */
class TransitionPlan(
    val mode: TransitionMode,
    val reason: String,
    val mixStartAMs: Double,
    val entryBMs: Double,
    val mixMs: Double,
    val mixBeats: Int,
    val speedA: Double,
    val speedB: Double,
    val rampInMs: Double,
    val rampOutMs: Double,
    val guardMs: Double,
    val echoTailMs: Double,
    val periodOutMs: Double,
    val intensity: FMixIntensity,
    val risk: RiskReport?,
    val bpmA: Double,
    val bpmB: Double,
) {
    val isRenderable: Boolean get() = mode != TransitionMode.NATURAL_SEQUENCE

    fun summary(): String =
        "${mode.name} (${mode.label}) intensité=${intensity.name} — $reason | " +
                (if (isRenderable) "mixA=${mixStartAMs.toLong()}ms entréeB=${entryBMs.toLong()}ms mix=${mixMs.toLong()}ms/${mixBeats}temps " +
                        "vitesseA=${"%.4f".format(speedA)} vitesseB=${"%.4f".format(speedB)} rampeIn=${rampInMs.toLong()}ms rampeOut=${rampOutMs.toLong()}ms " +
                        "bpm=${"%.1f".format(bpmA)}/${"%.1f".format(bpmB)} " else "") +
                (risk?.describe() ?: "")
}

@Singleton
class TransitionPlanner @Inject constructor(private val logger: DjLogger) {

    fun plan(a: MixProfile, b: MixProfile, intensity: FMixIntensity, label: String): TransitionPlan {
        val p = try {
            planCore(a, b, intensity)
        } catch (e: Exception) {
            logger.logError(DjLogger.Category.TRANSITION, "PLAN $label : exception — aucun mix", e)
            natural(intensity, "exception du planificateur (${e.javaClass.simpleName})", null, 0.0, 0.0)
        }
        logger.log(DjLogger.Category.TRANSITION, "PLAN $label — ${p.summary()}")
        return p
    }

    // ───────────────────────────────────────────────────────────────────────────────────────

    private fun planCore(a: MixProfile, b: MixProfile, intensity: FMixIntensity): TransitionPlan {
        val lv = MixPolicy.level(intensity)
        if (a.durationMs < DjModelConstants.MIX_MIN_TRACK_MS || b.durationMs < DjModelConstants.MIX_MIN_TRACK_MS) {
            return natural(intensity, "morceau trop court (< ${DjModelConstants.MIX_MIN_TRACK_MS / 1000}s)", null, 0.0, 0.0)
        }
        val anaA = a.tail
        val anaB = b.head
        val endA = anaA?.audibleEndMs ?: (a.durationMs - 500.0)
        val startB = anaB?.audibleStartMs ?: 0.0
        val minCutA = a.durationMs * DjModelConstants.MIX_MIN_CUT_FRACTION

        val gridA = anaA != null && anaA.hasGrid && anaA.confidence >= lv.confMin
        val gridB = anaB != null && anaB.hasGrid && anaB.confidence >= lv.confMin
        val barsA = gridA && anaA!!.downbeatPhase >= 0 && anaA.downbeatStrength >= DjModelConstants.MIX_DOWNBEAT_MIN_STRENGTH
        val barsB = gridB && anaB!!.downbeatPhase >= 0 && anaB.downbeatStrength >= DjModelConstants.MIX_DOWNBEAT_MIN_STRENGTH

        val bpmA = anaA?.bpm ?: 0.0
        val bpmB = anaB?.bpm ?: 0.0
        var risk: RiskReport? = null
        var kMap = 1.0
        var ratio = 1.0
        if (gridA && gridB) {
            val (k, r) = TransitionRisk.bestTempoMapping(bpmA, bpmB)
            kMap = k; ratio = r
            val eA = a.envelope.db(TrackEnvelope.Band.TOTAL, endA - 8_000.0, endA)
            val eB = b.envelope.db(TrackEnvelope.Band.TOTAL, startB, startB + 8_000.0)
            risk = TransitionRisk.assess(
                ratio = ratio, confA = anaA!!.confidence, confB = anaB!!.confidence,
                strengthA = if (barsA) anaA.downbeatStrength else 0f, strengthB = if (barsB) anaB.downbeatStrength else 0f,
                keySim = TransitionRisk.harmonicSimilarity(a.tailKey, b.headKey),
                voiceA = a.voice, voiceB = b.voice, energyDeltaDb = eA - eB,
            )
        }
        val tempoOk = gridA && gridB && abs(ratio - 1.0) <= lv.maxStretch

        // 1) Gabarits à chevauchement (grilles fiables des deux côtés ET tempos rapprochables).
        if (tempoOk && risk != null) {
            val bpmBe = bpmB * kMap
            val stretched = abs(ratio - 1.0) >= 0.0015
            val tStar = if (stretched) sqrt(bpmA * bpmBe) else bpmA
            val sA = if (stretched) tStar / bpmA else 1.0
            val sB = if (stretched) tStar / bpmBe else 1.0
            val pOut = 60_000.0 / tStar
            val keySim = risk.keySimilarity
            val wantBassKeep = lv.bassKeepMaxRisk > 0f && risk.score <= lv.bassKeepMaxRisk && keySim != null && keySim >= 0.78f &&
                    risk.vocal <= 0.5f && lv.midOverlap
            val wantBlend = risk.score <= lv.blendMaxRisk
            if (wantBassKeep || wantBlend) {
                for (beats in lv.mixBeatsOptions) {
                    val mixOut = beats * pOut
                    val tA = placeOverlap(a, anaA!!, barsA, mixOut * sA, minCutA, endA) ?: continue
                    val eB0 = entryOf(anaB!!, barsB, startB) ?: continue
                    val rampIn = if (abs(sA - 1.0) > 0.002) (abs(sA - 1.0) * 100 * 2_000).coerceIn(2_000.0, 8_000.0) else 0.0
                    val rampOut = if (abs(sB - 1.0) > 0.002) (abs(sB - 1.0) * 100 * 2_500).coerceIn(4_000.0, 12_000.0) else 0.0
                    val guard = if (rampOut > 0) DjModelConstants.MIX_TAIL_GUARD_MS.toDouble() else 0.0
                    if (rampIn > tA - minCutA + 1.0 && rampIn > 0) continue
                    if (!bFits(b, eB0, mixOut * sB + rampOut * (sB + 1.0) / 2.0 + guard)) continue
                    val mode = if (wantBassKeep) TransitionMode.BASS_KEEP else TransitionMode.BLEND_BASS_SWAP
                    val reason = (if (wantBassKeep) "tonalités compatibles et faible risque de voix" else "grilles fiables, risque sous le seuil") +
                            " ; mix de $beats temps ; tempo ${if (stretched) "rapproché de façon symétrique" else "déjà identique"}" +
                            (if (kMap != 1.0) " (rapport ×${"%.1f".format(kMap)})" else "")
                    return TransitionPlan(mode, reason, tA, eB0, mixOut, beats, sA, sB, rampIn, rampOut, guard, 0.0, pOut, intensity, risk, bpmA, bpmB)
                }
            }
        }

        // 2) Sortie filtre + écho / coupe sur phrase : tempos libres, mais les grilles (au moins les mesures) doivent être fiables.
        if (gridA && gridB && risk != null) {
            val pA = anaA!!.periodMs
            if (lv.echoMaxRisk > 0f && risk.score <= lv.echoMaxRisk && barsA && barsB) {
                val mixOut = lv.echoBeats * pA
                val tA = placeOverlap(a, anaA, true, mixOut, minCutA, endA)
                val eB0 = entryOf(anaB!!, true, startB)
                if (tA != null && eB0 != null && bFits(b, eB0, mixOut + 2 * pA + 1_500.0)) {
                    return TransitionPlan(
                        TransitionMode.FILTER_ECHO_OUT, "tempos ou tonalités trop éloignés pour un blend, mesures fiables : sortie en filtre + écho",
                        tA, eB0, mixOut, lv.echoBeats, 1.0, 1.0, 0.0, 0.0, 0.0, 2 * pA, pA, intensity, risk, bpmA, bpmB,
                    )
                }
            }
            if (lv.cutMaxRisk > 0f && risk.score <= lv.cutMaxRisk) {
                val tA = placeCut(anaA, barsA, minCutA, endA)
                val eB0 = entryOf(anaB!!, barsB, startB)
                if (tA != null && eB0 != null && bFits(b, eB0, 2_000.0)) {
                    return TransitionPlan(
                        TransitionMode.PHRASE_CUT, "tempos trop éloignés : coupe nette sur une frontière de ${if (barsA) "mesure" else "temps"}",
                        tA, eB0, CUT_MS, 0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, pA, intensity, risk, bpmA, bpmB,
                    )
                }
            }
        }

        // 3) Fondu court sans grille.
        val fadeMs = lv.fadeMs
        val tFade = max(minCutA, endA - fadeMs)
        val fadeLen = min(fadeMs, endA - tFade)
        if (fadeLen >= fadeMs * 0.8 && bFits(b, startB, fadeLen + 500.0)) {
            val why = when {
                !gridA || !gridB -> "grilles non fiables (A=${gridLabel(anaA, lv.confMin)} B=${gridLabel(anaB, lv.confMin)})"
                else -> "risque trop élevé pour cette intensité"
            }
            return TransitionPlan(
                TransitionMode.SMART_FADE, "$why : fondu court", tFade, startB, fadeLen, 0, 1.0, 1.0,
                0.0, 0.0, 0.0, 0.0, 500.0, intensity, risk, bpmA, bpmB,
            )
        }
        return natural(intensity, "place insuffisante pour un fondu (A termine trop tôt ou B trop court)", risk, bpmA, bpmB)
    }

    private fun natural(i: FMixIntensity, why: String, risk: RiskReport?, bpmA: Double, bpmB: Double) =
        TransitionPlan(TransitionMode.NATURAL_SEQUENCE, why, 0.0, 0.0, 0.0, 0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 500.0, i, risk, bpmA, bpmB)

    private fun gridLabel(a: BeatAnalysis?, confMin: Float): String = when {
        a == null -> "absente"
        !a.hasGrid -> "aucune"
        a.confidence >= confMin -> "ok"
        else -> "conf=${"%.2f".format(a.confidence)}<${"%.2f".format(confMin)}"
    }

    /** B doit disposer d'au moins [needMs] natifs après [entry] (et de 2 s de marge avant sa fin exacte). */
    private fun bFits(b: MixProfile, entry: Double, needMs: Double): Boolean = entry + needMs + 2_000.0 <= b.durationMs

    // ── Placement : début de mix sur A ───────────────────────────────────────────────────

    /**
     * Début de mix de A : une frontière de MESURE (ou de temps si les temps 1 ne sont pas fiables) telle que la partie de A
     * consommée par le mix ([mixNativeMs]) tienne avant sa fin audible. Parmi les 8 dernières mesures candidates on préfère
     * celle qui tombe sur une frontière de PHRASE comptée depuis la fin du morceau (8 puis 4 mesures) et où l'énergie retombe ;
     * à défaut la plus tardive.
     */
    private fun placeOverlap(a: MixProfile, ana: BeatAnalysis, bars: Boolean, mixNativeMs: Double, minCut: Double, endA: Double): Double? {
        val limit = endA + 0.5 * ana.periodMs - mixNativeMs
        val cands = starts(ana, bars, limit, if (bars) 12 else 32).filter { it >= minCut }
        if (cands.isEmpty()) return null
        val barMs = 4.0 * ana.periodMs
        val newest = cands.first()
        var best = newest
        var bestScore = -1.0
        for (t in cands) {
            if (t < newest - 8 * barMs) break
            val x = (endA - t) / barMs
            val fit = abs(x - Math.round(x))
            var score = 0.0
            if (bars && fit <= 0.25) {
                val barsToEnd = Math.round(x).toInt()
                score += if (barsToEnd % 8 == 0) 2.0 else if (barsToEnd % 4 == 0) 1.0 else 0.0
            }
            val before = a.envelope.db(TrackEnvelope.Band.TOTAL, t - 8 * barMs, t)
            val during = a.envelope.db(TrackEnvelope.Band.TOTAL, t, t + mixNativeMs)
            if (during - before < -1.5) score += 0.5
            if (score > bestScore + 1e-9) { bestScore = score; best = t }
        }
        return best
    }

    /** Coupe : la frontière de mesure la plus tardive laissant au moins 2 temps avant la fin audible. */
    private fun placeCut(ana: BeatAnalysis, bars: Boolean, minCut: Double, endA: Double): Double? =
        starts(ana, bars, endA - 2.0 * ana.periodMs, if (bars) 12 else 32).firstOrNull { it >= minCut }

    /** Entrée de B : première mesure (ou temps) à partir du premier son audible ; au-delà de MIX_MAX_ENTRY_B_MS : pas de mix aligné. */
    private fun entryOf(ana: BeatAnalysis, bars: Boolean, startB: Double): Double? {
        var k = ceil((startB - 30.0 - ana.firstBeatMs) / ana.periodMs).toInt()
        for (i in 0 until 64) {
            val t = ana.beatTimeMs(k)
            if (!bars || ana.isBarStart(k)) return if (t - startB <= DjModelConstants.MIX_MAX_ENTRY_B_MS) max(0.0, t) else null
            k++
        }
        return null
    }

    /** Débuts de mesure (ou de temps) ≤ [upTo], du plus tardif au plus ancien, jusqu'à [count] éléments. */
    private fun starts(ana: BeatAnalysis, bars: Boolean, upTo: Double, count: Int): List<Double> {
        val kMax = floor((upTo - ana.firstBeatMs) / ana.periodMs).toInt()
        val out = ArrayList<Double>(count)
        var k = kMax
        while (out.size < count && k > kMax - 600) {
            if (!bars || ana.isBarStart(k)) out.add(ana.beatTimeMs(k))
            k--
        }
        return out
    }

    companion object {
        /** Durée du micro-fondu de la coupe nette (anti-clic). */
        const val CUT_MS = 10.0
    }
}