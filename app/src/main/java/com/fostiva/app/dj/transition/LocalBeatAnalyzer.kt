package com.fostiva.app.dj.transition

import com.fostiva.app.dj.util.DjLogger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

/**
 * Résultat d'une analyse rythmique LOCALE (sur la fenêtre décodée au moment du mix, pas sur le morceau entier).
 * Tous les temps sont en ms dans le repère du FICHIER.
 */
data class BeatAnalysis(
    val bpm: Double,
    val periodMs: Double,
    /** Contraste de la grille : 0 = aucune pulsation, ~1 = pulsation nette (du bruit blanc donne ~0,5). */
    val confidence: Float,
    /** Temps du battement d'indice 0 (premier de la grille dans le segment analysé). */
    val firstBeatMs: Double,
    /** Indice (0..3) du battement qui est un « 1 » de mesure ; -1 si inconnu. */
    val downbeatPhase: Int,
    val downbeatStrength: Float,
    val audibleStartMs: Double,
    val audibleEndMs: Double,
    val segmentStartMs: Double,
    val segmentEndMs: Double,
    val usedBand: String,
) {
    fun beatTimeMs(k: Int): Double = firstBeatMs + k * periodMs
    fun isBarStart(k: Int): Boolean = downbeatPhase >= 0 && Math.floorMod(k - downbeatPhase, 4) == 0
    val hasGrid: Boolean get() = bpm > 0.0 && periodMs > 0.0
}

enum class AnalysisFocus { TAIL, HEAD }

/**
 * Fostiva — DJ IA : analyse rythmique locale (maths pures, testable en JVM).
 *
 * Constat à l'origine (voir logs de session) : le BPM stocké est quantifié par pas de 10 ms entre onsets, sa
 * « confiance » vaut toujours 1,0, la phase de grille mesurée à t=0 ne se prolonge pas à 3 min, et la confiance de
 * grille tourne autour de 0,25 (le niveau du hasard). On ré-analyse donc, à la demande, UNIQUEMENT la zone
 * concernée (~40 s en fin de A / au début de B) :
 *   1. enveloppes d'attaque par bande (graves < 150 Hz = grosse caisse ; aigus > 1,5 kHz = charley/caisse claire) ;
 *   2. tempo : autocorrélation avec a priori log-gaussien autour de 120 BPM ;
 *   3. affinage : ajustement d'un peigne (BPM ±2 %, phase) qui maximise l'énergie d'attaque des graves
 *      (aligne sur la grosse caisse, pas sur le contre-temps) ;
 *   4. temps 1 de mesure : accent des graves + saut d'énergie par position modulo 4 ;
 *   5. bornes audibles (début/fin réellement sonores, hors silence de tête/queue).
 * Validé en prototype sur boucles synthétiques : erreur de tempo < 0,05 %, de phase < 10 ms.
 */
object BeatAnalysisMath {
    private const val HOP = 128
    private const val LOW_HZ = 150.0
    private const val HIGH_HZ = 1500.0
    private const val SMOOTH_HZ = 35.0
    private const val MIN_BPM = 60.0
    private const val MAX_BPM = 200.0
    private const val SPAN_MS = 40_000.0
    private const val MIN_SEGMENT_MS = 8_000.0
    private const val DOWNBEAT_MIN_BEATS = 16

    /**
     * Analyse d'un PCM 16 bits mono little-endian (sortie de PcmDecoder) : sert à l'extraction « à demeure »
     * (AudioFeatureExtractor, BeatGridExtractor) pour que BPM, confiance et grille stockés viennent du MÊME calcul
     * que le moteur de mixage. Seules les [maxSeconds] premières secondes sont converties (mémoire bornée) ; le
     * résultat est exprimé dans le repère du PCM fourni (0 = début de ce PCM).
     */
    fun analyzePcm16Mono(pcm: ByteArray, sampleRate: Int, focus: AnalysisFocus = AnalysisFocus.HEAD, maxSeconds: Int = 100): BeatAnalysis? {
        val frames = minOf(pcm.size / 2, sampleRate * maxSeconds)
        if (frames < sampleRate * 4) return null
        val bb = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val x = FloatArray(frames) { bb.get(it) / 32768f }
        return analyze(StereoAudioWindow(x, x, sampleRate, 0.0), focus)
    }

    fun analyze(window: StereoAudioWindow, focus: AnalysisFocus): BeatAnalysis? {
        val sr = window.sampleRate
        val n = window.frames
        if (n < sr * 4) return null
        val mono = FloatArray(n) { (window.left[it] + window.right[it]) * 0.5f }
        val (aStartF, aEndF) = audibleBounds(mono, sr) ?: return null
        val spanF = (SPAN_MS * sr / 1000.0).toInt()
        val segStart: Int
        val segEnd: Int
        if (focus == AnalysisFocus.TAIL) { segEnd = aEndF; segStart = (aEndF - spanF).coerceAtLeast(0) }
        else { segStart = aStartF; segEnd = (aStartF + spanF).coerceAtMost(n) }

        val audibleStartMs = window.frameToMs(aStartF.toDouble())
        val audibleEndMs = window.frameToMs(aEndF.toDouble())
        val segStartMs = window.frameToMs(segStart.toDouble())
        val segEndMs = window.frameToMs(segEnd.toDouble())
        fun noGrid(band: String) = BeatAnalysis(0.0, 0.0, 0f, 0.0, -1, 0f, audibleStartMs, audibleEndMs, segStartMs, segEndMs, band)

        if ((segEnd - segStart) * 1000.0 / sr < MIN_SEGMENT_MS) return noGrid("segment trop court")

        val (lo, hi) = envelopes(mono, segStart, segEnd, sr)
        if (lo.isEmpty()) return noGrid("enveloppe vide")
        val fr = sr.toDouble() / HOP
        val comb = FloatArray(lo.size) { lo[it] + 0.4f * hi[it] }

        var fit = fitGrid(comb, lo, fr) ?: return noGrid("aucune pulsation")
        var band = "graves"
        if (fit.confidence < 0.6f) {
            val alt = fitGrid(comb, comb, fr)
            if (alt != null && alt.confidence > fit.confidence) { fit = alt; band = "graves+aigus" }
        }
        val firstBeatMs = segStartMs + fit.phaseFrames / fr * 1000.0
        val periodMs = 60_000.0 / fit.bpm
        val (dbPhase, dbStrength) = downbeat(mono, lo, segStart, sr, fr, fit, periodMs, firstBeatMs, window)
        return BeatAnalysis(fit.bpm, periodMs, fit.confidence, firstBeatMs, dbPhase, dbStrength,
            audibleStartMs, audibleEndMs, segStartMs, segEndMs, band)
    }

    private class GridFit(val bpm: Double, val phaseFrames: Double, val confidence: Float)

    private fun envelopes(mono: FloatArray, from: Int, to: Int, sr: Int): Pair<FloatArray, FloatArray> {
        val frames = (to - from) / HOP
        if (frames < 64) return FloatArray(0) to FloatArray(0)
        val lowF = TransitionDsp.Biquad.lowpass(LOW_HZ, sr)
        val highF = TransitionDsp.Biquad.highpass(HIGH_HZ, sr)
        val alpha = 1.0 - exp(-2.0 * PI * SMOOTH_HZ / sr)
        var sl = 0.0
        var sh = 0.0
        val rawLo = FloatArray(frames)
        val rawHi = FloatArray(frames)
        for (i in 0 until frames * HOP) {
            val x = mono[from + i].toDouble()
            sl += alpha * (abs(lowF.process(x)) - sl)
            sh += alpha * (abs(highF.process(x)) - sh)
            if (i % HOP == 0) { rawLo[i / HOP] = sl.toFloat(); rawHi[i / HOP] = sh.toFloat() }
        }
        return positiveDiffNormalised(rawLo) to positiveDiffNormalised(rawHi)
    }

    private fun positiveDiffNormalised(x: FloatArray): FloatArray {
        val d = FloatArray(x.size)
        var max = 1e-9f
        for (i in 1 until x.size) { val v = x[i] - x[i - 1]; if (v > 0f) { d[i] = v; if (v > max) max = v } }
        for (i in d.indices) d[i] /= max
        return d
    }

    private fun fitGrid(tempoEnv: FloatArray, phaseEnv: FloatArray, fr: Double): GridFit? {
        val n = tempoEnv.size
        val minLag = floor(fr * 60.0 / MAX_BPM).toInt().coerceAtLeast(2)
        val maxLag = ceil(fr * 60.0 / MIN_BPM).toInt().coerceAtMost(n / 2)
        if (maxLag <= minLag) return null
        var bestLag = -1
        var bestVal = 0.0
        for (lag in minLag..maxLag) {
            var s = 0.0
            for (i in 0 until n - lag) s += tempoEnv[i] * tempoEnv[i + lag]
            s /= (n - lag)
            val bpm = 60.0 * fr / lag
            val z = ln(bpm / 120.0) / ln(2.0) / 0.9
            val v = s * exp(-0.5 * z * z)
            if (v > bestVal) { bestVal = v; bestLag = lag }
        }
        if (bestLag < 0) return null
        val bpm0 = 60.0 * fr / bestLag

        var bestScore = -1.0
        var bestBpm = bpm0
        var bestPh = 0.0
        val steps = 100
        for (s in 0..steps) {
            val bpm = bpm0 * (0.98 + 0.04 * s / steps)
            val p = fr * 60.0 / bpm
            var ph = 0.0
            while (ph < p) {
                val score = combScore(phaseEnv, ph, p)
                if (score > bestScore) { bestScore = score; bestBpm = bpm; bestPh = ph }
                ph += 1.0
            }
        }
        if (bestScore <= 0.0) return null
        val p = fr * 60.0 / bestBpm
        var sum = 0.0
        var cnt = 0
        var maxS = 0.0
        var ph = 0.0
        while (ph < p) { val s = combScore(phaseEnv, ph, p); sum += s; cnt++; if (s > maxS) maxS = s; ph += 1.0 }
        val conf = ((maxS - sum / cnt) / (maxS + 1e-9)).toFloat().coerceIn(0f, 1f)
        return GridFit(bestBpm, bestPh, conf)
    }

    private fun combScore(env: FloatArray, phase: Double, period: Double): Double {
        var sum = 0.0
        var cnt = 0
        var t = phase
        while (t < env.size - 1) { sum += env[(t + 0.5).toInt()]; cnt++; t += period }
        return if (cnt == 0) 0.0 else sum / cnt
    }

    private fun downbeat(
        mono: FloatArray, lo: FloatArray, segStart: Int, sr: Int, fr: Double,
        fit: GridFit, periodMs: Double, firstBeatMs: Double, window: StereoAudioWindow,
    ): Pair<Int, Float> {
        val p = fr * 60.0 / fit.bpm
        val beats = ((lo.size - 1 - fit.phaseFrames) / p).toInt()
        if (beats < DOWNBEAT_MIN_BEATS) return -1 to 0f
        val accent = DoubleArray(4); val jump = DoubleArray(4); val cnt = IntArray(4)
        var prevE = 0.0
        for (k in 0 until beats) {
            val j = k % 4
            accent[j] += lo[(fit.phaseFrames + k * p + 0.5).toInt().coerceIn(0, lo.size - 1)].toDouble()
            val s0 = window.msToFrame(firstBeatMs + k * periodMs).toInt().coerceIn(0, mono.size - 1)
            val s1 = window.msToFrame(firstBeatMs + (k + 1) * periodMs).toInt().coerceIn(s0, mono.size)
            var e = 0.0
            for (i in s0 until s1) e += abs(mono[i])
            e /= (s1 - s0).coerceAtLeast(1)
            if (k > 0) jump[j] += (e - prevE)
            prevE = e
            cnt[j]++
        }
        val a = DoubleArray(4) { accent[it] / cnt[it].coerceAtLeast(1) }
        val jm = DoubleArray(4) { jump[it] / cnt[it].coerceAtLeast(1) }
        val aMean = a.average() + 1e-9
        val jMean = jm.map { abs(it) }.average() + 1e-9
        val score = DoubleArray(4) { a[it] / aMean + jm[it] / jMean }
        val order = score.indices.sortedByDescending { score[it] }
        val best = score[order[0]]
        val strength = ((best - score[order[1]]) / (abs(best) + 1e-9)).toFloat().coerceIn(0f, 1f)
        return order[0] to strength
    }

    /** Début/fin réellement audibles (RMS 50 ms au-dessus de 6 % du 90e percentile), en frames. */
    private fun audibleBounds(mono: FloatArray, sr: Int): Pair<Int, Int>? {
        val frame = (sr * 0.05).toInt().coerceAtLeast(1)
        val count = mono.size / frame
        if (count < 20) return null
        val rms = FloatArray(count)
        for (f in 0 until count) {
            var s = 0.0
            for (i in f * frame until (f + 1) * frame) s += mono[i] * mono[i]
            rms[f] = kotlin.math.sqrt(s / frame).toFloat()
        }
        val sorted = rms.sortedArray()
        val p90 = sorted[(count * 0.9).toInt().coerceAtMost(count - 1)]
        if (p90 < 1e-4f) return null
        val thr = (p90 * 0.06f).coerceAtLeast(1e-4f)
        var first = 0
        while (first < count && rms[first] < thr) first++
        var last = count - 1
        while (last > first && rms[last] < thr) last--
        if (last <= first) return null
        return first * frame to ((last + 1) * frame).coerceAtMost(mono.size)
    }
}

/** Enveloppe Hilt + journalisation autour de [BeatAnalysisMath]. */
@Singleton
class LocalBeatAnalyzer @Inject constructor(private val logger: DjLogger) {
    fun analyze(window: StereoAudioWindow, focus: AnalysisFocus, label: String): BeatAnalysis? {
        val t0 = System.currentTimeMillis()
        val r = try { BeatAnalysisMath.analyze(window, focus) } catch (e: Exception) {
            logger.logError(DjLogger.Category.TRANSITION, "analyse locale $label : exception", e); null
        }
        if (r == null) {
            logger.logWarn(DjLogger.Category.TRANSITION, "analyse locale $label : fenêtre inexploitable (silence ou trop courte)")
        } else {
            logger.log(
                DjLogger.Category.TRANSITION,
                "analyse locale $label (${focus.name}) en ${System.currentTimeMillis() - t0}ms : bpm=${"%.2f".format(r.bpm)} " +
                        "conf=${"%.2f".format(r.confidence)} bande=${r.usedBand} 1erTemps=${r.firstBeatMs.toLong()}ms " +
                        "temps1(phase=${r.downbeatPhase} force=${"%.2f".format(r.downbeatStrength)}) " +
                        "audible=[${r.audibleStartMs.toLong()}..${r.audibleEndMs.toLong()}]ms segment=[${r.segmentStartMs.toLong()}..${r.segmentEndMs.toLong()}]ms",
            )
        }
        return r
    }
}