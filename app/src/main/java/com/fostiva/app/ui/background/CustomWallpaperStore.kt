package com.fostiva.app.ui.background

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Stockage du fond d'écran personnalisé.
 *
 * L'image choisie par l'utilisateur (sélecteur de photos Android, aucune autorisation requise) est COPIÉE
 * dans le stockage privé de l'app, réduite (côté max [MAX_EDGE_PX]) et recompressée en JPEG : le fond reste
 * disponible même si la photo d'origine est supprimée, et l'app (et le widget) restent légers.
 * Un seul fichier est conservé ; son chemin est mémorisé dans les préférences (UserPreferences.wallpaperPath).
 */
@Singleton
class CustomWallpaperStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: BackgroundLog,
) {
    private val dir: File get() = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    /** Importe [source] ; retourne le chemin du fichier créé, ou null en cas d'échec (déjà journalisé). */
    suspend fun import(source: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                log.w(TAG, "image illisible (dimensions inconnues) : $source")
                return@withContext null
            }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE_PX) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = context.contentResolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, opts) }
            if (decoded == null) {
                log.w(TAG, "décodage impossible : $source")
                return@withContext null
            }
            val rotation = context.contentResolver.openInputStream(source)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
            val upright = if (rotation != 0f) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, Matrix().apply { postRotate(rotation) }, true)
                    .also { if (it !== decoded) decoded.recycle() }
            } else decoded

            val target = File(dir, "wallpaper_${System.currentTimeMillis()}.jpg")
            target.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
            log.i(TAG, "fond importé : ${upright.width}×${upright.height}px (échantillonnage 1/$sample, rotation ${rotation.toInt()}°) → ${target.name} (${target.length() / 1024} Ko)")
            upright.recycle()
            cleanup(keep = target.absolutePath)
            target.absolutePath
        } catch (e: Exception) {
            log.e(TAG, "import du fond personnalisé impossible : $source", e)
            null
        }
    }

    /** Supprime tous les fichiers de fond (sauf [keep]). */
    fun cleanup(keep: String? = null) {
        dir.listFiles()?.forEach { f ->
            if (f.absolutePath != keep && f.delete()) log.i(TAG, "ancien fond supprimé : ${f.name}")
        }
    }

    private companion object {
        const val TAG = "Fond perso"
        const val DIR_NAME = "wallpaper"
        const val MAX_EDGE_PX = 1600
        const val JPEG_QUALITY = 88
    }
}