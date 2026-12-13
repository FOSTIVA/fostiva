package com.fostiva.app.audio

import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fostiva — Audio : cœur DSP de l'égaliseur (NOUVEAU FICHIER)
 *
 * ════════════════════════════════════════════════════════════════════
 * POURQUOI CE FICHIER (voir discussion — "l'égaliseur n'impacte pas le son")
 * ════════════════════════════════════════════════════════════════════
 * CAUSE RACINE de l'ancien EQ muet (vérifiée dans les sources media3 1.5.1,
 * ExoPlayerImpl.java) : l'ancien EqualizerManager attachait un
 * android.media.audiofx.Equalizer à la session audio d'ExoPlayer UNIQUEMENT depuis
 * Player.Listener.onAudioSessionIdChanged(). Or ExoPlayerImpl génère l'ID de session
 * dans son constructeur (ligne 387) et n'émet ce callback QUE dans setAudioSessionId()
 * (ligne 1525, appel manuel) — jamais pour l'ID initial. Le callback n'était donc
 * jamais appelé, l'Equalizer Android n'était jamais créé, et setEnabled() ne faisait
 * que logguer "appelé sans session audio active".
 *
 * Même corrigé, un EQ matériel Android ne pourrait de toute façon JAMAIS fonctionner
 * pour Sonos/UPnP : l'enceinte reçoit le FICHIER BRUT via LocalHttpServer, le son
 * local d'ExoPlayer est mis à 0 pendant la diffusion. D'où le choix d'un EQ LOGICIEL :
 *   - téléphone / Bluetooth / DJ IA / linéaire : [EqAudioProcessor] (dans le pipeline
 *     ExoPlayer, avant la sortie — indépendant du matériel et de la route audio) ;
 *   - Sonos / UPnP : [com.fostiva.app.cast.EqCastRenderer] pré-rend le morceau avec
 *     CE MÊME DSP avant de le servir.
 *
 * ════════════════════════════════════════════════════════════════════
 * CONCEPTION
 * ════════════════════════════════════════════════════════════════════
 * 5 bandes (mêmes fréquences que l'ancienne UI : 60/230/910/3600/14000 Hz) :
 *   - bande 0 : shelf grave  (coin [LOW_SHELF_CORNER_HZ])
 *   - bandes 1-3 : filtres en cloche (peaking, Q = [PEAK_Q])
 *   - bande 4 : shelf aigu   (coin [HIGH_SHELF_CORNER_HZ])
 * Coefficients : "Audio EQ Cookbook" de R. Bristow-Johnson (biquads, forme DF2T).
 * Les coins des shelfs sont placés entre deux bandes pour que 60 Hz et 14 kHz
 * reçoivent quasiment le gain affiché (un shelf à 60 Hz n'en donnerait que la moitié).
 *
 * PRÉ-AMPLI AUTOMATIQUE : -[PREAMP_COMPENSATION] × (plus grand gain positif) dB, pour
 * éviter l'écrêtage quand on booste (standard : Poweramp, Wavelet…). Le son devient donc
 * un peu moins fort en boostant, mais reste propre. Une saturation dure ±1.0 reste en
 * dernier recours.
 *
 * Ce fichier n'a AUCUNE dépendance Android (testable en JVM pure).
 */

/** Paramètres d'égaliseur immuables, échangés entre UI, processeur audio et rendu Sonos. */
class EqSettings(
    val enabled: Boolean,
    bandsDb: FloatArray,
    val presetName: String = "Personnalisé",
) {
    val bandsDb: FloatArray = bandsDb.copyOf()

    /** true = le signal ne serait pas modifié (EQ coupé ou toutes les bandes à ~0 dB). */
    val isNeutral: Boolean get() = !enabled || bandsDb.all { abs(it) < NEUTRAL_EPSILON_DB }

    /** Signature stable (nom de cache, comparaisons, logs). "flat" si neutre. */
    val signature: String
        get() = if (isNeutral) "flat"
        else bandsDb.joinToString("_") { String.format(Locale.US, "%.1f", it) }

    fun describe(): String =
        "enabled=$enabled preset='$presetName' bandes(dB)=${bandsDb.joinToString(prefix = "[", postfix = "]") { String.format(Locale.US, "%+.1f", it) }} neutre=$isNeutral"

    override fun equals(other: Any?): Boolean =
        other is EqSettings && other.enabled == enabled && other.bandsDb.contentEquals(bandsDb)

    override fun hashCode(): Int = 31 * enabled.hashCode() + bandsDb.contentHashCode()

    companion object {
        const val NEUTRAL_EPSILON_DB = 0.05f
        val FLAT = EqSettings(false, FloatArray(BiquadEqDsp.BAND_COUNT))
    }
}

/** Formats PCM supportés par le DSP (indépendants des constantes Android). */
enum class PcmFormat(val bytesPerSample: Int) {
    INT16(2), INT24(3), INT32(4), FLOAT32(4)
}

/** Statistiques cumulées entre deux [BiquadEqDsp.drainStats] — preuve chiffrée de l'effet de l'EQ dans les logs. */
data class EqStats(
    val samples: Long,
    val inPeak: Float,
    val outPeak: Float,
    val inRms: Double,
    val outRms: Double,
    val clippedSamples: Long,
) {
    val gainDb: Double
        get() = if (inRms < 1e-9 || outRms < 1e-9) 0.0 else 20.0 * kotlin.math.log10(outRms / inRms)
}

class BiquadEqDsp {

    companion object {
        const val BAND_COUNT = 5
        val BAND_CENTER_HZ = doubleArrayOf(60.0, 230.0, 910.0, 3600.0, 14000.0)

        /** Coins des shelfs (entre bandes voisines — voir note de classe). */
        const val LOW_SHELF_CORNER_HZ = 120.0
        const val HIGH_SHELF_CORNER_HZ = 7000.0
        const val PEAK_Q = 0.9

        /** 1.0 = compensation totale du plus grand boost. */
        const val PREAMP_COMPENSATION = 1.0

        /** Au-delà de cette fraction de la fréquence d'échantillonnage, la bande est ignorée. */
        private const val MAX_BAND_FRACTION_OF_FS = 0.45

        private const val KIND_LOW_SHELF = 0
        private const val KIND_PEAK = 1
        private const val KIND_HIGH_SHELF = 2
        private val BAND_KIND = intArrayOf(KIND_LOW_SHELF, KIND_PEAK, KIND_PEAK, KIND_PEAK, KIND_HIGH_SHELF)

        /** Coefficients normalisés (a0=1) : [b0, b1, b2, a1, a2]. Exposé pour les tests. */
        fun designBand(band: Int, sampleRate: Int, gainDb: Double): DoubleArray {
            val a = 10.0.pow(gainDb / 40.0)
            val fs = sampleRate.toDouble()
            return when (BAND_KIND[band]) {
                KIND_PEAK -> {
                    val w0 = 2.0 * PI * BAND_CENTER_HZ[band] / fs
                    val alpha = sin(w0) / (2.0 * PEAK_Q)
                    val cosW = cos(w0)
                    normalize(
                        1.0 + alpha * a, -2.0 * cosW, 1.0 - alpha * a,
                        1.0 + alpha / a, -2.0 * cosW, 1.0 - alpha / a,
                    )
                }
                KIND_LOW_SHELF -> {
                    val w0 = 2.0 * PI * LOW_SHELF_CORNER_HZ / fs
                    val cosW = cos(w0)
                    val sa = sqrt(a)
                    // Pente S = 1 : alpha = sin(w0)/2 * sqrt((A + 1/A)(1/S - 1) + 2) = sin(w0)/2 * sqrt(2)
                    val alphaS = sin(w0) / 2.0 * sqrt(2.0)
                    normalize(
                        a * ((a + 1.0) - (a - 1.0) * cosW + 2.0 * sa * alphaS),
                        2.0 * a * ((a - 1.0) - (a + 1.0) * cosW),
                        a * ((a + 1.0) - (a - 1.0) * cosW - 2.0 * sa * alphaS),
                        (a + 1.0) + (a - 1.0) * cosW + 2.0 * sa * alphaS,
                        -2.0 * ((a - 1.0) + (a + 1.0) * cosW),
                        (a + 1.0) + (a - 1.0) * cosW - 2.0 * sa * alphaS,
                    )
                }
                else -> { // KIND_HIGH_SHELF
                    val w0 = 2.0 * PI * HIGH_SHELF_CORNER_HZ / fs
                    val cosW = cos(w0)
                    val sa = sqrt(a)
                    val alphaS = sin(w0) / 2.0 * sqrt(2.0) // pente S = 1
                    normalize(
                        a * ((a + 1.0) + (a - 1.0) * cosW + 2.0 * sa * alphaS),
                        -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW),
                        a * ((a + 1.0) + (a - 1.0) * cosW - 2.0 * sa * alphaS),
                        (a + 1.0) - (a - 1.0) * cosW + 2.0 * sa * alphaS,
                        2.0 * ((a - 1.0) - (a + 1.0) * cosW),
                        (a + 1.0) - (a - 1.0) * cosW - 2.0 * sa * alphaS,
                    )
                }
            }
        }

        private fun normalize(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
            doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

        /** Gain (dB) de la réponse en fréquence d'un biquad [c] à la fréquence [freqHz]. Exposé pour les tests. */
        fun responseDb(c: DoubleArray, sampleRate: Int, freqHz: Double): Double {
            val w = 2.0 * PI * freqHz / sampleRate
            val cr = cos(w); val ci = -sin(w)
            val c2r = cos(2 * w); val c2i = -sin(2 * w)
            val nr = c[0] + c[1] * cr + c[2] * c2r
            val ni = c[1] * ci + c[2] * c2i
            val dr = 1.0 + c[3] * cr + c[4] * c2r
            val di = c[3] * ci + c[4] * c2i
            val mag = sqrt((nr * nr + ni * ni) / (dr * dr + di * di))
            return 20.0 * kotlin.math.log10(mag)
        }
    }

    // ── État ─────────────────────────────────────────────────────────

    private var sampleRate = 0
    private var channels = 0
    private val coef = Array(BAND_COUNT) { DoubleArray(5) }
    private val bandOn = BooleanArray(BAND_COUNT)
    private var z1 = DoubleArray(0)
    private var z2 = DoubleArray(0)
    private var preamp = 1.0
    private var applied: EqSettings? = null

    /** true = le signal est recopié sans traitement. */
    var bypass: Boolean = true
        private set

    private var stSamples = 0L
    private var stInPeak = 0f
    private var stOutPeak = 0f
    private var stInSq = 0.0
    private var stOutSq = 0.0
    private var stClipped = 0L

    fun configure(sampleRate: Int, channels: Int) {
        this.sampleRate = sampleRate
        this.channels = channels
        z1 = DoubleArray(channels * BAND_COUNT)
        z2 = DoubleArray(channels * BAND_COUNT)
        applied = null // force le recalcul des coefficients pour cette fréquence d'échantillonnage
    }

    fun reset() {
        z1.fill(0.0); z2.fill(0.0)
    }

    /** Recalcule les coefficients si [s] est un nouvel objet. Appelé depuis le thread audio. */
    fun updateSettings(s: EqSettings) {
        if (applied === s || sampleRate <= 0) return
        val wasBypass = bypass
        var maxPositive = 0.0
        for (b in 0 until BAND_COUNT) {
            val g = s.bandsDb[b].toDouble()
            val usable = s.enabled && abs(g) >= EqSettings.NEUTRAL_EPSILON_DB &&
                    BAND_CENTER_HZ[b] < sampleRate * MAX_BAND_FRACTION_OF_FS
            bandOn[b] = usable
            if (usable) {
                designBand(b, sampleRate, g).copyInto(coef[b])
                if (g > maxPositive) maxPositive = g
            }
        }
        preamp = 10.0.pow(-(maxPositive * PREAMP_COMPENSATION) / 20.0)
        bypass = bandOn.none { it }
        if (wasBypass && !bypass) reset() // démarre les filtres à zéro, sans queue d'un ancien état
        applied = s
    }

    // ── Traitement ───────────────────────────────────────────────────

    /**
     * Lit [input] (format [inFmt]), applique l'EQ, écrit dans [output] (format [outFmt]).
     * [input] est lu en entier (position avancée). [output] doit avoir la place nécessaire
     * (la fonction ne vérifie pas). Les octets d'une trame incomplète en fin de buffer sont
     * recopiés tels quels (seulement si inFmt == outFmt).
     */
    fun process(input: ByteBuffer, inFmt: PcmFormat, output: ByteBuffer, outFmt: PcmFormat) {
        val frameBytesIn = channels * inFmt.bytesPerSample
        val frames = input.remaining() / frameBytesIn
        if (bypass && inFmt == outFmt) {
            output.put(input)
            return
        }
        val ch = channels
        for (f in 0 until frames) {
            for (c in 0 until ch) {
                val x = readSample(input, inFmt)
                val y = if (bypass) x else runFilters(x, c)
                writeSample(output, outFmt, y, x)
            }
        }
        if (inFmt == outFmt && input.hasRemaining()) output.put(input)
    }

    private fun runFilters(x: Double, ch: Int): Double {
        var v = x * preamp
        val base = ch * BAND_COUNT
        for (b in 0 until BAND_COUNT) {
            if (!bandOn[b]) continue
            val c = coef[b]
            val i = base + b
            val y = c[0] * v + z1[i]
            z1[i] = c[1] * v - c[3] * y + z2[i]
            z2[i] = c[2] * v - c[4] * y
            v = y
        }
        return v
    }

    private fun readSample(buf: ByteBuffer, fmt: PcmFormat): Double = when (fmt) {
        PcmFormat.INT16 -> buf.short / 32768.0
        PcmFormat.FLOAT32 -> buf.float.toDouble()
        PcmFormat.INT32 -> buf.int / 2147483648.0
        PcmFormat.INT24 -> {
            // 3 octets little-endian signés
            val b0 = buf.get().toInt() and 0xFF
            val b1 = buf.get().toInt() and 0xFF
            val b2 = buf.get().toInt() // signé
            ((b2 shl 16) or (b1 shl 8) or b0) / 8388608.0
        }
    }

    private fun writeSample(buf: ByteBuffer, fmt: PcmFormat, y: Double, xIn: Double) {
        var out = y
        val clipped = out > 1.0 || out < -1.0
        if (clipped) { out = out.coerceIn(-1.0, 1.0); stClipped++ }
        // statistiques (échantillonnées sur tous les échantillons — coût négligeable)
        stSamples++
        val ax = abs(xIn).toFloat(); if (ax > stInPeak) stInPeak = ax
        val ay = abs(out).toFloat(); if (ay > stOutPeak) stOutPeak = ay
        stInSq += xIn * xIn; stOutSq += out * out
        when (fmt) {
            PcmFormat.INT16 -> buf.putShort(round(out * 32767.0).toInt().coerceIn(-32768, 32767).toShort())
            PcmFormat.FLOAT32 -> buf.putFloat(out.toFloat())
            PcmFormat.INT32 -> buf.putInt(round(out * 2147483647.0).toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt())
            PcmFormat.INT24 -> {
                val v = round(out * 8388607.0).toInt().coerceIn(-8388608, 8388607)
                buf.put((v and 0xFF).toByte()); buf.put(((v shr 8) and 0xFF).toByte()); buf.put(((v shr 16) and 0xFF).toByte())
            }
        }
    }

    /** Retourne puis remet à zéro les statistiques cumulées (null si rien n'a été traité). */
    fun drainStats(): EqStats? {
        if (stSamples == 0L) return null
        val n = stSamples.toDouble()
        val s = EqStats(stSamples, stInPeak, stOutPeak, sqrt(stInSq / n), sqrt(stOutSq / n), stClipped)
        stSamples = 0; stInPeak = 0f; stOutPeak = 0f; stInSq = 0.0; stOutSq = 0.0; stClipped = 0
        return s
    }

    /** Pré-ampli courant en dB (pour les logs). */
    fun preampDb(): Double = 20.0 * kotlin.math.log10(max(preamp, 1e-9))

    fun describe(): String =
        "sr=$sampleRate ch=$channels bypass=$bypass préampli=${String.format(Locale.US, "%.1f", preampDb())}dB " +
                "bandesActives=${(0 until BAND_COUNT).filter { bandOn[it] }.map { BAND_CENTER_HZ[it].toInt() }}Hz"
}