package com.fostiva.app.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import com.fostiva.app.ui.background.SceneRenderer
import com.fostiva.app.ui.background.ScenePalettes
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fostiva — Bitmaps du widget : décodage RÉDUIT, mise en cache, barre de progression dessinée.
 *
 * ── POURQUOI CE FICHIER (cause probable n°2 de « Impossible de charger le widget ») ──────────────
 * Les widgets sont des RemoteViews : tout Bitmap placé dans un widget est sérialisé dans un Parcel
 * envoyé au launcher (limite Binder ≈ 1 Mo par transaction, et le framework refuse en plus tout bitmap
 * dépassant ~ 1,5 × la surface de l'écran en octets → IllegalArgumentException « Bitmap too large »).
 * L'ancien widget faisait `BitmapFactory.decodeFile(artworkPath)` à PLEINE résolution (une pochette
 * 1000×1000 ou plus pèse 4 Mo+) et rejouait cette image à chaque redessin (≈ 1 fois par seconde).
 * Selon le téléphone (résolution d'écran, version d'Android, launcher) le widget échouait alors —
 * notamment après un redémarrage ou une mise à jour, quand l'état sauvegardé contient une pochette
 * et que le widget se redessine immédiatement. Ici TOUT bitmap est ramené à une taille maîtrisée :
 *   • fond      ≤ [BACKGROUND_MAX_SIDE_PX] px sur le grand côté (≈ 0,6 Mo) ;
 *   • pochette  = carré de la taille d'affichage exacte, coins arrondis déjà appliqués (≈ 0,1 Mo) ;
 *   • barre     = quelques dizaines de Ko.
 *
 * ── CACHE ────────────────────────────────────────────────────────────────────────────────────────
 * Le widget est recomposé en continu pendant la lecture : décoder le JPEG à chaque seconde serait
 * un gaspillage de batterie. Un [LruCache] (6 Mo max) mémorise les bitmaps décodés ; la clé contient
 * le chemin + date de modification + taille demandée (une pochette modifiée est donc redécodée).
 */
object WidgetBitmaps {

    private const val TAG = "Bitmaps"
    private const val CACHE_BYTES = 6 * 1024 * 1024

    /** Grand côté maximal du fond (pochette plein cadre). */
    const val BACKGROUND_MAX_SIDE_PX = 400

    /** Taille de la scène (≈ 2:1, recadrée selon le format du widget). */
    private const val SCENE_WIDTH_PX = 440
    private const val SCENE_HEIGHT_PX = 220

    private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    // ── Fond (pochette plein cadre, recadrée par Glance en ContentScale.Crop) ────────────────────

    fun background(context: Context, path: String, maxSidePx: Int = BACKGROUND_MAX_SIDE_PX): Bitmap? {
        val file = fileOrNull(context, path) ?: return null
        val key = "bg|${file.absolutePath}|${file.lastModified()}|$maxSidePx"
        cache.get(key)?.let { return it }
        return guarded(context, "fond") {
            val decoded = decodeSampled(file, maxSidePx) ?: return@guarded null
            val longest = max(decoded.width, decoded.height)
            val result = if (longest > maxSidePx) {
                val ratio = maxSidePx.toFloat() / longest
                Bitmap.createScaledBitmap(
                    decoded,
                    max(1, (decoded.width * ratio).roundToInt()),
                    max(1, (decoded.height * ratio).roundToInt()),
                    true,
                ).also { if (it !== decoded) decoded.recycle() }
            } else decoded
            cache.put(key, result)
            WidgetLog.i(context, TAG, "fond décodé ${result.width}x${result.height} (${result.byteCount / 1024} Ko) ← ${file.name}")
            result
        }
    }

    // ── AJOUT (fonds sans pochette) : scène « spotlights » statique ─────────────────────────────

    /**
     * Image FIXE de la scène « spotlights » pour une chanson sans pochette (le widget ne s'anime pas : il est
     * redessiné à chaque changement de morceau). Même moteur que la page Lecture ([SceneRenderer]) ; palette et
     * disposition déterminées par [seed]. Recadrée par Glance en ContentScale.Crop, comme les pochettes.
     */
    fun scene(context: Context, seed: Long, widthPx: Int = SCENE_WIDTH_PX, heightPx: Int = SCENE_HEIGHT_PX, bpm: Float = 0f): Bitmap? {
        val key = "scene|$seed|$widthPx|$heightPx"
        cache.get(key)?.let { return it }
        return guarded(context, "scène") {
            val bmp = SceneRenderer.renderBitmap(seed, widthPx, heightPx, bpm) ?: return@guarded null
            cache.put(key, bmp)
            WidgetLog.i(context, TAG, "scène ${bmp.width}x${bmp.height} (${bmp.byteCount / 1024} Ko) — palette #${ScenePalettes.indexFor(seed)} « ${ScenePalettes.name(ScenePalettes.indexFor(seed))} », graine=$seed")
            bmp
        }
    }

    // ── Pochette carrée à coins arrondis (affichée à côté du titre) ──────────────────────────────

    fun coverTile(context: Context, path: String, sizePx: Int, radiusPx: Float): Bitmap? {
        val file = fileOrNull(context, path) ?: return null
        val size = max(8, sizePx)
        val key = "cover|${file.absolutePath}|${file.lastModified()}|$size|${radiusPx.roundToInt()}"
        cache.get(key)?.let { return it }
        return guarded(context, "pochette") {
            val decoded = decodeSampled(file, size) ?: return@guarded null
            val side = min(decoded.width, decoded.height)
            val scale = size.toFloat() / side
            val matrix = Matrix().apply {
                postTranslate(-((decoded.width - side) / 2f), -((decoded.height - side) / 2f))   // recadrage centré
                postScale(scale, scale)
            }
            val shader = BitmapShader(decoded, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader }
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Canvas(out).drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), radiusPx, radiusPx, paint)
            decoded.recycle()
            cache.put(key, out)
            WidgetLog.i(context, TAG, "pochette ${size}x$size rayon=${radiusPx.roundToInt()}px (${out.byteCount / 1024} Ko) ← ${file.name}")
            out
        }
    }

    // ── Barre de progression ─────────────────────────────────────────────────────────────────────

    /**
     * Barre arrondie dessinée au pixel : [progress] (0..1) est quantifié sur [widthPx] pas, soit
     * ~ 600 positions distinctes — beaucoup plus fin que les 12 segments de l'ancienne version, donc
     * « plus proche de la réalité ». Un seul bitmap (≈ 30 Ko) au lieu de dizaines de vues RemoteViews
     * (qui dépassaient les limites du launcher). L'interaction (tap pour se déplacer dans le
     * morceau) est assurée par des zones cliquables transparentes superposées (voir Glance).
     */
    fun progressBar(widthPx: Int, heightPx: Int, progress: Float, fillColor: Int, trackColor: Int): Bitmap {
        val w = max(16, widthPx)
        val h = max(4, heightPx)
        val filled = (progress.coerceIn(0f, 1f) * w).roundToInt()
        val key = "bar|$w|$h|$filled|$fillColor|$trackColor"
        cache.get(key)?.let { return it }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val radius = h / 2f
        val full = RectF(0f, 0f, w.toFloat(), h.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        paint.color = trackColor
        canvas.drawRoundRect(full, radius, radius, paint)
        if (filled > 0) {
            canvas.save()
            canvas.clipRect(0f, 0f, filled.toFloat(), h.toFloat())   // même arrondi que la piste, tronqué à la position
            paint.color = fillColor
            canvas.drawRoundRect(full, radius, radius, paint)
            canvas.restore()
        }
        cache.put(key, out)
        return out
    }

    // ── Outils ───────────────────────────────────────────────────────────────────────────────────

    private fun fileOrNull(context: Context, path: String): File? {
        if (path.isBlank()) return null
        val file = File(path)
        if (!file.isFile) {
            WidgetLog.iOnChange(context, "$TAG-absent", path, "$TAG: fichier d'image absent ($path) → repli logo")
            return null
        }
        return file
    }

    /** Décode en réduisant par puissances de 2 sans jamais descendre sous [minSidePx] sur le petit côté. */
    private fun decodeSampled(file: File, minSidePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= minSidePx && bounds.outHeight / (sample * 2) >= minSidePx) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, options)
    }

    /** Un bitmap raté (fichier corrompu, mémoire) ne doit jamais empêcher le widget de s'afficher. */
    private inline fun guarded(context: Context, what: String, block: () -> Bitmap?): Bitmap? =
        try {
            block()
        } catch (e: OutOfMemoryError) {
            cache.evictAll()
            WidgetLog.e(context, TAG, "mémoire insuffisante pendant le décodage ($what) → cache vidé, repli logo", e)
            null
        } catch (e: Exception) {
            WidgetLog.e(context, TAG, "échec du décodage ($what)", e)
            null
        }
}