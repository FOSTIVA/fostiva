package com.fostiva.app.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.min

/**
 * Fostiva — Recadrage carré centré des pochettes, utilisé pour les avatars d'artiste
 * ([com.fostiva.app.ui.audio.ArtistsTab] et la page de l'artiste).
 *
 * ════════════════════════════════════════════════════════════════════
 * REMPLACE `FaceAwareArtwork` (détection de visage ML Kit) — supprimé
 * ════════════════════════════════════════════════════════════════════
 * ML Kit est un composant Google qui peut contacter les serveurs de Google et lui envoyer des métriques
 * d'usage : incompatible avec l'engagement « aucune donnée ne sort de l'appareil » (voir la politique de
 * confidentialité). Les avatars utilisent donc un recadrage carré classique, centré sur le MILIEU de l'image,
 * exactement comme le fait [androidx.compose.ui.layout.ContentScale.Crop] : aucune dépendance, aucun réseau.
 *
 * Le décodage reste sous-échantillonné (≈ [maxDecodeSize] px) pour garder la liste des artistes légère.
 */
object CenteredArtwork {

    /**
     * Décode [path] et retourne un [Bitmap] carré centré, ou `null` si le fichier est illisible ou introuvable
     * (l'appelant retombe alors sur l'avatar lettre). Bloquant : à appeler depuis `Dispatchers.IO`.
     * [onFailure] reçoit la raison (en français, pour les logs) quand le résultat est `null`.
     */
    fun loadCenteredSquare(path: String, maxDecodeSize: Int = 512, onFailure: (String) -> Unit = {}): Bitmap? {
        val source = decodeSampled(path, maxDecodeSize)
        if (source == null) { onFailure("décodage impossible (fichier illisible ou introuvable)"); return null }

        val squareSize = min(source.width, source.height)
        if (squareSize <= 0) { onFailure("image vide"); return null }

        val left = (source.width - squareSize) / 2
        val top = (source.height - squareSize) / 2
        return runCatching { Bitmap.createBitmap(source, left, top, squareSize, squareSize) }
            .onFailure { onFailure("recadrage impossible : ${it.javaClass.simpleName} ${it.message}") }
            .getOrNull()
    }

    /** Décodage sous-échantillonné classique (évite de charger l'image pleine résolution). */
    private fun decodeSampled(path: String, maxSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / (sampleSize * 2) >= maxSize &&
            bounds.outHeight / (sampleSize * 2) >= maxSize
        ) {
            sampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return runCatching { BitmapFactory.decodeFile(path, decodeOptions) }.getOrNull()
    }
}