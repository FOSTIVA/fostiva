package com.fostiva.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import com.fostiva.app.data.model.Song
import com.fostiva.app.ui.theme.ArtworkGradients
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Fostiva — Utilitaire : Génération d'artwork de substitution
 *
 * Génère un dégradé coloré déterministe pour les pistes sans artwork.
 * Le dégradé est stable : une même piste produit toujours le même résultat
 * (index calculé depuis hash(titre|artiste) % 16 palettes).
 *
 * Les initiales du titre et de l'artiste sont dessinées par-dessus le dégradé
 * pour améliorer la lisibilité dans les grilles et listes.
 *
 * Taille de sortie par défaut : 512 × 512 px (downscalé par Coil si besoin).
 */
@Singleton
class ArtworkFallbackGenerator @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    companion object {
        const val BITMAP_SIZE = 512
        /** Nombre de dégradés : suit la liste centralisée (ui/theme/ColorPalettes.kt). */
        private val PALETTE_COUNT = ArtworkGradients.count

        /**
         * Les 16 dégradés (couleur sombre → couleur claire) sont définis dans ui/theme/ColorPalettes.kt (source unique),
         * partagés avec
         * [com.fostiva.app.ui.background.ScenePalettes] pour que la pochette générée et la scène animée
         * restent de la même famille de couleurs.
         */
        val PALETTES: List<Pair<Int, Int>> = ArtworkGradients.argbPairs
    }

    // ── Palettes ──────────────────────────────────────────────────────

    // Les 16 palettes vivent désormais dans [PALETTES] (companion) : la scène « spotlights » les réutilise.

    // ── API publique ──────────────────────────────────────────────────

    /**
     * Génère un [Bitmap] de substitution pour une [Song].
     *
     * @param song        Piste dont le titre et l'artiste servent au hash de palette.
     * @param sizePixels  Taille du côté en pixels (défaut [BITMAP_SIZE] = 512).
     * @return            Bitmap ARGB_8888 de dimension [sizePixels] × [sizePixels].
     */
    fun generate(song: Song, sizePixels: Int = BITMAP_SIZE): Bitmap {
        val key = "${song.title}|${song.artist}"
        val paletteIndex = abs(key.hashCode()) % PALETTE_COUNT
        val bitmap = generateForIndex(paletteIndex, sizePixels)
        drawInitials(Canvas(bitmap), song, sizePixels)
        return bitmap
    }

    /**
     * Génère un [Bitmap] pour un index de palette donné (0..15).
     * Utilisé par les widgets et les tests unitaires.
     *
     * @param paletteIndex  Index dans [palettes], clampé à [0, PALETTE_COUNT-1].
     * @param sizePixels    Taille du côté en pixels (défaut [BITMAP_SIZE] = 512).
     */
    fun generateForIndex(paletteIndex: Int, sizePixels: Int = BITMAP_SIZE): Bitmap {
        val idx = paletteIndex.coerceIn(0, PALETTE_COUNT - 1)
        val (colorStart, colorEnd) = PALETTES[idx]

        val bitmap = Bitmap.createBitmap(sizePixels, sizePixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Dégradé vertical ligne par ligne
        val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (y in 0 until sizePixels) {
            val ratio = y.toFloat() / sizePixels
            gradPaint.color = blendColors(colorStart, colorEnd, ratio)
            canvas.drawLine(0f, y.toFloat(), sizePixels.toFloat(), y.toFloat(), gradPaint)
        }

        return bitmap
    }

    // ── Initiales (appelé depuis generate) ───────────────────────────

    private fun drawInitials(canvas: Canvas, song: Song, sizePixels: Int) {
        val initials = buildInitials(song.title, song.artist)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCFFFFFF.toInt()
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = sizePixels * 0.35f
        }
        val textY = (sizePixels / 2f) - ((textPaint.descent() + textPaint.ascent()) / 2f)
        canvas.drawText(initials, sizePixels / 2f, textY, textPaint)
    }

    private fun buildInitials(title: String, artist: String): String {
        val t = title.firstOrNull()?.uppercaseChar()?.toString() ?: ""
        val a = artist.firstOrNull()?.uppercaseChar()?.toString() ?: ""
        return if (a.isNotEmpty()) "$t$a" else t
    }

    // ── Helpers ───────────────────────────────────────────────────────

    private fun blendColors(c1: Int, c2: Int, ratio: Float): Int {
        val r = ((c1 shr 16 and 0xFF) * (1 - ratio) + (c2 shr 16 and 0xFF) * ratio).toInt()
        val g = ((c1 shr 8  and 0xFF) * (1 - ratio) + (c2 shr 8  and 0xFF) * ratio).toInt()
        val b = ((c1        and 0xFF) * (1 - ratio) + (c2        and 0xFF) * ratio).toInt()
        return 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
    }
}