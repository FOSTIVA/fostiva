package com.fostiva.app.ui.audio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.fostiva.app.ui.theme.ArtworkFallbackPalettes
import com.fostiva.app.util.rememberArtworkReloadGeneration

/**
 * Fostiva — Visuels des ARTISTES et des ALBUMS sans pochette, et pochette d'album « disque ».
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * Même logique que la pastille d'une chanson sans pochette (fond coloré + icône blanche centrée), en remplaçant la
 * note de musique par :
 *  - une SILHOUETTE de personne (buste) pour un artiste → [PersonFallbackAvatar] (rond) ;
 *  - un DISQUE pour un album → [AlbumArtwork] (carré arrondi, ou donut dans l'historique de recherche).
 * La couleur est choisie « au hasard » mais STABLE : dérivée d'un hash du nom, dans les palettes de secours
 * existantes ([ArtworkFallbackPalettes], celles des pochettes générées) — un artiste ou un album garde sa couleur.
 *
 * Aucune ressource ajoutée : icônes Material déjà embarquées, forme dessinée en code.
 */

// ─── Couleur de secours stable ────────────────────────────────────────────────

/** Dégradé de secours (palette existante) dérivé d'une clé : même clé → même couleur, toujours. */
private fun fallbackBrush(key: String): Brush {
    val (start, end) = ArtworkFallbackPalettes[key.hashCode().and(0x7FFFFFFF) % ArtworkFallbackPalettes.size]
    return Brush.linearGradient(listOf(start, end))
}

// ─── Forme donut ──────────────────────────────────────────────────────────────

/**
 * Disque percé en son centre (comme un CD). [holeFraction] = diamètre du trou / diamètre du disque.
 * Le trou est TRANSPARENT : le fond de la liste y apparaît.
 */
class DonutShape(private val holeFraction: Float = 0.24f) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            addOval(Rect(0f, 0f, size.width, size.height))
            val r = size.minDimension * holeFraction / 2f
            addOval(Rect(Offset(size.width / 2f - r, size.height / 2f - r), Size(r * 2f, r * 2f)))
        }
        return Outline.Generic(path)
    }
}

// ─── Artiste sans pochette : silhouette de personne ───────────────────────────

/**
 * Avatar rond d'un artiste SANS pochette : buste de personne blanc sur dégradé de couleur stable.
 * (Remplace l'ancienne première lettre du nom.)
 */
@Composable
fun PersonFallbackAvatar(name: String, size: Dp) {
    val brush = remember(name) { fallbackBrush(name) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(brush),
    ) {
        Icon(
            imageVector = Icons.Rounded.Person,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.9f),
            modifier = Modifier.size(size * 0.62f),
        )
    }
}

// ─── Album : pochette, sinon disque ───────────────────────────────────────────

/**
 * Pochette d'un album.
 *  - [donut] = false : carré aux coins arrondis ([cornerRadius]) — grille Albums, en-tête de la page Album ;
 *  - [donut] = true  : disque percé — historique de recherche.
 * Sans pochette (ou pochette illisible, ou pendant le chargement) : dégradé de couleur stable + icône DISQUE centrée
 * (carré), ou disque percé orné de deux sillons fins (donut : l'icône serait cachée par le trou).
 *
 * La taille se règle par [modifier] (le composant remplit l'espace reçu). La requête d'image est refaite quand
 * l'utilisateur tire la page Audio vers le bas (génération [rememberArtworkReloadGeneration]).
 */
@Composable
fun AlbumArtwork(
    albumName: String,
    artistName: String,
    artworkPath: String?,
    modifier: Modifier = Modifier,
    donut: Boolean = false,
    cornerRadius: Dp = 12.dp,
) {
    val shape: Shape = if (donut) DonutShape() else RoundedCornerShape(cornerRadius)
    val reloadGen = rememberArtworkReloadGeneration()
    val context = LocalContext.current
    val brush = remember(albumName, artistName) { fallbackBrush("$albumName|$artistName") }

    Box(modifier = modifier.clip(shape), contentAlignment = Alignment.Center) {
        val fallback: @Composable () -> Unit = { AlbumFallback(brush = brush, donut = donut) }
        if (artworkPath.isNullOrBlank()) {
            fallback()
        } else {
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(context)
                    .data(artworkPath)
                    .setParameter("reload", reloadGen)
                    .crossfade(true)
                    .build(),
                contentDescription = albumName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { fallback() },
                error = { fallback() },
            )
        }
    }
}

@Composable
private fun AlbumFallback(brush: Brush, donut: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(brush),
        contentAlignment = Alignment.Center,
    ) {
        if (donut) {
            // Deux sillons fins autour du trou : le disque se lit comme un disque même sans icône.
            Canvas(modifier = Modifier.fillMaxSize()) {
                val radius = size.minDimension / 2f
                val groove = Stroke(width = radius * 0.035f)
                drawCircle(color = Color.White.copy(alpha = 0.22f), radius = radius * 0.62f, style = groove)
                drawCircle(color = Color.White.copy(alpha = 0.14f), radius = radius * 0.82f, style = groove)
            }
        } else {
            Icon(
                imageVector = Icons.Rounded.Album,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.fillMaxSize(0.45f),
            )
        }
    }
}