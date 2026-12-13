package com.fostiva.app.dj.transition

import com.fostiva.app.data.model.FMixIntensity
import com.fostiva.app.dj.analysis.DjModelConstants
import com.fostiva.app.dj.util.DjLogger
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pont pré-rendu entre deux morceaux, et tout ce que le lecteur doit savoir pour l'enchaîner SANS rien deviner.
 *
 * Le lecteur joue : `[A.wav : 0 → cutAMs] [pont] [B.wav : resumeBMs → …]`.
 * [cutAMs] et [resumeBMs] sont des MULTIPLES de 100 ms (= 4 410 frames) : ExoPlayer lit le WAV par blocs de 100 ms, donc la
 * coupe tombe exactement sur un bloc. Le pont commence à la frame `cutA` de A.wav et se termine juste avant la frame `resumeB`
 * de B.wav (copie native de B sur la fin) : les deux raccords sont continus à l'échantillon près, par construction.
 */
class PreparedTransition(
    val songIdA: Long,
    val songIdB: Long,
    val mode: TransitionMode,
    val fileA: File,
    val fileB: File,
    val bridgeFile: File,
    val cutAMs: Long,
    val resumeBMs: Long,
    val bridgeMs: Long,
    /** Position logique de B (ms) = position dans le pont + ce décalage (négatif pendant l'avant-mix où seul A s'entend). */
    val displayOffsetMs: Long,
    val mixStartInBridgeMs: Long,
    val mixMs: Long,
    val durationAMs: Long,
    val durationBMs: Long,
    val renderMs: Long,
    val summary: String,
)

/** Séparateur 3 bandes EN FLUX (même topologie LR4 que [TransitionDsp.splitThreeBands]) : aucun tableau intermédiaire. */
internal class BandSplitter(private val sr: Int, lowHz: Double, highHz: Double) {
    private fun lp(f: Double) = TransitionDsp.Biquad.lowpass(f, sr)
    private fun hp(f: Double) = TransitionDsp.Biquad.highpass(f, sr)
    private val l1 = lp(lowHz); private val l2 = lp(lowHz)
    private val r1 = hp(lowHz); private val r2 = hp(lowHz)
    private val m1 = lp(highHz); private val m2 = lp(highHz)
    private val h1 = hp(highHz); private val h2 = hp(highHz)
    private val a1 = lp(highHz); private val a2 = lp(highHz)
    private val b1 = hp(highHz); private val b2 = hp(highHz)
    var low = 0f; var mid = 0f; var high = 0f

    fun process(xf: Float) {
        val x = xf.toDouble()
        val low1 = l2.process(l1.process(x))
        val rest = r2.process(r1.process(x))
        mid = m2.process(m1.process(rest)).toFloat()
        high = h2.process(h1.process(rest)).toFloat()
        low = (a2.process(a1.process(low1)) + b2.process(b1.process(low1))).toFloat()
    }
}

internal class Gains {
    var aLow = 1f; var aMid = 1f; var aHigh = 1f
    var bLow = 0f; var bMid = 0f; var bHigh = 0f
}

/** Courbes d'égalisation par gabarit, fonctions de la position normalisée x ∈ [0, 1] dans le mix. */
internal object MixCurves {
    private fun ss(t: Double) = TransitionDsp.smoothstep(t)
    private fun cosG(u: Double) = cos(u * PI / 2.0).toFloat()
    private fun sinG(u: Double) = sin(u * PI / 2.0).toFloat()

    fun fill(mode: TransitionMode, intensity: FMixIntensity, x: Double, g: Gains) {
        when (mode) {
            TransitionMode.BLEND_BASS_SWAP -> {
                // Doux : médiums échangés vite (peu de chevauchement) ; Audacieux : longue superposition médiums/aigus.
                val m0: Double; val mw: Double; val h0: Double; val hw: Double
                when (intensity) {
                    FMixIntensity.DOUX -> { m0 = 0.30; mw = 0.40; h0 = 0.25; hw = 0.40 }
                    FMixIntensity.NORMAL -> { m0 = 0.15; mw = 0.70; h0 = 0.10; hw = 0.60 }
                    FMixIntensity.AUDACIEUX -> { m0 = 0.10; mw = 0.80; h0 = 0.05; hw = 0.65 }
                }
                val uMid = ss((x - m0) / mw); val uHigh = ss((x - h0) / hw); val uLow = ss((x - 0.46) / 0.08)
                g.aMid = cosG(uMid); g.bMid = sinG(uMid); g.aHigh = cosG(uHigh); g.bHigh = sinG(uHigh)
                g.aLow = (1.0 - uLow).toFloat(); g.bLow = uLow.toFloat()
            }
            TransitionMode.BASS_KEEP -> {
                // B entre en aigus (percussions) puis médiums ; A garde ses graves jusqu'à l'échange tardif (~72 % du mix).
                val uHigh = ss((x - 0.04) / 0.50); val uMid = ss((x - 0.28) / 0.50); val uLow = ss((x - 0.68) / 0.08)
                g.aHigh = cosG(uHigh); g.bHigh = sinG(uHigh); g.aMid = cosG(uMid); g.bMid = sinG(uMid)
                g.aLow = (1.0 - uLow).toFloat(); g.bLow = uLow.toFloat()
            }
            TransitionMode.FILTER_ECHO_OUT -> {
                // Échange de graves immédiat (sur le temps 1) ; les médiums/aigus de A sont traités à part (filtre + écho).
                val uLow = ss(x / 0.03); val uB = ss(x / 0.15)
                g.aLow = (1.0 - uLow).toFloat(); g.bLow = uLow.toFloat()
                g.aMid = 0f; g.aHigh = 0f; g.bMid = uB.toFloat(); g.bHigh = uB.toFloat()
            }
            else -> { g.aLow = 1f; g.aMid = 1f; g.aHigh = 1f; g.bLow = 0f; g.bMid = 0f; g.bHigh = 0f }
        }
    }

    /** Fondu plein-bande : égal-puissance (SMART_FADE) ou A linéaire sur ~10 ms et B plein (PHRASE_CUT). */
    fun fullBand(mode: TransitionMode, u: Double): Pair<Float, Float> =
        if (mode == TransitionMode.PHRASE_CUT) Pair((1.0 - u).toFloat(), 1f) else Pair(cosG(u), sinG(u))

    fun echoDry(x: Double): Float = (1.0 - ss(x / 0.6)).toFloat()
    fun echoSend(x: Double): Float = ss(x / 0.2).toFloat()
}

/**
 * Mesure l'alignement rythmique réel de A et B dans la zone mixée par corrélation de leurs attaques graves
 * (principe : MESURER plutôt que supposer). Renvoie (décalage en frames, qualité 0..1) ; décalage > 0 : B est EN RETARD sur A.
 */
internal object AlignmentProbe {
    private const val HOP = 64

    fun lag(a: FloatArray, aFrom: Int, b: FloatArray, bFrom: Int, n: Int, sr: Int, maxLagMs: Double): Pair<Double, Float>? {
        val len = min(n, min(a.size - aFrom, b.size - bFrom))
        if (len < sr * 3) return null
        val ea = onsets(a, aFrom, len, sr) ?: return null
        val eb = onsets(b, bFrom, len, sr) ?: return null
        val maxLag = ceil(maxLagMs * sr / 1000.0 / HOP).toInt()
        val m = min(ea.size, eb.size)
        val corr = DoubleArray(2 * maxLag + 1)
        var best = -1.0
        var bestIdx = maxLag
        for (l in -maxLag..maxLag) {
            var sab = 0.0; var saa = 0.0; var sbb = 0.0
            for (k in 0 until m) {
                val kb = k + l                    // l > 0 : l'événement de B arrive plus tard
                if (kb < 0 || kb >= m) continue
                val x = ea[k]; val y = eb[kb]
                sab += x * y; saa += x * x; sbb += y * y
            }
            val c = if (saa > 1e-12 && sbb > 1e-12) sab / Math.sqrt(saa * sbb) else 0.0
            corr[l + maxLag] = c
            if (c > best) { best = c; bestIdx = l + maxLag }
        }
        // Raffinement parabolique autour du pic.
        var frac = 0.0
        if (bestIdx in 1 until 2 * maxLag) {
            val y0 = corr[bestIdx - 1]; val y1 = corr[bestIdx]; val y2 = corr[bestIdx + 1]
            val den = y0 - 2 * y1 + y2
            if (abs(den) > 1e-12) frac = (0.5 * (y0 - y2) / den).coerceIn(-0.5, 0.5)
        }
        return Pair((bestIdx - maxLag + frac) * HOP, best.toFloat().coerceIn(0f, 1f))
    }

    /**
     * Attaques du signal : somme de deux séries normalisées — bande grave (< 150 Hz, grosses caisses) et large bande (tous les
     * transitoires, utile quand l'intro n'a pas de basse). Enveloppe redressée par pas de 64 frames, lissée, différence positive.
     */
    private fun onsets(x: FloatArray, from: Int, len: Int, sr: Int): DoubleArray? {
        val f1 = TransitionDsp.Biquad.lowpass(150.0, sr); val f2 = TransitionDsp.Biquad.lowpass(150.0, sr)
        val hops = len / HOP
        val envLow = DoubleArray(hops)
        val envAll = DoubleArray(hops)
        var accL = 0.0; var accA = 0.0
        var h = 0
        for (i in 0 until hops * HOP) {
            val v = x[from + i].toDouble()
            accL += abs(f2.process(f1.process(v))); accA += abs(v)
            if ((i + 1) % HOP == 0) { envLow[h] = accL / HOP; envAll[h] = accA / HOP; h++; accL = 0.0; accA = 0.0 }
        }
        val a = positiveDiffNormalised(smooth(envLow))
        val b = positiveDiffNormalised(smooth(envAll))
        if (a == null && b == null) return null
        return DoubleArray(hops) { (a?.get(it) ?: 0.0) + (b?.get(it) ?: 0.0) }
    }

    private fun smooth(e: DoubleArray): DoubleArray {
        val o = DoubleArray(e.size)
        for (k in e.indices) { var s = 0.0; var n = 0; for (d in -2..2) { val i = k + d; if (i in e.indices) { s += e[i]; n++ } }; o[k] = s / n }
        return o
    }

    private fun positiveDiffNormalised(e: DoubleArray): DoubleArray? {
        val out = DoubleArray(e.size)
        var peak = 0.0
        for (k in 1 until e.size) { val d = e[k] - e[k - 1]; out[k] = if (d > 0) d else 0.0; if (out[k] > peak) peak = out[k] }
        if (peak < 1e-6) return null
        for (k in out.indices) out[k] /= peak
        return out
    }
}

@Singleton
class TransitionRenderer @Inject constructor(private val logger: DjLogger) {

    private class BSynth(
        val left: FloatArray, val right: FloatArray,
        /** Frame ABSOLUE de B.wav où la lecture native reprend (avant extension sur la grille de 100 ms). */
        val resumeFrame: Long,
        val preL: FloatArray, val preR: FloatArray,
    )

    /**
     * Rend le pont. Renvoie null si annulé ([cancel]) ou si un contrôle échoue (le lecteur appliquera alors le fondu classique).
     */
    internal fun render(
        plan: TransitionPlan, a: MixProfile, b: MixProfile, wavA: WavFile, wavB: WavFile,
        out: File, cancel: () -> Boolean, label: String,
    ): PreparedTransition? {
        val t0 = System.currentTimeMillis()
        val sr = wavA.sampleRate
        if (sr != wavB.sampleRate || sr != DjModelConstants.MIX_PCM_RATE) return fail(label, "fréquences incohérentes (${wavA.sampleRate}/${wavB.sampleRate})")
        val grid = DjModelConstants.MIX_SEAM_GRID_FRAMES
        fun fr(ms: Double): Long = Math.round(ms * sr / 1000.0)

        val mode = plan.mode
        val mixF = fr(plan.mixMs).toInt().coerceAtLeast(1)
        val rampInF = fr(plan.rampInMs).toInt()
        val rampOutF = fr(plan.rampOutMs).toInt()
        val guardF = fr(plan.guardMs).toInt()
        val echoTailF = fr(plan.echoTailMs).toInt()
        val sA = plan.speedA
        val sB = plan.speedB
        val stretchA = abs(sA - 1.0) > 0.0005 || rampInF > 0
        val stretchB = abs(sB - 1.0) > 0.0005 || rampOutF > 0
        val warmF = WARM_FRAMES

        fun ratioA(o: Int): Double = if (o < rampInF) 1.0 + (sA - 1.0) * TransitionDsp.smoothstep(o.toDouble() / rampInF) else sA
        fun ratioB(o: Int): Double = when {
            o < mixF -> sB
            o < mixF + rampOutF -> sB + (1.0 - sB) * TransitionDsp.smoothstep((o - mixF).toDouble() / rampOutF)
            else -> 1.0
        }

        // ── Géométrie de la partie A ─────────────────────────────────────────────────────
        var consumedRamp = 0.0
        for (o in 0 until rampInF) consumedRamp += ratioA(o)
        val mixStartAF = fr(plan.mixStartAMs)
        val rawC = mixStartAF - consumedRamp - warmF
        if (rawC < 10.0 * grid) return fail(label, "coupe de A trop proche du début (rawC=${rawC.toLong()})")
        val c = TransitionDsp.floorToGrid(rawC.toLong(), grid)          // frame de A.wav où l'élément A se termine : multiple de 4 410
        val extraF = Math.round(mixStartAF - consumedRamp - c).toInt()  // pré-roll natif (≥ warmF, < warmF + grille)
        val tB0 = extraF + rampInF                                      // frame du pont où B entre
        val aTotal = tB0 + mixF

        if (cancel()) return null
        val aNeed = extraF + ceil(consumedRamp).toInt() + ceil(mixF * max(1.0, sA)).toInt() + SYNTH_MARGIN
        val aWin = wavA.readWindow(c, aNeed) ?: return fail(label, "lecture de A impossible")
        val aMin = extraF + ceil(consumedRamp).toInt() + ceil(mixF * sA).toInt() + (if (stretchA) 2048 else 0)
        if (aWin.frames < aMin) return fail(label, "A trop court après la coupe (${aWin.frames} frames lues, $aMin nécessaires)")
        val aL = FloatArray(aTotal)
        val aR = FloatArray(aTotal)
        System.arraycopy(aWin.left, 0, aL, 0, extraF)
        System.arraycopy(aWin.right, 0, aR, 0, extraF)
        if (stretchA) {
            val res = TransitionDsp.wsola(aWin.left, aWin.right, extraF, rampInF + mixF) { o -> if (o < rampInF) ratioA(o) else sA }
            System.arraycopy(res.left, 0, aL, extraF, rampInF + mixF)
            System.arraycopy(res.right, 0, aR, extraF, rampInF + mixF)
        } else {
            System.arraycopy(aWin.left, extraF, aL, extraF, mixF)
            System.arraycopy(aWin.right, extraF, aR, extraF, mixF)
        }

        // ── Partie B (+ alignement mesuré) ────────────────────────────────────────────────
        val bn = mixF + rampOutF + guardF + echoTailF
        fun synthB(bStartF: Long): BSynth? {
            // bStartF peut être négatif (correction d'alignement près du début de B) : les frames avant 0 sont du silence,
            // ce qui retarde B d'autant — exactement ce que demande un B « en avance » sur A.
            val need = ceil(mixF * sB + rampOutF * (sB + 1.0) / 2.0 + guardF + echoTailF).toInt() + SYNTH_MARGIN
            val winStart = bStartF - warmF                       // virtuel (peut être < 0)
            val padFront = max(0L, -winStart).toInt()
            val total = warmF + need
            val readFrom = max(0L, winStart)
            val wl = FloatArray(total); val wr = FloatArray(total)
            val got = wavB.read(readFrom, total - padFront, wl, wr, padFront)
            if (got < total - padFront - SYNTH_MARGIN / 2) return null
            val preL = wl.copyOfRange(0, warmF)
            val preR = wr.copyOfRange(0, warmF)
            return if (stretchB) {
                val res = TransitionDsp.wsola(wl, wr, warmF, bn) { o -> ratioB(o) }
                BSynth(res.left, res.right, winStart + res.resumeInputFrame, preL, preR)
            } else {
                BSynth(wl.copyOfRange(warmF, warmF + bn), wr.copyOfRange(warmF, warmF + bn), bStartF + bn, preL, preR)
            }
        }

        if (cancel()) return null
        val bStart0 = fr(plan.entryBMs)
        var bs = synthB(bStart0) ?: return fail(label, "lecture de B impossible")
        var alignNote = "non mesuré"
        val overlapMode = mode == TransitionMode.BLEND_BASS_SWAP || mode == TransitionMode.BASS_KEEP
        if (overlapMode) {
            // MESURER plutôt que supposer : corrélation des attaques de A et de B sur la zone mixée, puis jusqu'à 3 essais de décalage
            // de l'entrée de B (le WSOLA a une gigue de ±11 ms qui change avec le point de départ) ; on garde le meilleur.
            val n = min(mixF, 14 * sr)
            val maxLagMs = DjModelConstants.MIX_ALIGN_MAX_LAG_MS
            var lag = AlignmentProbe.lag(aL, tB0, bs.left, 0, n, sr, maxLagMs)
            if (lag == null) {
                alignNote = "mesure impossible (attaques insuffisantes)"
            } else {
                val chain = StringBuilder("décalage B/A=${"%.1f".format(lag.first * 1000.0 / sr)}ms (qualité ${"%.2f".format(lag.second)})")
                var bStart = bStart0
                var tries = 0
                while (tries < MAX_ALIGN_TRIES) {
                    val curMs = lag!!.first * 1000.0 / sr
                    if (lag.second < 0.5f) { chain.append(" — qualité trop faible : ignoré"); break }
                    if (abs(curMs) > maxLagMs * 0.9) { chain.append(" — au bord de la recherche : ignoré"); break }
                    if (abs(curMs) <= DjModelConstants.MIX_ALIGN_TOLERANCE_MS) break
                    val cand = bStart + Math.round(lag.first * sB)
                    val bsC = synthB(cand) ?: break
                    val lC = AlignmentProbe.lag(aL, tB0, bsC.left, 0, n, sr, maxLagMs) ?: break
                    tries++
                    if (abs(lC.first) < abs(lag.first)) {
                        bs = bsC; bStart = cand; lag = lC
                        chain.append(" → ${"%.1f".format(lC.first * 1000.0 / sr)}ms (entrée de B décalée de ${cand - bStart0} frames)")
                    } else {
                        chain.append(" → essai à ${"%.1f".format(lC.first * 1000.0 / sr)}ms rejeté (pas meilleur)")
                        break
                    }
                }
                alignNote = chain.toString()
            }
        }

        // Fin de B : raccord au WAV natif — fondu croisé de 256 frames avec les vraies frames natives juste avant la reprise.
        val p = bs.resumeFrame
        val r = TransitionDsp.ceilToGrid(p, grid)
        val extB = (r - p).toInt()
        if (r + 2L * grid > wavB.frames) return fail(label, "B trop court après le mix (reprise à $r sur ${wavB.frames})")
        val xf = 256
        if (stretchB && p - xf >= 0) {
            val nl = FloatArray(xf); val nr = FloatArray(xf)
            wavB.read(p - xf, xf, nl, nr)
            for (i in 0 until xf) {
                val w = (i + 1).toFloat() / xf
                val k = bn - xf + i
                bs.left[k] = bs.left[k] * (1f - w) + nl[i] * w
                bs.right[k] = bs.right[k] * (1f - w) + nr[i] * w
            }
        }
        val extL = FloatArray(extB); val extR = FloatArray(extB)
        if (extB > 0) wavB.read(p, extB, extL, extR)

        // ── Mixage ──────────────────────────────────────────────────────────────────────
        if (cancel()) return null
        val total = tB0 + bn + extB
        val oL = FloatArray(total)
        val oR = FloatArray(total)
        System.arraycopy(aL, 0, oL, 0, tB0); System.arraycopy(aR, 0, oR, 0, tB0)

        val lg = levelGainB(a, b)
        val tailRamp = min(max(rampOutF, fr(2_000.0).toInt()), bn - mixF - guardF).coerceAtLeast(0)
        val useLevel = abs(lg - 1.0) >= 0.05 && (bn - mixF) >= fr(500.0)
        fun levelB(o: Int): Float {
            if (!useLevel) return 1f
            if (o < mixF) return lg.toFloat()
            if (tailRamp <= 0 || o >= mixF + tailRamp) return 1f
            return (lg + (1.0 - lg) * TransitionDsp.smoothstep((o - mixF).toDouble() / tailRamp)).toFloat()
        }

        when (mode) {
            TransitionMode.BLEND_BASS_SWAP, TransitionMode.BASS_KEEP, TransitionMode.FILTER_ECHO_OUT ->
                mixBands(plan, mode, mixF, tB0, bn, aL, aR, bs, oL, oR, ::levelB, sr)
            else -> {
                for (o in 0 until mixF) {
                    val (ga, gb) = MixCurves.fullBand(mode, if (mixF <= 1) 1.0 else o.toDouble() / (mixF - 1))
                    val lb = levelB(o)
                    oL[tB0 + o] = aL[tB0 + o] * ga + bs.left[o] * gb * lb
                    oR[tB0 + o] = aR[tB0 + o] * ga + bs.right[o] * gb * lb
                }
                for (o in mixF until bn) { val lb = levelB(o); oL[tB0 + o] = bs.left[o] * lb; oR[tB0 + o] = bs.right[o] * lb }
            }
        }
        System.arraycopy(extL, 0, oL, tB0 + bn, extB); System.arraycopy(extR, 0, oR, tB0 + bn, extB)

        // Limiteur à gain lissé : n'agit que si la somme dépasse le plafond (les parties natives restent intactes).
        val limited = smoothLimit(oL, oR, tB0, tB0 + bn)

        // ── Contrôles avant d'armer ──────────────────────────────────────────────────────
        var peak = 0f
        for (i in 0 until total) { peak = max(peak, max(abs(oL[i]), abs(oR[i]))) }
        val silenceMs = longestSilenceMs(oL, oR, sr)
        if (peak < 1e-3f) return fail(label, "pont silencieux (crête=$peak)")
        if (silenceMs > 1_200) return fail(label, "silence de ${silenceMs}ms dans le pont")

        out.parentFile?.mkdirs()
        WavStreamWriter(out, sr).use { w -> w.writeFloat(oL, oR, 0, total) }
        if (cancel()) { out.delete(); return null }

        val cutAMs = c * 1000L / sr
        val resumeBMs = r * 1000L / sr
        val tB0Ms = tB0 * 1000.0 / sr
        val summary = "${mode.name} pont=${total * 1000L / sr}ms(=${total}fr) cutA=${cutAMs}ms(frame $c) reprise B=${resumeBMs}ms(frame $r, ext natif $extB fr) " +
                "pré-roll A=${extraF}fr rampe A=${rampInF}fr conso rampe=${"%.1f".format(consumedRamp)}fr entrée B dans le pont=${"%.0f".format(tB0Ms)}ms " +
                "alignement : $alignNote | niveau B×${"%.2f".format(lg)}${if (useLevel) "" else "(ignoré)"} crête=${"%.3f".format(peak)} " +
                "limiteur=${limited}blocs plus long silence=${silenceMs}ms"
        logger.log(DjLogger.Category.TRANSITION, "RENDU $label — $summary")
        return PreparedTransition(
            songIdA = a.songId, songIdB = b.songId, mode = mode,
            fileA = wavA.file, fileB = wavB.file, bridgeFile = out,
            cutAMs = cutAMs, resumeBMs = resumeBMs, bridgeMs = total * 1000L / sr,
            displayOffsetMs = Math.round(plan.entryBMs - tB0Ms), mixStartInBridgeMs = Math.round(tB0Ms), mixMs = Math.round(plan.mixMs),
            durationAMs = a.durationMs, durationBMs = b.durationMs,
            renderMs = System.currentTimeMillis() - t0, summary = summary,
        )
    }

    // ───────────────────────────────────────────────────────────────────────────────────────

    /** Mix par bandes (LR4 en flux) : BLEND_BASS_SWAP, BASS_KEEP et FILTER_ECHO_OUT (A traité en filtre balayé + écho). */
    private fun mixBands(
        plan: TransitionPlan, mode: TransitionMode, mixF: Int, tB0: Int, bn: Int,
        aL: FloatArray, aR: FloatArray, bs: BSynth, oL: FloatArray, oR: FloatArray, levelB: (Int) -> Float, sr: Int,
    ) {
        val lowHz = DjModelConstants.MIX_BASS_CROSSOVER_HZ
        val highHz = DjModelConstants.MIX_HIGH_CROSSOVER_HZ
        val saL = BandSplitter(sr, lowHz, highHz); val saR = BandSplitter(sr, lowHz, highHz)
        val sbL = BandSplitter(sr, lowHz, highHz); val sbR = BandSplitter(sr, lowHz, highHz)
        // Mise en température des filtres sur du signal réel (jamais d'à-coup d'état nul au début du mix).
        for (i in max(0, tB0 - WARM_FRAMES) until tB0) { saL.process(aL[i]); saR.process(aR[i]) }
        for (i in bs.preL.indices) { sbL.process(bs.preL[i]); sbR.process(bs.preR[i]) }

        val g = Gains()
        val echo = mode == TransitionMode.FILTER_ECHO_OUT
        // FILTER_ECHO_OUT : on isole d'abord les médiums+aigus de A (tableaux courts : durée du mix seulement).
        var aMhL = FloatArray(0); var aMhR = FloatArray(0)
        var aLowL = FloatArray(0); var aLowR = FloatArray(0)
        var wetL = FloatArray(0); var wetR = FloatArray(0)
        var dryL = FloatArray(0); var dryR = FloatArray(0)
        if (echo) {
            aMhL = FloatArray(mixF); aMhR = FloatArray(mixF); aLowL = FloatArray(mixF); aLowR = FloatArray(mixF)
            for (o in 0 until mixF) {
                saL.process(aL[tB0 + o]); saR.process(aR[tB0 + o])
                aLowL[o] = saL.low; aLowR[o] = saR.low
                aMhL[o] = saL.mid + saL.high; aMhR[o] = saR.mid + saR.high
            }
            val sweepFrames = mixF
            val swL = TransitionDsp.sweepLowpass(aMhL, sr, 12_000.0, 350.0, sweepFrames)
            val swR = TransitionDsp.sweepLowpass(aMhR, sr, 12_000.0, 350.0, sweepFrames)
            val total = mixF + (bn - mixF)
            val sendL = FloatArray(mixF) { swL[it] * MixCurves.echoSend(it.toDouble() / max(1, mixF - 1)) }
            val sendR = FloatArray(mixF) { swR[it] * MixCurves.echoSend(it.toDouble() / max(1, mixF - 1)) }
            val delay = Math.round(plan.periodOutMs * sr / 1000.0).toInt().coerceAtLeast(1)
            wetL = TransitionDsp.echoWet(sendL, delay, 0.5f, total); wetR = TransitionDsp.echoWet(sendR, delay, 0.5f, total)
            dryL = swL; dryR = swR
        }
        // La recomposition des bandes déphase légèrement le signal (somme LR4 = passe-tout) : on raccorde donc A brut → A recomposé au
        // début du mix et B recomposé → B brut à sa fin par un fondu croisé de ~50 ms (sinon petit saut audible sur les sons graves).
        val xfN = max(1, min(XF_FRAMES, mixF / 4))
        for (o in 0 until mixF) {
            val x = if (mixF <= 1) 1.0 else o.toDouble() / (mixF - 1)
            if (o % 8 == 0) MixCurves.fill(mode, plan.intensity, x, g)
            sbL.process(bs.left[o]); sbR.process(bs.right[o])
            val lb = levelB(o)
            var bL = (sbL.low * g.bLow + sbL.mid * g.bMid + sbL.high * g.bHigh) * lb
            var bR = (sbR.low * g.bLow + sbR.mid * g.bMid + sbR.high * g.bHigh) * lb
            if (o >= mixF - xfN) {
                val w = (o - (mixF - xfN)).toFloat() / xfN
                bL = bL * (1f - w) + bs.left[o] * lb * w
                bR = bR * (1f - w) + bs.right[o] * lb * w
            }
            val t = tB0 + o
            var aPartL: Float
            var aPartR: Float
            if (echo) {
                val dry = MixCurves.echoDry(x)
                aPartL = aLowL[o] * g.aLow + dryL[o] * dry + wetL[o] * ECHO_WET
                aPartR = aLowR[o] * g.aLow + dryR[o] * dry + wetR[o] * ECHO_WET
            } else {
                saL.process(aL[t]); saR.process(aR[t])
                aPartL = saL.low * g.aLow + saL.mid * g.aMid + saL.high * g.aHigh
                aPartR = saR.low * g.aLow + saR.mid * g.aMid + saR.high * g.aHigh
            }
            if (o < xfN) {
                val w = o.toFloat() / xfN
                aPartL = aL[t] * (1f - w) + aPartL * w
                aPartR = aR[t] * (1f - w) + aPartR * w
            }
            oL[t] = aPartL + bL
            oR[t] = aPartR + bR
        }
        for (o in mixF until bn) {
            val t = tB0 + o
            val lb = levelB(o)
            oL[t] = bs.left[o] * lb + (if (echo && o < wetL.size) wetL[o] * ECHO_WET else 0f)
            oR[t] = bs.right[o] * lb + (if (echo && o < wetR.size) wetR[o] * ECHO_WET else 0f)
        }
    }

    /** Écart de loudness résiduel entre A et B (les WAV sont déjà normalisés : normalement ≈ 1,0) ; borné à [0,7 ; 1,4]. */
    private fun levelGainB(a: MixProfile, b: MixProfile): Double =
        10.0.pow((a.loudnessDb - b.loudnessDb) / 20.0).coerceIn(0.7, 1.4)

    /** Limiteur à gain lissé par blocs de 512 frames : renvoie le nombre de blocs réduits (0 = rien n'a été touché). */
    private fun smoothLimit(l: FloatArray, r: FloatArray, from: Int, to: Int): Int {
        val block = 512
        val n = (to - from + block - 1) / block
        if (n <= 0) return 0
        val g = FloatArray(n) { 1f }
        for (bi in 0 until n) {
            val s = from + bi * block
            val e = min(to, s + block)
            var pk = 0f
            for (i in s until e) pk = max(pk, max(abs(l[i]), abs(r[i])))
            if (pk > LIMITER_CEILING) g[bi] = LIMITER_CEILING / pk
        }
        val env = FloatArray(n) { i -> min(g[i], min(g.getOrElse(i - 1) { 1f }, g.getOrElse(i + 1) { 1f })) }
        var reduced = 0
        for (bi in 0 until n) {
            if (env[bi] < 1f) reduced++
        }
        if (reduced == 0) return 0
        for (bi in 0 until n) {
            val s = from + bi * block
            val e = min(to, s + block)
            val gPrev = if (bi == 0) env[0] else (env[bi - 1] + env[bi]) / 2f
            val gNext = if (bi == n - 1) env[bi] else (env[bi] + env[bi + 1]) / 2f
            for (i in s until e) {
                val u = (i - s).toFloat() / (e - s)
                val gain = gPrev + (gNext - gPrev) * u
                l[i] *= gain; r[i] *= gain
            }
        }
        return reduced
    }

    private fun longestSilenceMs(l: FloatArray, r: FloatArray, sr: Int): Long {
        var run = 0; var best = 0
        for (i in l.indices) {
            if (abs(l[i]) < 1e-4f && abs(r[i]) < 1e-4f) { run++; if (run > best) best = run } else run = 0
        }
        return best * 1000L / sr
    }

    private fun fail(label: String, why: String): PreparedTransition? {
        logger.logWarn(DjLogger.Category.TRANSITION, "RENDU $label : refusé — $why")
        return null
    }

    companion object {
        private const val WARM_FRAMES = 4_096
        private const val SYNTH_MARGIN = 12_288
        private const val ECHO_WET = 0.7f
        private const val LIMITER_CEILING = 0.99f
        private const val XF_FRAMES = 2_205
        private const val MAX_ALIGN_TRIES = 3
    }
}