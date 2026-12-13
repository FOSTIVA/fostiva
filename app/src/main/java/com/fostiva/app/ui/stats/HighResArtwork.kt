package com.fostiva.app.ui.stats

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import com.fostiva.app.data.model.Song

/**
 * Fostiva — Pochettes en HAUTE RÉSOLUTION pour les grandes cartes (plein écran du Dashboard, Story, et
 * donc image partagée).
 *
 * Le cache d'artwork de l'application est volontairement léger (≤ 512 px, JPEG q90 — voir
 * ArtworkExtractor) : parfait pour les listes, mais une pochette affichée à ~700 px de large en grande
 * carte y est agrandie et floue, et l'image partagée aussi. Les grandes cartes demandent donc une version
 * haute résolution, extraite à la demande du fichier audio et mise en cache à part.
 *
 * Fourni par StatsScreen (qui a accès au ViewModel) ; absent = on garde la pochette du cache standard.
 */
val LocalHighResArtwork = staticCompositionLocalOf<(suspend (Song) -> String?)?> { null }

/**
 * Chemin de la meilleure pochette disponible pour [song] : celle du cache standard tout de suite, puis la
 * version haute résolution dès qu'elle est prête (l'image se précise sans clignoter — voir StatCover).
 */
@Composable
fun rememberHighResArtworkPath(song: Song): State<String?> {
    val loader = LocalHighResArtwork.current
    return produceState(initialValue = song.artworkPath, song.id, loader) {
        if (loader != null) {
            val highRes = runCatching { loader(song) }.getOrNull()
            if (highRes != null) value = highRes
        }
    }
}