package com.fostiva.app.dj.analysis

import com.fostiva.app.dj.transition.TransitionDsp
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fostiva — DJ IA : détection de tonalité (Krumhansl-Schmuckler) sur de VRAIS pics spectraux.
 *
 * Constat (logs de session) : la tonalité était `null` pour 100 % des morceaux. Cause : le chroma historique
 * (AudioFeatureExtractor.computeChroma) répartit les bins d'une FFT 2048 @44,1 kHz (21,5 Hz/bin) entre 12 classes ;
 * en dessous de ~300 Hz un demi-ton est plus étroit qu'un bin, et la grosse caisse/les percussions noient le reste :
 * la corrélation n'atteignait jamais 0,5.
 *
 * Ici : décimation à ~11 kHz, FFT 4096 (2,7 Hz/bin), pics 110–2 500 Hz interpolés (parabole sur log-magnitude),
 * chaque pic pondéré par √magnitude et normalisé par trame, estimation du DIAPASON réel du morceau (moyenne
 * circulaire des écarts au demi-ton) puis chroma → corrélation avec les profils majeur/mineur. Validé en prototype
 * sur accords synthétiques avec batterie (diapason ±0,05 demi-ton, corrélation 0,8–0,9). Le résultat journalise
 * toujours la corrélation obtenue : le seuil [DjModelConstants.KEY_MIN_CORRELATION] doit être réglé d'après de vrais morceaux.
 */
object KeyDetector {

    class Result(
        val key: String?,
        val mode: String?,
        val correlation: Float,
        val runnerUpCorrelation: Float,
        val tuningCents: Int,
        val frames: Int,
    )

    private const val N = 4096
    private const val HOP = 2048
    private const val TARGET_RATE = 11_025.0
    private const val MIN_HZ = 110.0
    private const val MAX_HZ = 2_500.0
    private const val PEAK_RELATIVE_THRESHOLD = 0.05

    private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)
    private val NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    private val EMPTY = Result(null, null, 0f, 0f, 0, 0)

    /** [pcm16Mono] : PCM 16 bits little-endian mono (sortie de PcmDecoder). */
    fun detect(pcm16Mono: ByteArray, sampleRate: Int): Result {
        val n = pcm16Mono.size / 2
        if (n < sampleRate * 6 || sampleRate <= 0) return EMPTY
        val bb = ByteBuffer.wrap(pcm16Mono).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

        // Décimation (passe-bas 2×Butterworth puis 1 échantillon sur `factor`).
        val factor = max(1, round(sampleRate / TARGET_RATE).toInt())
        val rate = sampleRate.toDouble() / factor
        val lp1 = TransitionDsp.Biquad.lowpass(rate * 0.4, sampleRate)
        val lp2 = TransitionDsp.Biquad.lowpass(rate * 0.4, sampleRate)
        val y = FloatArray(n / factor)
        for (i in 0 until y.size * factor) {
            val v = lp2.process(lp1.process(bb.get(i) / 32768.0))
            if (i % factor == 0) y[i / factor] = v.toFloat()
        }
        if (y.size < N * 4) return EMPTY

        val win = DoubleArray(N) { 0.5 - 0.5 * cos(2.0 * PI * it / N) }
        val lo = (MIN_HZ * N / rate).toInt().coerceAtLeast(2)
        val hi = (MAX_HZ * N / rate).toInt().coerceAtMost(N / 2 - 2)
        val re = DoubleArray(N)
        val im = DoubleArray(N)
        val mag = DoubleArray(N / 2)
        val pitches = ArrayList<Double>()
        val weights = ArrayList<Double>()
        var frames = 0

        var start = 0
        while (start + N <= y.size) {
            for (i in 0 until N) { re[i] = y[start + i] * win[i]; im[i] = 0.0 }
            TransitionDsp.fft(re, im)
            var mx = 1e-12
            for (k in lo..hi) { mag[k] = sqrt(re[k] * re[k] + im[k] * im[k]); if (mag[k] > mx) mx = mag[k] }
            mag[lo - 1] = sqrt(re[lo - 1] * re[lo - 1] + im[lo - 1] * im[lo - 1])
            mag[hi + 1] = sqrt(re[hi + 1] * re[hi + 1] + im[hi + 1] * im[hi + 1])
            val framePitches = ArrayList<Double>()
            val frameWeights = ArrayList<Double>()
            var total = 1e-12
            for (k in lo..hi) {
                val m = mag[k]
                if (m > mag[k - 1] && m >= mag[k + 1] && m > PEAK_RELATIVE_THRESHOLD * mx) {
                    val a = ln(mag[k - 1] + 1e-12)
                    val b = ln(m + 1e-12)
                    val c = ln(mag[k + 1] + 1e-12)
                    val denom = a - 2 * b + c
                    val d = if (denom == 0.0) 0.0 else (0.5 * (a - c) / denom).coerceIn(-0.5, 0.5)
                    val freq = (k + d) * rate / N
                    framePitches.add(12.0 * ln(freq / 440.0) / ln(2.0) + 69.0)
                    val w = sqrt(m / mx)
                    frameWeights.add(w)
                    total += w
                }
            }
            for (i in framePitches.indices) { pitches.add(framePitches[i]); weights.add(frameWeights[i] / total) }
            frames++
            start += HOP
        }
        if (pitches.isEmpty()) return EMPTY

        // Diapason réel : moyenne circulaire des écarts au demi-ton le plus proche.
        var sx = 0.0
        var sy = 0.0
        for (i in pitches.indices) {
            val dev = pitches[i] - round(pitches[i])
            sx += weights[i] * cos(2.0 * PI * dev)
            sy += weights[i] * sin(2.0 * PI * dev)
        }
        val tuning = atan2(sy, sx) / (2.0 * PI)

        val chroma = DoubleArray(12)
        for (i in pitches.indices) chroma[Math.floorMod(round(pitches[i] - tuning).toInt(), 12)] += weights[i]

        var best = -2.0
        var second = -2.0
        var bestKey = 0
        var bestMode = "major"
        for (shift in 0..11) {
            val rotated = DoubleArray(12) { chroma[(it + shift) % 12] }
            for ((profile, mode) in listOf(MAJOR to "major", MINOR to "minor")) {
                val r = pearson(rotated, profile)
                if (r > best) { second = best; best = r; bestKey = shift; bestMode = mode }
                else if (r > second) second = r
            }
        }
        val ok = best >= DjModelConstants.KEY_MIN_CORRELATION
        return Result(if (ok) NAMES[bestKey] else null, if (ok) bestMode else null, best.toFloat(), second.toFloat(), (tuning * 100).toInt(), frames)
    }

    private fun pearson(a: DoubleArray, b: DoubleArray): Double {
        val ma = a.average()
        val mb = b.average()
        var num = 0.0
        var da = 0.0
        var db = 0.0
        for (i in a.indices) { val x = a[i] - ma; val y = b[i] - mb; num += x * y; da += x * x; db += y * y }
        val den = sqrt(da * db)
        return if (den < 1e-12) 0.0 else num / den
    }
}