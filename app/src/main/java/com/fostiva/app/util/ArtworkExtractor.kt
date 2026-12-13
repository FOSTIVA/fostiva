package com.fostiva.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.fostiva.app.data.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Extraction et cache d'artwork
 *
 * ════════════════════════════════════════════════════════════════════
 * CORRECTIONS APPLIQUÉES
 * ════════════════════════════════════════════════════════════════════
 *
 * BUG ICÔNES IDENTIQUES — Causes et fixes :
 *
 * CAUSE 1 — "0.jpg" partagé (scans précédents) :
 *   Les scans avant correction avaient créé un fichier "0.jpg" dans le
 *   cache (song.id=0 avant insert Room). Ce fichier contient l'artwork
 *   de la DERNIÈRE chanson scannée. Toutes les chansons dont artworkPath
 *   pointe vers "0.jpg" affichent la même image.
 *
 *   FIX : [purgeBadCacheEntries] supprime "0.jpg" du cache disque.
 *   Appelé depuis [LibraryScanner.scan] avant chaque scan.
 *   Après purge, les chansons avec artworkPath="0.jpg" reçoivent
 *   artworkPath=null en DB via [ScanDiffEngine] qui force le recalcul.
 *
 * CAUSE 2 — setDataSource(filePath) → SecurityException Android 10+ :
 *   FIX : utilise setDataSource(context, Uri) via ContentResolver.
 *
 * CAUSE 3 — id=0 pour nouvelles chansons (avant insert Room) :
 *   FIX : clé cache = filePath.hashCode() si id == 0L.
 *   (Et dans ScanDiffEngine, l'extraction se fait APRÈS l'insert.)
 *
 * CAUSE 4 — Coil cache disque partage la même entrée pour "0.jpg" :
 *   FIX : voir SongListItem — diskCacheKey = "artwork_${song.id}"
 *   force Coil à maintenir une entrée distincte par chanson.
 **/
@Singleton
class ArtworkExtractor @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val CACHE_DIR    = "artwork"
        private const val MAX_SIZE_PX  = 512
        private const val JPEG_QUALITY = 90

        /** Version haute résolution (grandes cartes de statistiques, partage) — cache séparé, jamais mélangé au standard. */
        private const val HD_CACHE_DIR    = "artwork_hd"
        private const val HD_MAX_SIZE_PX  = 1080
        private const val HD_JPEG_QUALITY = 95

        /** Nom de fichier du cache corrompu à purger. */
        private const val BAD_CACHE_FILE = "0.jpg"
    }

    val cacheDir: File by lazy {
        File(context.cacheDir, CACHE_DIR).also { it.mkdirs() }
    }

    // ── Purge des entrées corrompues ──────────────────────────────────────────

    /**
     * Supprime le fichier "0.jpg" du cache.
     *
     * Ce fichier est créé quand song.id=0 (avant insert Room) est utilisé
     * comme clé de cache. Il contient l'artwork d'une seule chanson mais
     * est référencé par TOUTES les chansons nouvellement scannées.
     *
     * Doit être appelé au début de chaque scan (avant l'extraction).
     * Les chansons avec artworkPath pointant vers ce fichier seront
     * recalculées par [ScanDiffEngine.forceRebuildBadArtworkPaths].
     *
     * @return true si le fichier existait et a été supprimé.
     */
    fun purgeBadCacheEntries(): Boolean {
        val bad = File(cacheDir, BAD_CACHE_FILE)
        return if (bad.exists()) {
            val deleted = bad.delete()
            Timber.i("ArtworkExtractor: purge de '$BAD_CACHE_FILE' → deleted=$deleted")
            deleted
        } else {
            false
        }
    }

    /**
     * Chemin absolu du fichier "0.jpg" — utilisé par [ScanDiffEngine]
     * pour identifier les artworkPath corrompus en DB.
     */
    fun badCachePath(): String = File(cacheDir, BAD_CACHE_FILE).absolutePath

    // ── Extraction principale ─────────────────────────────────────────────────

    /**
     * Extrait et met en cache l'artwork d'une [Song].
     *
     * @param song  Piste avec ID Room réel (≠ 0 idéalement).
     * @return      Chemin absolu du fichier JPEG en cache, ou null.
     */
    suspend fun extractAndCache(song: Song): String? = withContext(Dispatchers.IO) {
        // Clé unique : id Room si disponible, hash du filePath sinon
        val cacheKey = if (song.id != 0L) song.id else song.filePath.hashCode().toLong()
        val cacheFile = File(cacheDir, "$cacheKey.jpg")

        // Cache valide et fichier non modifié depuis → retourner directement
        if (cacheFile.exists() && cacheFile.lastModified() >= song.lastModifiedAt) {
            return@withContext cacheFile.absolutePath
        }

        val bitmap = extractBitmap(song) ?: return@withContext null

        return@withContext try {
            val scaled = scaleBitmap(bitmap)
            FileOutputStream(cacheFile).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
            cacheFile.absolutePath
        } catch (e: Exception) {
            Timber.w(e, "Artwork cache write failed id=${song.id}")
            null
        }
    }

    // ── Version haute résolution ──────────────────────────────────────────────

    private val hdCacheDir: File by lazy {
        File(context.cacheDir, HD_CACHE_DIR).also { it.mkdirs() }
    }

    /**
     * Pochette en HAUTE RÉSOLUTION (≤ [HD_MAX_SIZE_PX] px, JPEG q95) pour les grandes cartes de statistiques
     * et l'image partagée : le cache standard (≤ 512 px, q90) y serait agrandi donc flou.
     *
     * Jamais d'agrandissement : si l'image embarquée est plus petite que la limite, elle est gardée telle
     * quelle (au moins aussi nette que la version standard). Décodée avec sous-échantillonnage pour ne pas
     * charger en mémoire une pochette embarquée de plusieurs milliers de pixels. Mise en cache à part.
     *
     * @return chemin du fichier, ou null si le morceau n'a pas de pochette embarquée.
     */
    suspend fun extractHighRes(song: Song, maxSizePx: Int = HD_MAX_SIZE_PX): String? = withContext(Dispatchers.IO) {
        val cacheKey = if (song.id != 0L) song.id else song.filePath.hashCode().toLong()
        val cacheFile = File(hdCacheDir, "$cacheKey.jpg")
        if (cacheFile.exists() && cacheFile.lastModified() >= song.lastModifiedAt) {
            return@withContext cacheFile.absolutePath
        }

        val bytes = extractPictureBytes(song) ?: return@withContext null
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return@withContext null

            // Sous-échantillonnage par puissance de 2 en gardant au moins [maxSizePx] px, puis mise à l'échelle exacte.
            var sample = 1
            while (longest / (sample * 2) >= maxSizePx) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return@withContext null

            val w = decoded.width
            val h = decoded.height
            val result = if (maxOf(w, h) > maxSizePx) {
                val scale = maxSizePx.toFloat() / maxOf(w, h)
                Bitmap.createScaledBitmap(
                    decoded,
                    (w * scale).toInt().coerceAtLeast(1),
                    (h * scale).toInt().coerceAtLeast(1),
                    true,
                ).also { if (it !== decoded) decoded.recycle() }
            } else decoded

            FileOutputStream(cacheFile).use { out -> result.compress(Bitmap.CompressFormat.JPEG, HD_JPEG_QUALITY, out) }
            Timber.d("Artwork HD id=${song.id} : original=${bounds.outWidth}x${bounds.outHeight} -> ${result.width}x${result.height} (${cacheFile.length() / 1024} Ko)")
            result.recycle()
            cacheFile.absolutePath
        } catch (e: Exception) {
            Timber.w(e, "Artwork HD échoué id=${song.id}")
            null
        }
    }

    /** Octets bruts de la pochette embarquée (URI MediaStore d'abord, chemin absolu ensuite) — sans décoder l'image. */
    private fun extractPictureBytes(song: Song): ByteArray? {
        if (song.mediaStoreUri.isNotBlank()) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(song.mediaStoreUri))
                retriever.embeddedPicture?.let { return it }
            } catch (e: Exception) {
                Timber.v(e, "Artwork HD URI échoué : ${song.mediaStoreUri}")
            } finally {
                retriever.release()
            }
        }
        if (song.filePath.isNotBlank()) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(song.filePath)
                return retriever.embeddedPicture
            } catch (e: Exception) {
                Timber.v(e, "Artwork HD chemin échoué : ${song.filePath}")
            } finally {
                retriever.release()
            }
        }
        return null
    }

    // ── Extraction du bitmap ──────────────────────────────────────────────────

    private fun extractBitmap(song: Song): Bitmap? {
        // Tentative 1 — URI MediaStore content:// (Android 10+ safe)
        if (song.mediaStoreUri.isNotBlank()) {
            extractBitmapFromUri(Uri.parse(song.mediaStoreUri))?.let { return it }
        }
        // Tentative 2 — chemin absolu (Android ≤ 9 / fichiers SAF)
        if (song.filePath.isNotBlank()) {
            extractBitmapFromPath(song.filePath)?.let { return it }
        }
        return null
    }

    private fun extractBitmapFromUri(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)   // ContentResolver — Android 10+ safe
            val bytes = retriever.embeddedPicture ?: return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            Timber.v(e, "Artwork URI failed: $uri")
            null
        } finally {
            retriever.release()
        }
    }

    private fun extractBitmapFromPath(filePath: String): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(filePath)
            val bytes = retriever.embeddedPicture ?: return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            Timber.v(e, "Artwork path failed: $filePath")
            null
        } finally {
            retriever.release()
        }
    }

    private fun scaleBitmap(bitmap: Bitmap): Bitmap {
        val w = bitmap.width; val h = bitmap.height
        if (w <= MAX_SIZE_PX && h <= MAX_SIZE_PX) return bitmap
        val scale = MAX_SIZE_PX.toFloat() / maxOf(w, h)
        return Bitmap.createScaledBitmap(
            bitmap,
            (w * scale).toInt().coerceAtLeast(1),
            (h * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    // ── Utilitaires ───────────────────────────────────────────────────────────

    fun evictCache(songId: Long) { File(cacheDir, "$songId.jpg").delete() }

    fun clearCache() {
        cacheDir.listFiles()?.forEach { it.delete() }
        hdCacheDir.listFiles()?.forEach { it.delete() }
    }

    fun getCacheSizeBytes(): Long = cacheDir.listFiles()?.sumOf { it.length() } ?: 0L
}