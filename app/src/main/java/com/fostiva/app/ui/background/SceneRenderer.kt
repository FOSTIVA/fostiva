package com.fostiva.app.ui.background

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/**
 * Fostiva — Moteur de rendu de la scène « spotlights » (fond d'une chanson sans pochette).
 *
 * NOUVEAU FICHIER. Dessin pur android.graphics (aucune dépendance Compose) : la même classe sert
 *  - à la page Lecture (images animées, via [MusicSceneBackground]) ;
 *  - au widget (une seule image fixe, via [renderBitmap]).
 *
 * La scène, vue en coupe puis du dessus :
 *  1. des faisceaux de projecteurs tombent du haut de la scène, se balancent d'une mesure sur l'autre et
 *     « respirent » sur le temps (BPM) ;
 *  2. là où ils touchent le sol naissent des flaques de lumière ;
 *  3. au sol, vues du dessus, des ondes concentriques ondulent et s'étendent au rythme de la musique ;
 *  4. quelques poussières lumineuses flottent dans les faisceaux.
 * L'énergie du morceau règle l'intensité des pulsations. Tout est précalculé à partir de la graine : une
 * chanson a toujours la même disposition de projecteurs.
 */
class SceneRenderer(seed: Long) {

    private class Beam(
        val originX: Float, val baseAngle: Float, val swayAmp: Float, val swaySpeed: Float,
        val phase: Float, val halfAngle: Float, val slot: Int,
    )

    private class Mote(val x: Float, val y0: Float, val speed: Float, val size: Float, val phase: Float)

    private val beams: List<Beam>
    private val motes: List<Mote>

    init {
        val r = Random(ScenePalettes.mix(seed))
        beams = List(BEAM_COUNT) { i ->
            val ox = (i + 0.5f) / BEAM_COUNT + (r.nextFloat() - 0.5f) * 0.08f
            Beam(
                originX = ox,
                baseAngle = (0.5f - ox) * 0.85f + (r.nextFloat() - 0.5f) * 0.18f,
                swayAmp = 0.16f + r.nextFloat() * 0.16f,
                swaySpeed = 0.6f + r.nextFloat() * 0.8f,
                phase = r.nextFloat() * (2f * PI.toFloat()),
                halfAngle = 0.070f + r.nextFloat() * 0.045f,
                slot = i % 3,
            )
        }
        motes = List(MOTE_COUNT) {
            Mote(r.nextFloat(), r.nextFloat(), 0.012f + r.nextFloat() * 0.03f, 0.6f + r.nextFloat() * 1.2f, r.nextFloat() * 6.28f)
        }
    }

    private val screen = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = screen }
    private val poolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = screen }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; xfermode = screen }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = screen }
    private val hazePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = screen }
    private val path = Path()

    // ── Scène plein cadre (page Lecture, widget) ──────────────────────────────

    /**
     * @param t        temps en secondes (animation) ; image fixe : valeur quelconque
     * @param palette  couleurs (déjà interpolées pendant une transition)
     * @param showBeams false = ni faisceaux (spotlights) ni flaques de lumière à leur pied : seuls restent la brume, les ondes et
     *                  les poussières. Préférences › Apparence › « Spotlights » (désactivés par défaut : les faisceaux qui balayent
     *                  l'écran peuvent donner la nausée). Le widget (image fixe) garde les faisceaux : true par défaut.
     */
    fun draw(canvas: Canvas, w: Float, h: Float, t: Float, palette: ScenePalette, traits: SceneTraits, seed: Long, showBeams: Boolean = true) {
        if (w <= 0f || h <= 0f) return
        val bpm = ScenePalettes.effectiveBpm(traits.bpm, seed)
        val beatHz = bpm / 60f
        val beatPhase = t * beatHz                       // nombre de temps écoulés
        val energy = traits.energy.coerceIn(0f, 1f)
        val punch = 0.35f + 0.65f * energy               // amplitude des pulsations

        canvas.drawColor(palette.base)

        // Brume de lumière en haut (donne de la profondeur aux faisceaux)
        hazePaint.shader = LinearGradient(0f, 0f, 0f, h * 0.55f, withAlpha(palette.beamB, 0.20f), withAlpha(palette.beamB, 0f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h * 0.55f, hazePaint)

        val floorY = h * FLOOR_FRACTION
        val cx = w * 0.5f
        val cy = h * 0.80f

        // 1. Faisceaux + 2. flaques au sol (les flaques naissent des faisceaux : les deux suivent le réglage « Spotlights »)
        if (showBeams) for (b in beams) {
            val sway = sin(t * (beatHz / 4f) * b.swaySpeed * 2f * PI.toFloat() * 0.5f + b.phase) * b.swayAmp
            val angle = b.baseAngle + sway
            val pulse = (0.5f + 0.5f * cos(2f * PI.toFloat() * (beatPhase * 0.5f - b.phase / (2f * PI.toFloat())))).pow(2.2f)
            val intensity = 0.62f + 0.38f * pulse * punch
            val color = when (b.slot) { 0 -> palette.beamA; 1 -> palette.beamB; else -> palette.glow }

            val ax = b.originX * w
            val ay = -h * 0.03f
            val dx = sin(angle); val dy = cos(angle)
            val length = h * 1.18f
            val ex = ax + dx * length; val ey = ay + dy * length
            val hw = tan(b.halfAngle) * length
            val px = dy; val py = -dx                      // perpendiculaire
            path.reset()
            path.moveTo(ax - px * w * 0.012f, ay - py * w * 0.012f)
            path.lineTo(ex + px * hw, ey + py * hw)
            path.lineTo(ex - px * hw, ey - py * hw)
            path.lineTo(ax + px * w * 0.012f, ay + py * w * 0.012f)
            path.close()
            beamPaint.shader = LinearGradient(ax, ay, ex, ey, withAlpha(color, 0.46f * intensity), withAlpha(color, 0f), Shader.TileMode.CLAMP)
            canvas.drawPath(path, beamPaint)

            // flaque de lumière à l'intersection avec le sol
            val tFloor = (floorY - ay) / dy
            val fx = ax + dx * tFloor
            val rad = w * (0.15f + 0.04f * intensity)
            poolPaint.shader = RadialGradient(0f, 0f, rad, withAlpha(color, 0.42f * intensity), withAlpha(color, 0f), Shader.TileMode.CLAMP)
            canvas.save()
            canvas.translate(fx, floorY + h * 0.035f)
            canvas.scale(1f, 0.30f)
            canvas.drawCircle(0f, 0f, rad, poolPaint)
            canvas.restore()
        }

        // 3. Ondes vues du dessus, au sol
        drawRings(canvas, cx, cy, w * 0.64f, 0.30f, t, beatHz, beatPhase, punch, palette)

        // 4. Poussières lumineuses
        for (m in motes) {
            val y = ((m.y0 - t * m.speed) % 1f + 1f) % 1f
            val x = (m.x + sin(t * 0.25f + m.phase) * 0.02f) * w
            val twinkle = 0.5f + 0.5f * sin(t * 1.3f + m.phase * 3f)
            dotPaint.color = withAlpha(palette.glow, 0.10f + 0.30f * twinkle)
            canvas.drawCircle(x, y * h, m.size * w * 0.0045f, dotPaint)
        }
    }

    // ── Tuile carrée (remplace la pochette absente sur la page Lecture) ───────

    /** Ondes concentriques vues du dessus, sur fond sombre teinté : le « cœur » de la scène, en petit. */
    fun drawCover(canvas: Canvas, size: Float, t: Float, palette: ScenePalette, traits: SceneTraits, seed: Long) {
        if (size <= 0f) return
        val bpm = ScenePalettes.effectiveBpm(traits.bpm, seed)
        val beatHz = bpm / 60f
        val beatPhase = t * beatHz
        val punch = 0.35f + 0.65f * traits.energy.coerceIn(0f, 1f)

        canvas.drawColor(palette.base)
        hazePaint.shader = RadialGradient(size / 2f, size / 2f, size * 0.75f, withAlpha(palette.beamB, 0.55f), withAlpha(palette.beamB, 0f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, size, size, hazePaint)
        drawRings(canvas, size / 2f, size / 2f, size * 0.72f, 1f, t, beatHz, beatPhase, punch, palette)

        // cœur lumineux qui bat avec le tempo
        val beat = (0.5f + 0.5f * cos(2f * PI.toFloat() * beatPhase)).pow(3f)
        val r = size * (0.075f + 0.03f * beat * punch)
        poolPaint.shader = RadialGradient(size / 2f, size / 2f, r * 2.6f, withAlpha(palette.glow, 0.85f), withAlpha(palette.glow, 0f), Shader.TileMode.CLAMP)
        canvas.drawCircle(size / 2f, size / 2f, r * 2.6f, poolPaint)
    }

    // ── Ondes ─────────────────────────────────────────────────────────────────

    private fun drawRings(
        canvas: Canvas, cx: Float, cy: Float, maxR: Float, ratioY: Float,
        t: Float, beatHz: Float, beatPhase: Float, punch: Float, palette: ScenePalette,
    ) {
        val speed = (beatHz * 0.25f).coerceIn(0.18f, 0.50f)
        val beat = (0.5f + 0.5f * cos(2f * PI.toFloat() * beatPhase)).pow(2.5f)
        val ripple = 0.022f + 0.045f * punch * (0.4f + 0.6f * beat)
        val twoPi = 2f * PI.toFloat()

        for (k in 0 until RING_COUNT) {
            val p = ((t * speed + k.toFloat() / RING_COUNT) % 1f + 1f) % 1f
            val eased = 1f - (1f - p) * (1f - p)                       // démarre vite, ralentit vers le bord
            val r = eased * maxR
            if (r < 2f) continue
            val alpha = ((1f - p).pow(1.4f) * (0.30f + 0.32f * punch)).coerceIn(0f, 1f)
            val color = if (k % 2 == 0) palette.glow else palette.beamA

            path.reset()
            for (s in 0..RING_POINTS) {
                val th = twoPi * s / RING_POINTS
                val rr = r * (1f + ripple * sin(3f * th + t * 1.35f + k) + ripple * 0.6f * sin(5f * th - t * 0.95f + k * 0.7f))
                val x = cx + rr * cos(th)
                val y = cy + rr * sin(th) * ratioY
                if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            val base = max(2f, maxR * 0.012f * (1.5f - p))
            ringPaint.color = withAlpha(color, alpha * 0.22f)          // halo large et doux
            ringPaint.strokeWidth = base * 3.4f
            canvas.drawPath(path, ringPaint)
            ringPaint.color = withAlpha(color, alpha)                  // trait net
            ringPaint.strokeWidth = base
            canvas.drawPath(path, ringPaint)
        }
    }

    private fun withAlpha(color: Int, a: Float): Int =
        (color and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255f).toInt() shl 24)

    companion object {
        private const val BEAM_COUNT = 5
        private const val MOTE_COUNT = 22
        private const val RING_COUNT = 6
        private const val RING_POINTS = 56
        private const val FLOOR_FRACTION = 0.70f

        /**
         * Image FIXE de la scène (widget) : palette et disposition déterminées par la graine, instant choisi
         * pour que les faisceaux soient bien ouverts. Retourne null si la taille est invalide.
         */
        fun renderBitmap(seed: Long, width: Int, height: Int, bpm: Float = 0f): Bitmap? {
            if (width <= 0 || height <= 0) return null
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val t = 2.4f + Math.floorMod(ScenePalettes.mix(seed), 40L) * 0.1f
            val palette = ScenePalettes.get(ScenePalettes.indexFor(seed))
            SceneRenderer(seed).draw(Canvas(bmp), width.toFloat(), height.toFloat(), t, palette, SceneTraits(bpm = bpm), seed)
            return bmp
        }
    }
}