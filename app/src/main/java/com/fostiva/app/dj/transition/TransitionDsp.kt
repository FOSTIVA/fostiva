package com.fostiva.app.dj.transition

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Fostiva — DJ IA : briques DSP PURES du moteur de transition (aucune dépendance Android : testable en JVM).
 *
 *  - [Biquad] / [splitThreeBands] : séparation graves/médiums/aigus Linkwitz-Riley 4 (somme plate en amplitude),
 *    nécessaire à l'échange de basses (« bass swap ») : jamais deux lignes de basse en même temps.
 *  - [wsola] : étirement temporel à ratio VARIABLE (hauteur préservée), pour caler B sur le tempo de A puis le
 *    ramener à sa vitesse naturelle une fois A sorti. La reprise [WsolaResult.resumeInputFrame] est EXACTE tant que
 *    la fin du rendu est à ratio 1 : le lecteur peut reprendre B là où le clip s'arrête sans saut.
 *  - [StreamResampler] : ré-échantillonnage en flux (sinc fenêtré) vers la fréquence unique du cache F-Mix.
 *  - [sweepLowpass], [echoWet] : effets de la sortie « filtre + écho ».
 *  - [resample] (linéaire, conservé pour compatibilité), [softLimit], [rmsDb], [smoothstep], [ceilToGrid].
 *  L'écriture WAV est désormais dans WavIo.kt (en-tête corrigé en fin de flux, 16 bits).
 */
internal object TransitionDsp {

    /** Plus petit multiple de [grid] supérieur ou égal à [v] (alignement des raccords sur les blocs de 100 ms du lecteur). */
    fun ceilToGrid(v: Long, grid: Int): Long = ((v + grid - 1) / grid) * grid
    fun floorToGrid(v: Long, grid: Int): Long = (v / grid) * grid

    class Biquad private constructor(
        private val b0: Double, private val b1: Double, private val b2: Double,
        private val a1: Double, private val a2: Double,
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        companion object {
            private const val BUTTERWORTH_Q = 0.7071067811865476

            fun lowpass(fc: Double, sampleRate: Int, q: Double = BUTTERWORTH_Q): Biquad {
                val w0 = 2.0 * PI * fc / sampleRate
                val cosw = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                return Biquad(((1 - cosw) / 2) / a0, (1 - cosw) / a0, ((1 - cosw) / 2) / a0, (-2 * cosw) / a0, (1 - alpha) / a0)
            }

            fun highpass(fc: Double, sampleRate: Int, q: Double = BUTTERWORTH_Q): Biquad {
                val w0 = 2.0 * PI * fc / sampleRate
                val cosw = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                return Biquad(((1 + cosw) / 2) / a0, (-(1 + cosw)) / a0, ((1 + cosw) / 2) / a0, (-2 * cosw) / a0, (1 - alpha) / a0)
            }
        }
    }

    private fun cascade(x: FloatArray, vararg filters: Biquad): FloatArray {
        val out = FloatArray(x.size)
        for (i in x.indices) {
            var v = x[i].toDouble()
            for (f in filters) v = f.process(v)
            out[i] = v.toFloat()
        }
        return out
    }

    /** [graves, médiums, aigus] (LR4, coupures [lowHz] et [highHz]). Le chemin des graves est compensé en phase. */
    fun splitThreeBands(x: FloatArray, sampleRate: Int, lowHz: Double, highHz: Double): Array<FloatArray> {
        val low1 = cascade(x, Biquad.lowpass(lowHz, sampleRate), Biquad.lowpass(lowHz, sampleRate))
        val rest = cascade(x, Biquad.highpass(lowHz, sampleRate), Biquad.highpass(lowHz, sampleRate))
        val mid = cascade(rest, Biquad.lowpass(highHz, sampleRate), Biquad.lowpass(highHz, sampleRate))
        val high = cascade(rest, Biquad.highpass(highHz, sampleRate), Biquad.highpass(highHz, sampleRate))
        val lowLp = cascade(low1, Biquad.lowpass(highHz, sampleRate), Biquad.lowpass(highHz, sampleRate))
        val lowHp = cascade(low1, Biquad.highpass(highHz, sampleRate), Biquad.highpass(highHz, sampleRate))
        val low = FloatArray(x.size) { lowLp[it] + lowHp[it] }
        return arrayOf(low, mid, high)
    }

    class WsolaResult(val left: FloatArray, val right: FloatArray, val resumeInputFrame: Long)

    private const val WS_N = 2048
    private const val WS_HS = WS_N / 2
    private const val WS_TOL = 512
    private const val WS_DEC = 4

    /**
     * WSOLA stéréo à ratio variable. [ratioAt] (frame de sortie) = frames d'entrée consommées par frame de sortie
     * (<1 ralentit, >1 accélère). Entrée lue à partir de [startFrame]. Les offsets d'alignement sont choisis sur le
     * mono ; ils sont identiques pour les deux canaux (image stéréo préservée).
     */
    fun wsola(inL: FloatArray, inR: FloatArray, startFrame: Int, outFrames: Int, ratioAt: (Int) -> Double): WsolaResult {
        val guide = FloatArray(inL.size) { (inL[it] + inR[it]) * 0.5f }
        val win = FloatArray(WS_N) { (0.5 - 0.5 * cos(2.0 * PI * it / WS_N)).toFloat() }
        val outL = FloatArray(outFrames + 2 * WS_N)
        val outR = FloatArray(outFrames + 2 * WS_N)
        val tmpl = FloatArray(WS_N / WS_DEC)

        var o = -WS_HS
        var pos = startFrame - WS_HS * ratioAt(0)
        var prev = Int.MIN_VALUE
        var last = startFrame
        var lastO = 0

        while (o < outFrames + WS_HS) {
            val nominal = Math.round(pos).toInt()
            var chosen = nominal
            if (prev != Int.MIN_VALUE) {
                var j = 0
                var idx = prev + WS_HS
                while (j < tmpl.size) { tmpl[j] = if (idx in guide.indices) guide[idx] else 0f; idx += WS_DEC; j++ }
                var best = Float.MAX_VALUE
                var c = nominal - WS_TOL
                while (c <= nominal + WS_TOL) {
                    val e = mismatch(guide, c, tmpl, best)
                    if (e < best) { best = e; chosen = c }
                    c += WS_DEC
                }
                val centre = chosen
                for (c2 in centre - WS_DEC + 1 until centre + WS_DEC) {
                    if (c2 == centre) continue
                    val e = mismatch(guide, c2, tmpl, best)
                    if (e < best) { best = e; chosen = c2 }
                }
            }
            for (i in 0 until WS_N) {
                val oi = o + i
                if (oi < 0 || oi >= outL.size) continue
                val si = chosen + i
                if (si < 0 || si >= inL.size) continue
                val w = win[i]
                outL[oi] += w * inL[si]
                outR[oi] += w * inR[si]
            }
            prev = chosen; last = chosen; lastO = o
            pos += WS_HS * ratioAt(o.coerceAtLeast(0))
            o += WS_HS
        }
        val resume = last.toLong() + (outFrames - lastO)
        return WsolaResult(outL.copyOf(outFrames), outR.copyOf(outFrames), resume)
    }

    private fun mismatch(guide: FloatArray, start: Int, tmpl: FloatArray, bestSoFar: Float): Float {
        var e = 0f
        var idx = start
        for (j in tmpl.indices) {
            val g = if (idx in guide.indices) guide[idx] else 0f
            val d = g - tmpl[j]
            e += d * d
            if (e >= bestSoFar) return e
            idx += WS_DEC
        }
        return e
    }

    /** Ré-échantillonnage linéaire (cas rare : A et B n'ont pas la même fréquence ; qualité suffisante pour un clip). */
    fun resample(x: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || x.isEmpty()) return x
        val ratio = toRate.toDouble() / fromRate
        val n = (x.size * ratio).toInt().coerceAtLeast(1)
        return FloatArray(n) { i ->
            val src = i / ratio
            val i0 = src.toInt().coerceIn(0, x.size - 1)
            val i1 = (i0 + 1).coerceAtMost(x.size - 1)
            val f = (src - i0).toFloat()
            x[i0] + (x[i1] - x[i0]) * f
        }
    }

    /** FFT radix-2 en place (taille = puissance de 2). */
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wlr = cos(ang)
            val wli = sin(ang)
            val half = len / 2
            var i = 0
            while (i < n) {
                var wr = 1.0
                var wi = 0.0
                for (k in 0 until half) {
                    val a = i + k
                    val b = a + half
                    val vr = re[b] * wr - im[b] * wi
                    val vi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - vr; im[b] = im[a] - vi
                    re[a] += vr; im[a] += vi
                    val nwr = wr * wlr - wi * wli
                    wi = wr * wli + wi * wlr
                    wr = nwr
                }
                i += len
            }
            len = len shl 1
        }
    }

    fun smoothstep(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return x * x * (3.0 - 2.0 * x)
    }

    /** Limiteur doux statique : transparent sous 80 % du plafond, saturation tanh au-dessus (jamais d'écrêtage dur). */
    fun softLimit(x: Float, ceiling: Float): Float {
        val a = abs(x)
        val knee = ceiling * 0.8f
        if (a <= knee) return x
        val y = knee + (ceiling - knee) * tanh(((a - knee) / (ceiling - knee)).toDouble()).toFloat()
        return if (x < 0f) -y else y
    }

    fun rmsDb(l: FloatArray, r: FloatArray, from: Int, to: Int): Double {
        val a = from.coerceIn(0, l.size)
        val b = to.coerceIn(a, l.size)
        if (b <= a) return -120.0
        var s = 0.0
        for (i in a until b) { val m = (l[i] + r[i]) * 0.5; s += m * m }
        val rms = sqrt(s / (b - a))
        return if (rms < 1e-6) -120.0 else 20.0 * kotlin.math.log10(rms)
    }

    /**
     * Ré-échantillonneur EN FLUX (sinc fenêtré de Hann, 24 points, 128 phases) : appelé buffer par buffer par le décodeur,
     * sans jamais garder le morceau en mémoire. Passe-bas à 0,97 × Nyquist de la plus basse des deux fréquences (pas de repliement).
     * Utilisé uniquement quand la source n'est pas déjà à la fréquence du cache (cas 48 kHz, 96 kHz…).
     */
    class StreamResampler(private val fromRate: Int, private val toRate: Int) {
        private val half = 12
        private val phases = 128
        private val step = fromRate.toDouble() / toRate
        private val cutoff = min(1.0, toRate.toDouble() / fromRate) * 0.97
        private val table: Array<FloatArray> = Array(phases + 1) { p ->
            val frac = p.toDouble() / phases
            FloatArray(2 * half) { idx ->
                val j = idx - half + 1                      // j ∈ [1-half, half]
                val x = j - frac
                val w = 0.5 + 0.5 * cos(PI * x / half)       // Hann
                (cutoff * sinc(cutoff * x) * w).toFloat()
            }
        }
        private var bufL = FloatArray(half)
        private var bufR = FloatArray(half)
        private var bufLen = half                            // `half` zéros de tête (début de flux)
        private var base = -half.toLong()                    // indice absolu (entrée) de buf[0]
        private var pos = 0.0                                // indice absolu (entrée) du prochain échantillon de sortie

        private fun sinc(x: Double): Double = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)

        /** Capacité de sortie à prévoir pour [n] frames d'entrée. */
        fun maxOutput(n: Int): Int = (n / step).toInt() + 16

        fun process(l: FloatArray, r: FloatArray, n: Int, outL: FloatArray, outR: FloatArray): Int {
            append(l, r, n)
            return drain(outL, outR, finalPass = false)
        }

        /** Fin de flux : complète avec des zéros pour sortir les derniers échantillons. */
        fun flush(outL: FloatArray, outR: FloatArray): Int {
            val zeros = FloatArray(half + 2)
            append(zeros, zeros, zeros.size)
            return drain(outL, outR, finalPass = true)
        }

        private fun append(l: FloatArray, r: FloatArray, n: Int) {
            if (bufLen + n > bufL.size) {
                val cap = max(bufLen + n, bufL.size * 2)
                bufL = bufL.copyOf(cap); bufR = bufR.copyOf(cap)
            }
            System.arraycopy(l, 0, bufL, bufLen, n)
            System.arraycopy(r, 0, bufR, bufLen, n)
            bufLen += n
        }

        private fun drain(outL: FloatArray, outR: FloatArray, finalPass: Boolean): Int {
            var o = 0
            val lastAbs = base + bufLen
            while (true) {
                val i0 = floor(pos).toLong()
                if (i0 + half >= lastAbs) break                 // pas assez d'entrée à droite
                if (o >= outL.size) break
                val frac = pos - i0
                val k = table[(frac * phases + 0.5).toInt().coerceIn(0, phases)]
                var accL = 0.0
                var accR = 0.0
                val start = (i0 - base).toInt() - half + 1
                for (t in 0 until 2 * half) {
                    val idx = start + t
                    if (idx < 0 || idx >= bufLen) continue
                    accL += k[t] * bufL[idx]; accR += k[t] * bufR[idx]
                }
                outL[o] = accL.toFloat(); outR[o] = accR.toFloat(); o++
                pos += step
            }
            // On ne garde que l'historique utile (half points avant le prochain échantillon).
            val keepFrom = (floor(pos).toLong() - half + 1 - base).toInt().coerceIn(0, bufLen)
            if (keepFrom > 0 && !finalPass) {
                System.arraycopy(bufL, keepFrom, bufL, 0, bufLen - keepFrom)
                System.arraycopy(bufR, keepFrom, bufR, 0, bufLen - keepFrom)
                bufLen -= keepFrom
                base += keepFrom
            }
            return o
        }
    }

    /**
     * Passe-bas « balayé » (2 pôles simples en cascade, 12 dB/oct) dont la fréquence de coupure glisse exponentiellement de
     * [fcStart] à [fcEnd] sur [sweepFrames] ; maintenue à [fcEnd] ensuite. Sortie de même longueur que [x].
     */
    fun sweepLowpass(x: FloatArray, sampleRate: Int, fcStart: Double, fcEnd: Double, sweepFrames: Int): FloatArray {
        val out = FloatArray(x.size)
        var y1 = 0.0
        var y2 = 0.0
        val ratio = if (fcStart > 0 && fcEnd > 0) fcEnd / fcStart else 1.0
        for (n in x.indices) {
            val u = if (sweepFrames <= 0) 1.0 else (n.toDouble() / sweepFrames).coerceIn(0.0, 1.0)
            val fc = fcStart * Math.pow(ratio, u)
            val alpha = 1.0 - exp(-2.0 * PI * fc / sampleRate)
            y1 += alpha * (x[n] - y1)
            y2 += alpha * (y1 - y2)
            out[n] = y2.toFloat()
        }
        return out
    }

    /**
     * Écho (signal « mouillé » seul) : w[n] = x[n-d] + fb·lp(w[n-d]), répétitions assombries. [totalFrames] ≥ x.size permet
     * de laisser mourir la queue d'écho après la fin de [x].
     */
    fun echoWet(x: FloatArray, delayFrames: Int, feedback: Float, totalFrames: Int): FloatArray {
        val d = delayFrames.coerceAtLeast(1)
        val w = FloatArray(totalFrames)
        val lp = FloatArray(totalFrames)
        for (n in 0 until totalFrames) {
            val src = n - d
            if (src < 0) continue
            val xin = if (src < x.size) x[src] else 0f
            w[n] = xin + feedback * lp[src]
            lp[n] = lp[n - 1] + 0.45f * (w[n] - lp[n - 1])   // n ≥ d ≥ 1 ici
        }
        return w
    }
}