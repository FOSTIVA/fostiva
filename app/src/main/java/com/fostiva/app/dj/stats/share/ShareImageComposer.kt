package com.fostiva.app.dj.stats.share

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import com.fostiva.app.R
import com.fostiva.app.dj.stats.catalog.BandSpec
import com.fostiva.app.dj.stats.catalog.StatNarrative
import com.fostiva.app.dj.stats.catalog.StoryBackgroundSpecs
import com.fostiva.app.dj.stats.catalog.StoryBackgroundStyle
import com.fostiva.app.dj.stats.catalog.StoryPalettes
import com.fostiva.app.dj.util.DjLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Fostiva — Page Statistiques : génère l'image JPEG partagée pour une carte (voir
 * §29/30 de la relecture externe — "une vraie composition autonome", pas un
 * simple screenshot). Dessin fait en Canvas/Bitmap classique (android.graphics)
 * plutôt que via une capture de composable : plus simple à garantir stable ici,
 * et suffisant pour une image d'export fixe (texte + artwork + filigrane).
 *
 * CORRECTIF (voir discussion) : le fond (style spots/rubans, angles, palette)
 * utilise EXACTEMENT la même logique que [com.fostiva.app.ui.stats.DynamicStoryBackground]
 * via [StoryBackgroundSpecs] (partagé, dérivé uniquement du seed) — l'image
 * partagée reproduit donc fidèlement ce qui était affiché à l'écran, style
 * compris (seule l'animation elle-même ne peut pas être reproduite dans un JPEG
 * statique).
 *
 * CORRECTIF (voir discussion) : la taille de la pochette est désormais adaptée
 * à l'espace réellement disponible une fois le texte mesuré, plutôt qu'une
 * taille fixe qui pouvait pousser le texte hors du cadre pour les légendes longues.
 *
 * Aucun réseau requis, aucune donnée personnelle superflue dans l'image (voir
 * §29). Réutilise le FileProvider déjà configuré pour le partage de morceaux
 * (`${applicationId}.fileprovider`, chemin `fostiva_cache` = getCacheDir()).
 */
@Singleton
class ShareImageComposer @Inject constructor(
    private val logger: DjLogger,
) {
    companion object {
        private const val CANVAS_SIZE = 1080
        private const val MAX_ARTWORK_SIZE = 640f
        private const val MIN_ARTWORK_SIZE = 260f
        private const val JPEG_QUALITY = 92
        private const val TOP_RESERVED = 220f
        private const val BOTTOM_RESERVED = 130f
        private const val GAP_BETWEEN = 70f

        /** Largeur du logo sur l'image partagée, en fraction de la largeur de l'image (ratio du logo conservé). */
        private const val SHARE_LOGO_WIDTH_FRACTION = 0.34f
    }

    /**
     * Construit l'image puis lance le sélecteur de partage Android. [artwork] est
     * optionnel (toutes les cartes n'ont pas de morceau associé — ex: contrastes).
     * [paletteSeed] fixe le fond (palette + style + angles de rubans, voir
     * [StoryBackgroundSpecs]) — doit être la même valeur que celle utilisée à
     * l'écran au moment du partage.
     */
    suspend fun share(context: Context, cardId: String, narrative: StatNarrative, artwork: Bitmap?, paletteSeed: Int) {
        withContext(Dispatchers.Default) {
            logger.timed(DjLogger.Category.STATS, "ShareImageComposer.share($cardId)") {
                try {
                    val bitmap = render(narrative, artwork, paletteSeed)
                    val file = saveToCache(context, bitmap, cardId)
                    logger.log(DjLogger.Category.STATS, "Image de partage écrite : ${file.absolutePath} (${file.length()} octets)")
                    withContext(Dispatchers.Main) { launchShareIntent(context, file) }
                } catch (e: Exception) {
                    logger.log(DjLogger.Category.STATS, "ERREUR ShareImageComposer.share($cardId) : ${e.message}")
                }
            }
        }
    }

    /**
     * Partage d'une carte — Story OU Dashboard plein écran (même chemin pour les deux). [captured] est la
     * capture EXACTE de la composition vue à l'écran (fond, icône, pochette, graphe, texte — voir
     * StoryPager / ExpandedStatOverlay) ; on n'y ajoute que le LOGO Fostiva dans la zone basse que la
     * mise en page (StatFullCardContent) laisse libre à cet effet. Les deux modes ayant la même
     * composition, l'image partagée a toujours le même format et le même aspect.
     */
    suspend fun shareCaptured(context: Context, cardId: String, captured: Bitmap) {
        withContext(Dispatchers.Default) {
            logger.timed(DjLogger.Category.STATS, "ShareImageComposer.shareCaptured($cardId)") {
                try {
                    val bitmap = composeCaptured(context, captured)
                    // PNG SANS PERTE (et non JPEG) : le JPEG, même à qualité élevée, adoucit le texte blanc sur
                    // dégradé coloré (sous-échantillonnage des couleurs, artefacts) — l'image partagée semblait
                    // floue. Le PNG est pixel pour pixel ce que l'utilisateur voit.
                    val file = saveCapturedPng(context, bitmap, cardId)
                    logger.log(
                        DjLogger.Category.STATS,
                        "Image de partage (capture de la carte + logo) écrite en PNG sans perte : ${file.absolutePath} " +
                                "(${bitmap.width}x${bitmap.height}, ${file.length() / 1024} Ko)",
                    )
                    withContext(Dispatchers.Main) { launchShareIntent(context, file) }
                } catch (e: Exception) {
                    logger.log(DjLogger.Category.STATS, "ERREUR ShareImageComposer.shareCaptured($cardId) : ${e.message}")
                }
            }
        }
    }

    /** PNG sans perte dans le cache de partage ; supprime au passage les anciennes images (> 6 h) pour ne pas encombrer le cache. */
    private fun saveCapturedPng(context: Context, bitmap: Bitmap, cardId: String): File {
        val dir = File(context.cacheDir, "stats_shares").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 6 * 60 * 60 * 1000L
        val purged = dir.listFiles()?.count { it.lastModified() < cutoff && it.delete() } ?: 0
        if (purged > 0) logger.log(DjLogger.Category.STATS, "Cache de partage : $purged ancienne(s) image(s) supprimée(s)")
        val safeId = cardId.replace(Regex("[^a-zA-Z0-9_]"), "_")
        val file = File(dir, "fostiva_stats_${safeId}_${System.currentTimeMillis()}.png")
        val started = System.currentTimeMillis()
        FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        logger.log(DjLogger.Category.STATS, "Encodage PNG de ${bitmap.width}x${bitmap.height} en ${System.currentTimeMillis() - started}ms")
        return file
    }

    private fun composeCaptured(context: Context, captured: Bitmap): Bitmap {
        // Une capture de GraphicsLayer peut être matérielle (HARDWARE) : non dessinable sur un
        // Canvas logiciel — on la recopie alors en ARGB_8888.
        val source = if (captured.config == Bitmap.Config.HARDWARE) {
            logger.log(DjLogger.Category.STATS, "composeCaptured : capture matérielle, copie en ARGB_8888")
            captured.copy(Bitmap.Config.ARGB_8888, false) ?: throw IllegalStateException("copie de la capture impossible")
        } else captured

        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(source, 0f, 0f, null)

        val w = out.width.toFloat()
        val h = out.height.toFloat()

        // Léger dégradé sombre en bas : garde le logo lisible quel que soit le fond.
        val scrimTop = h * 0.80f
        val scrim = Paint().apply {
            shader = LinearGradient(0f, scrimTop, 0f, h, Color.TRANSPARENT, Color.argb(110, 0, 0, 0), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, scrimTop, w, h, scrim)

        // Logo Fostiva (vecteur blanc de l'application) centré dans la zone basse libre.
        // CORRECTIF : le logo, très large, était forcé dans un carré (donc écrasé horizontalement).
        // On lit maintenant son ratio largeur/hauteur dans le drawable et on le dessine à son vrai
        // format ; sa largeur vaut SHARE_LOGO_WIDTH_FRACTION de l'image, plafonnée par la hauteur
        // restante pour que logo + année tiennent toujours dans la zone libre, quel que soit l'écran.
        val logoTop = h * 0.865f
        val yearBaselineGap = w * 0.05f
        val bottomMargin = w * 0.04f
        val logo = androidx.core.content.ContextCompat.getDrawable(context, com.fostiva.app.R.drawable.ic_fostiva_logo)?.mutate()
        val logoRatio = if (logo != null && logo.intrinsicWidth > 0 && logo.intrinsicHeight > 0) {
            logo.intrinsicWidth.toFloat() / logo.intrinsicHeight.toFloat()
        } else 1f
        val maxLogoHeight = (h - logoTop - yearBaselineGap - bottomMargin).coerceAtLeast(1f)
        val logoHeight = minOf(w * SHARE_LOGO_WIDTH_FRACTION / logoRatio, maxLogoHeight)
        val logoWidth = logoHeight * logoRatio
        if (logo != null) {
            val left = ((w - logoWidth) / 2f).roundToInt()
            val top = logoTop.roundToInt()
            logo.setBounds(left, top, left + logoWidth.roundToInt(), top + logoHeight.roundToInt())
            logo.draw(canvas)
        } else {
            logger.log(DjLogger.Category.STATS, "⚠ logo ic_fostiva_logo introuvable — partage sans logo")
        }

        // Sous le logo : uniquement l'année (le mot Fostiva n'est plus écrit).
        val yearPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = 220
            textSize = w * 0.032f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.25f
        }
        canvas.drawText(
            Calendar.getInstance().get(Calendar.YEAR).toString(),
            w / 2f,
            logoTop + logoHeight + yearBaselineGap,
            yearPaint,
        )

        if (source !== captured) source.recycle()
        return out
    }

    private fun render(narrative: StatNarrative, artwork: Bitmap?, paletteSeed: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val size = CANVAS_SIZE.toFloat()
        val palette = StoryPalettes.paletteFor(paletteSeed)

        canvas.drawColor(StoryBackgroundSpecs.baseColorFor(palette).toArgb())

        when (StoryBackgroundSpecs.styleFor(paletteSeed)) {
            StoryBackgroundStyle.SPOTLIGHT -> drawSpotlightBackground(canvas, size, palette)
            StoryBackgroundStyle.RIBBONS -> drawRibbonBackground(canvas, size, palette, paletteSeed)
        }

        // Filigrane discret "Fostiva" en haut — voir §29/30 relecture externe.
        val wordmarkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 40f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.18f
        }
        canvas.drawText("Fostiva", CANVAS_SIZE / 2f, 130f, wordmarkPaint)

        // CORRECTIF (voir discussion — "le texte sort de l'image") : on mesure
        // d'abord la hauteur réelle du texte (StaticLayout gère le retour à la
        // ligne automatiquement selon la longueur de la légende), PUIS on
        // dimensionne la pochette pour qu'elle tienne dans l'espace restant —
        // au lieu d'une taille de pochette fixe qui pouvait pousser le texte
        // hors du cadre pour les légendes longues.
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 62f
            isFakeBoldText = true
        }
        val maxTextWidth = CANVAS_SIZE - 140
        val titleLayout = StaticLayout.Builder
            .obtain(narrative.shareCaption, 0, narrative.shareCaption.length, titlePaint, maxTextWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(1f, 1.05f)
            .build()
        val titleHeight = titleLayout.height.toFloat()

        val availableHeight = CANVAS_SIZE - TOP_RESERVED - BOTTOM_RESERVED
        var contentTop = TOP_RESERVED

        if (artwork != null) {
            val artworkSize = (availableHeight - titleHeight - GAP_BETWEEN).coerceIn(MIN_ARTWORK_SIZE, MAX_ARTWORK_SIZE)
            val left = (CANVAS_SIZE - artworkSize) / 2f
            val rect = RectF(left, contentTop, left + artworkSize, contentTop + artworkSize)

            // Ombre douce derrière la pochette.
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 0, 0, 0) }
            canvas.drawRoundRect(RectF(rect).apply { offset(0f, 18f) }, 32f, 32f, shadowPaint)

            val clipPath = Path().apply { addRoundRect(rect, 32f, 32f, Path.Direction.CW) }
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawBitmap(artwork, null, rect, null)
            canvas.restore()

            contentTop = rect.bottom + GAP_BETWEEN
        } else {
            contentTop = TOP_RESERVED + (availableHeight - titleHeight) / 2f
        }

        canvas.save()
        canvas.translate(CANVAS_SIZE / 2f - maxTextWidth / 2f, contentTop)
        titleLayout.draw(canvas)
        canvas.restore()

        // Filigrane bas — identifiant de carte discret (voir §30 relecture externe).
        val yearLabel = "Fostiva • ${Calendar.getInstance().get(Calendar.YEAR)}"
        val watermarkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 255, 255, 255)
            textSize = 26f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(yearLabel, CANVAS_SIZE / 2f, CANVAS_SIZE - 60f, watermarkPaint)

        return bitmap
    }

    private fun drawSpotlightBackground(canvas: Canvas, size: Float, palette: StoryPalettes.Palette) {
        // Positions figées (un JPEG ne peut pas être animé) mais même palette /
        // même esprit visuel que DynamicStoryBackground.
        drawSpotlight(canvas, size * 0.20f, size * 0.18f, size * 0.85f, palette.primary.toArgb())
        drawSpotlight(canvas, size * 0.85f, size * 0.75f, size * 0.75f, palette.secondary.toArgb())
        drawSpotlight(canvas, size * 0.30f, size * 0.85f, size * 0.65f, palette.tertiary.toArgb())
    }

    private fun drawSpotlight(canvas: Canvas, cx: Float, cy: Float, radius: Float, colorArgb: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(
                    Color.argb(140, Color.red(colorArgb), Color.green(colorArgb), Color.blue(colorArgb)),
                    Color.argb(0, Color.red(colorArgb), Color.green(colorArgb), Color.blue(colorArgb)),
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, radius, paint)
    }

    /**
     * CORRECTIF (voir discussion) : mêmes angles/largeurs de rubans que
     * DynamicStoryBackground pour le même [paletteSeed] (voir
     * [StoryBackgroundSpecs.bandSpecsFor]) — position "au repos" (shift=0),
     * l'animation elle-même n'a pas d'équivalent dans un JPEG statique.
     */
    private fun drawRibbonBackground(canvas: Canvas, size: Float, palette: StoryPalettes.Palette, seed: Int) {
        val colors = listOf(palette.primary, palette.secondary, palette.tertiary, palette.primary, palette.secondary, palette.tertiary)
            .map { it.toArgb() }
        val bandCount = colors.size
        val baseBandHeight = size / bandCount * 1.7f
        val bandSpecs = StoryBackgroundSpecs.bandSpecsFor(seed, bandCount)

        for (i in 0 until bandCount) {
            drawBand(canvas, bandSpecs[i], progress = i.toFloat() / bandCount, size = size, baseBandHeight = baseBandHeight, colorArgb = colors[i])
        }
    }

    private fun drawBand(canvas: Canvas, spec: BandSpec, progress: Float, size: Float, baseBandHeight: Float, colorArgb: Int) {
        val y = progress * (size * 1.6f) - size * 0.3f
        val bandHeight = baseBandHeight * spec.widthFactor
        val transparent = Color.argb(0, Color.red(colorArgb), Color.green(colorArgb), Color.blue(colorArgb))
        val opaque = Color.argb(153, Color.red(colorArgb), Color.green(colorArgb), Color.blue(colorArgb)) // ~0.6 alpha

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                -size * 0.3f, 0f, size * 1.3f, 0f,
                intArrayOf(transparent, opaque, transparent),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }

        canvas.save()
        canvas.rotate(spec.angleDeg, size / 2f, y + bandHeight / 2f)
        canvas.drawRoundRect(RectF(-size * 0.3f, y, size * 1.3f, y + bandHeight), bandHeight / 2f, bandHeight / 2f, paint)
        canvas.restore()
    }

    private fun saveToCache(context: Context, bitmap: Bitmap, cardId: String): File {
        val dir = File(context.cacheDir, "stats_shares").apply { mkdirs() }
        val safeId = cardId.replace(Regex("[^a-zA-Z0-9_]"), "_")
        val file = File(dir, "fostiva_stats_${safeId}_${System.currentTimeMillis()}.jpg")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        }
        return file
    }

    private fun launchShareIntent(context: Context, file: File) {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (file.extension.equals("png", ignoreCase = true)) "image/png" else "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.stats_share_chooser)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK.takeIf { context !is android.app.Activity } ?: 0)
        })
    }
}