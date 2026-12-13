package com.fostiva.app.dj.transition

import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.analysis.KeyDetector
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * Fostiva — F-Mix : profil d'un morceau pour le mixage.
 *
 * Tout est calculé sur le PCM du cache (repère WAV = numéro d'échantillon : exact), jamais sur une estimation de temps MP3.
 *  - [TrackEnvelope] : énergie 3 bandes (graves < 200 Hz, médiums, aigus > 2,5 kHz) par pas de 512 échantillons, capturée
 *    PENDANT le décodage (aucune relecture du morceau entier) ;
 *  - loudness mesurée (moyenne gatée, graves pondérés à 30 %) → gain de normalisation appliqué au décodage ;
 *  - grille de battements + temps 1 sur les fenêtres de DÉBUT et de FIN (comme avant, mais lues dans le WAV exact) ;
 *  - tonalité LOCALE de l'intro et de l'outro ([KeyDetector]) ; énergie par mesure dérivée de l'enveloppe.
 */
class TrackEnvelope(
    val sampleRate: Int,
    val hop: Int,
    val low: FloatArray,
    val mid: FloatArray,
    val high: FloatArray,
) {
    enum class Band { LOW, MID, HIGH, TOTAL }

    val hops: Int get() = low.size
    val hopMs: Double get() = hop * 1000.0 / sampleRate

    private fun idx(ms: Double): Int = (ms * sampleRate / 1000.0 / hop).toInt().coerceIn(0, max(0, hops - 1))

    /** Énergie moyenne (dB, échelle relative au plein signal) d'une bande entre deux instants du morceau (ms). */
    fun db(band: Band, fromMs: Double, toMs: Double): Double {
        if (hops == 0) return -120.0
        val a = idx(fromMs)
        val b = max(a + 1, idx(toMs))
        var sum = 0.0
        var n = 0
        for (i in a until min(b, hops)) {
            sum += when (band) {
                Band.LOW -> low[i].toDouble()
                Band.MID -> mid[i].toDouble()
                Band.HIGH -> high[i].toDouble()
                Band.TOTAL -> (low[i] + mid[i] + high[i]).toDouble()
            }
            n++
        }
        val mean = if (n == 0) 0.0 else sum / n
        return 10.0 * log10(max(mean, 1e-12))
    }
}

/** Construit l'enveloppe en flux (appelé par le décodeur buffer par buffer, ~0,3 s de CPU par morceau de 4 min). */
internal class EnvelopeBuilder(private val sampleRate: Int, val hop: Int = ENVELOPE_HOP) {
    private val lp = arrayOf(TransitionDsp.Biquad.lowpass(LOW_HZ, sampleRate), TransitionDsp.Biquad.lowpass(LOW_HZ, sampleRate))
    private val hp = arrayOf(TransitionDsp.Biquad.highpass(HIGH_HZ, sampleRate), TransitionDsp.Biquad.highpass(HIGH_HZ, sampleRate))
    private var low = FloatArray(4096)
    private var mid = FloatArray(4096)
    private var high = FloatArray(4096)
    private var count = 0
    private var accTot = 0.0
    private var accLow = 0.0
    private var accHigh = 0.0
    private var inHop = 0
    var peak = 0f
        private set

    fun push(l: FloatArray, r: FloatArray, n: Int) {
        for (i in 0 until n) {
            val a = l[i]; val b = r[i]
            val pa = if (a < 0) -a else a
            val pb = if (b < 0) -b else b
            if (pa > peak) peak = pa
            if (pb > peak) peak = pb
            val m = (a + b) * 0.5
            val lo = lp[1].process(lp[0].process(m))
            val hi = hp[1].process(hp[0].process(m))
            accTot += m * m; accLow += lo * lo; accHigh += hi * hi
            if (++inHop == hop) flushHop()
        }
    }

    private fun flushHop() {
        if (count == low.size) { low = low.copyOf(count * 2); mid = mid.copyOf(count * 2); high = high.copyOf(count * 2) }
        val tot = accTot / hop; val lo = accLow / hop; val hi = accHigh / hop
        low[count] = lo.toFloat(); high[count] = hi.toFloat(); mid[count] = max(0.0, tot - lo - hi).toFloat()
        count++; inHop = 0; accTot = 0.0; accLow = 0.0; accHigh = 0.0
    }

    class Result(val envelope: TrackEnvelope, val loudnessDb: Double, val peak: Float)

    fun finish(): Result {
        val env = TrackEnvelope(sampleRate, hop, low.copyOf(count), mid.copyOf(count), high.copyOf(count))
        return Result(env, gatedLoudnessDb(env), peak)
    }

    companion object {
        const val ENVELOPE_HOP = 512
        const val LOW_HZ = 200.0
        const val HIGH_HZ = 2500.0
        private const val BLOCK_HOPS = 34                       // ≈ 400 ms

        /** Moyenne énergétique gatée (porte absolue −70 dB, relative −10 dB) ; graves pondérés à 30 % (ressemble à la pondération K). */
        fun gatedLoudnessDb(env: TrackEnvelope): Double {
            val blocks = ArrayList<Double>()
            var i = 0
            while (i + BLOCK_HOPS <= env.hops) {
                var s = 0.0
                for (k in i until i + BLOCK_HOPS) s += env.mid[k] + env.high[k] + 0.3 * env.low[k]
                blocks.add(s / BLOCK_HOPS)
                i += BLOCK_HOPS
            }
            if (blocks.isEmpty()) return -120.0
            val abs = blocks.filter { it > 1e-7 }
            if (abs.isEmpty()) return -120.0
            val meanAbs = abs.average()
            val rel = abs.filter { it >= meanAbs * 0.1 }
            val mean = if (rel.isEmpty()) meanAbs else rel.average()
            return 10.0 * log10(max(mean, 1e-12))
        }
    }
}

class KeyInfo(val key: String?, val mode: String?, val correlation: Float) {
    val known: Boolean get() = key != null && correlation >= DjModelConstants.KEY_MIN_CORRELATION
    override fun toString(): String = if (key == null) "inconnue" else "$key ${mode ?: ""} (corr=${"%.2f".format(correlation)}${if (known) "" else ", sous le seuil"})"
}

class MixProfile(
    val songId: Long,
    /** Durée EXACTE (échantillons décodés / fréquence), différente de la durée MediaStore (souvent ±0,5 s sur MP3). */
    val durationMs: Long,
    val loudnessDb: Double,
    val peak: Float,
    val appliedGainDb: Double,
    val tail: BeatAnalysis?,
    val head: BeatAnalysis?,
    val tailKey: KeyInfo,
    val headKey: KeyInfo,
    val envelope: TrackEnvelope,
    /** Probabilité « voix » du modèle d'instruments Jamendo (null si pas encore analysé en profondeur). */
    val voice: Float?,
    val analysisMs: Long,
)

internal object MixProfileAnalyzer {

    fun analyze(
        songId: Long,
        wav: WavFile,
        envelope: TrackEnvelope,
        loudnessDb: Double,
        peak: Float,
        appliedGainDb: Double,
        voice: Float?,
    ): MixProfile {
        val t0 = System.currentTimeMillis()
        val sr = wav.sampleRate
        val windowFrames = (DjModelConstants.MIX_ANALYSIS_WINDOW_MS * sr / 1000L).toInt()
        val keyFrames = (DjModelConstants.MIX_KEY_WINDOW_MS * sr / 1000L).toInt()
        val total = wav.frames

        val tailStart = max(0L, total - windowFrames)
        val tailWin = wav.readWindow(tailStart, windowFrames)
        val headWin = wav.readWindow(0L, windowFrames)
        val tail = tailWin?.let { runCatching { BeatAnalysisMath.analyze(it, AnalysisFocus.TAIL) }.getOrNull() }
        val head = headWin?.let { runCatching { BeatAnalysisMath.analyze(it, AnalysisFocus.HEAD) }.getOrNull() }

        val tailKey = keyOf(wav, max(0L, total - keyFrames), keyFrames, sr)
        val headKey = keyOf(wav, 0L, keyFrames, sr)

        return MixProfile(
            songId = songId, durationMs = wav.durationMs, loudnessDb = loudnessDb, peak = peak, appliedGainDb = appliedGainDb,
            tail = tail, head = head, tailKey = tailKey, headKey = headKey, envelope = envelope, voice = voice,
            analysisMs = System.currentTimeMillis() - t0,
        )
    }

    private fun keyOf(wav: WavFile, start: Long, frames: Int, sr: Int): KeyInfo {
        return try {
            val pcm = wav.readMonoPcm16(start, frames)
            if (pcm.size < sr * 2 * 6) KeyInfo(null, null, 0f)
            else KeyDetector.detect(pcm, sr).let { KeyInfo(it.key, it.mode, it.correlation) }
        } catch (_: Exception) {
            KeyInfo(null, null, 0f)
        }
    }
}