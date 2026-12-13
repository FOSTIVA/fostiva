package com.fostiva.app.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.fostiva.app.data.model.Song
import com.fostiva.app.util.ArtworkFallbackGenerator
import dagger.hilt.android.qualifiers.ApplicationContext
import org.jaudiotagger.audio.AudioFileIO
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Scanner : Extracteur d'artwork
 *
 * BUG #5 FIX — extractFromTag utilisait filePath brut : (voir historique)
 *
 * FIX v2 (2026-07-22) — CACHE INDEXÉ PAR ID → PAR CHEMIN DE FICHIER :
 *   AVANT : les fichiers de cache étaient nommés "artwork-{songId}.png".
 *   Problème : song.id est un ID auto-incrémenté MUTABLE — si la base est
 *   un jour recréée (migration destructive, réinstallation, reset) et que
 *   le rescan réattribue les ID dans un ordre différent, le cache existant
 *   sur disque (jamais invalidé automatiquement) se retrouve associé à la
 *   MAUVAISE chanson. Symptôme observé : pochettes décalées d'une position,
 *   voire complètement mélangées pour certaines lettres/groupes.
 *
 *   APRÈS : cache nommé par un hash stable du CHEMIN DE FICHIER
 *   (song.filePath) — indépendant de la base de données. Un même fichier
 *   audio a toujours le même nom de cache, peu importe combien de fois la
 *   base est reconstruite. Voir [stableCacheKey].
 */
@Singleton
class ArtworkExtractor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fallbackGenerator: ArtworkFallbackGenerator,
) {
    companion object {
        private const val TARGET_SIZE       = 512
        private const val CACHE_KEY_PREFIX  = "artwork"
        private const val ARTWORK_CACHE_DIR = "fostiva_artwork"
    }

    data class ArtworkResult(
        val cacheFile: File?,
        val source: Source,
    ) {
        enum class Source { EMBEDDED_TAG, FALLBACK_GENERATED, NONE }
    }

    // ── API appelée par ScanDiffEngine ───────────────────────────────────────

    /**
     * Extrait et met en cache l'artwork d'une piste.
     * Retourne le chemin absolu du fichier cache, ou null.
     */
    fun extractAndCache(song: Song, hasEmbedded: Boolean = true): String? {
        val result = extractOrGenerate(song, hasEmbedded)
        return result.cacheFile?.absolutePath
    }

    fun extractAndCache(song: Song): String? = extractAndCache(song, hasEmbedded = true)

    // ── API complète ──────────────────────────────────────────────────────────

    fun extractOrGenerate(song: Song, hasEmbedded: Boolean): ArtworkResult {
        val cacheFile = cacheFileFor(song.filePath)
        if (cacheFile.exists()) {
            return ArtworkResult(cacheFile, ArtworkResult.Source.EMBEDDED_TAG)
        }

        if (hasEmbedded) {
            // BUG #5 FIX : essai JAudioTagger d'abord, puis fallback MediaMetadataRetriever
            val extracted = extractFromTag(song) ?: extractFromMediaStoreUri(song)
            if (extracted != null) {
                Timber.v("Artwork extrait : '${song.title}'")
                return ArtworkResult(extracted, ArtworkResult.Source.EMBEDDED_TAG)
            }
        }

        val fallback = generateFallback(song)
        return if (fallback != null) {
            Timber.d("Artwork fallback : '${song.title}'")
            ArtworkResult(fallback, ArtworkResult.Source.FALLBACK_GENERATED)
        } else {
            ArtworkResult(null, ArtworkResult.Source.NONE)
        }
    }

    /** @param filePath Chemin du fichier audio (PAS le songId — voir en-tête de classe). */
    fun evict(filePath: String) {
        cacheFileFor(filePath).takeIf { it.exists() }?.delete()
    }

    // ── Extraction JAudioTagger (Android ≤ 9 / fichiers directement accessibles)

    /**
     * Tente d'extraire l'artwork via JAudioTagger (accès direct au fichier).
     * Fonctionne sur Android ≤ 9. Sur Android 10+, peut lever une exception
     * si le fichier n'est pas accessible via chemin absolu.
     */
    private fun extractFromTag(song: Song): File? {
        return try {
            val tag = AudioFileIO.read(File(song.filePath)).tag ?: return null
            val artworkData = tag.artworkList?.firstOrNull()?.binaryData ?: return null
            val bitmap = BitmapFactory.decodeByteArray(artworkData, 0, artworkData.size)
                ?: return null
            saveBitmapToCache(scaleBitmap(bitmap), song.filePath)
        } catch (e: Exception) {
            Timber.v(e, "JAudioTagger échoué (Android 10+ probable) : ${song.filePath}")
            null
        }
    }

    /**
     * BUG #5 FIX — Extraction via MediaMetadataRetriever + content:// URI.
     *
     * Utilisé comme fallback quand JAudioTagger échoue (Android 10+).
     * MediaMetadataRetriever.setDataSource(context, uri) fonctionne avec
     * la permission READ_MEDIA_AUDIO sans nécessiter d'accès direct au fichier.
     */
    private fun extractFromMediaStoreUri(song: Song): File? {
        if (song.mediaStoreUri.isBlank()) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(song.mediaStoreUri))
            val bytes = retriever.embeddedPicture ?: return null
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            saveBitmapToCache(scaleBitmap(bitmap), song.filePath)
        } catch (e: Exception) {
            Timber.v(e, "MediaMetadataRetriever échoué pour URI : ${song.mediaStoreUri}")
            null
        } finally {
            retriever.release()
        }
    }

    // ── Fallback gradient ─────────────────────────────────────────────────────

    private fun generateFallback(song: Song): File? {
        return try {
            val bitmap = fallbackGenerator.generate(song)
            saveBitmapToCache(bitmap, song.filePath)
        } catch (e: Exception) {
            Timber.w(e, "Génération fallback échouée : ${song.id}")
            null
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun scaleBitmap(bitmap: Bitmap): Bitmap {
        if (bitmap.width == TARGET_SIZE && bitmap.height == TARGET_SIZE) return bitmap
        val scaled = Bitmap.createScaledBitmap(bitmap, TARGET_SIZE, TARGET_SIZE, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private fun saveBitmapToCache(bitmap: Bitmap, filePath: String): File? {
        return try {
            val dir  = File(context.cacheDir, ARTWORK_CACHE_DIR).also { it.mkdirs() }
            val file = cacheFileFor(filePath, dir)
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            file
        } catch (e: Exception) {
            Timber.e(e, "Sauvegarde cache échouée : $filePath")
            null
        }
    }

    /**
     * Clé de cache stable dérivée du chemin de fichier (MD5 tronqué, 16
     * caractères hex — largement suffisant pour éviter les collisions sur
     * une bibliothèque locale, très en dessous du seuil d'anniversaire
     * problématique). Indépendante de la base de données — voir en-tête
     * de classe pour le pourquoi.
     */
    private fun stableCacheKey(filePath: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(filePath.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    private fun cacheFileFor(filePath: String): File =
        File(File(context.cacheDir, ARTWORK_CACHE_DIR), "$CACHE_KEY_PREFIX-${stableCacheKey(filePath)}.png")

    private fun cacheFileFor(filePath: String, dir: File): File =
        File(dir, "$CACHE_KEY_PREFIX-${stableCacheKey(filePath)}.png")
}