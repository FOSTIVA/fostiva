package com.fostiva.app.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.stats.catalog.PatchTile
import com.fostiva.app.dj.stats.catalog.StatNarrative
import com.fostiva.app.dj.stats.catalog.StatNarrator
import com.fostiva.app.dj.stats.catalog.StoryPalettes

/** Rayon des cadres du patchwork (le plein écran part de ce rayon et le ramène à 0). */
val PATCH_TILE_CORNER = 22.dp

/**
 * Fostiva — Page Statistiques : un cadre du patchwork. Fond animé (mêmes spots / rubans que la
 * Story), icône liée à la stat, graphe simple OU pochette de morceau, titre + courte phrase
 * d'histoire. La mise en page s'adapte à la taille réelle du cadre (proportions de l'écran) :
 * un petit cadre garde l'essentiel, un grand cadre respire.
 * Un clic ouvre le cadre en plein écran (voir ExpandedStatOverlay).
 */
@Composable
fun PatchTileView(
    tile: PatchTile,
    clock: PatchworkClock,
    onClick: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val content = tile.card.content
    val narrateContext = LocalContext.current
    val narrative = remember(content, narrateContext) { StatNarrator.narrate(narrateContext, content) }
    val accent = remember(tile.seed) { StoryPalettes.paletteFor(tile.seed).primary }
    // Position mémorisée hors état Compose : elle n'est lue qu'au clic, jamais pendant la composition.
    val boundsHolder = remember { arrayOf(Rect.Zero) }

    Box(
        modifier = modifier
            .onGloballyPositioned { boundsHolder[0] = it.boundsInWindow() }
            .clip(RoundedCornerShape(PATCH_TILE_CORNER))
            .clickable { onClick(boundsHolder[0]) },
    ) {
        PatchworkBackground(seed = tile.seed, clock = clock, modifier = Modifier.fillMaxSize())
        PatchTileContent(tile = tile, narrative = narrative, accent = accent)
    }
}

@Composable
private fun PatchTileContent(tile: PatchTile, narrative: StatNarrative, accent: Color) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        val small = w < 150.dp || h < 160.dp
        val large = w > 240.dp && h > 220.dp
        val pad = if (small) 12.dp else 16.dp
        val titleSize = when { large -> 26.sp; small -> 15.sp; else -> 19.sp }
        val bodySize = when { large -> 14.sp; small -> 11.sp; else -> 12.sp }
        val titleLines = if (large) 3 else 2
        val chart = tile.chart
        val cover = tile.cover
        val bodyLines = when {
            large -> 4
            small && chart != null -> 1
            small -> 2
            else -> 3
        }
        // Petit cadre à graphe : on libère la place du graphe en renonçant à la pastille d'icône
        // (l'icône réapparaît en plein écran).
        val showIconRow = !(small && chart != null)

        Column(modifier = Modifier.fillMaxSize().padding(pad)) {
            if (showIconRow) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    IconBadge(icon = iconFor(tile.card.content), size = if (small) 28.dp else 36.dp)
                    Spacer(modifier = Modifier.weight(1f))
                    if (cover != null && chart == null) {
                        val side = minOf(w * 0.44f, h * 0.36f).coerceIn(44.dp, 150.dp)
                        StatCover(song = cover, accent = accent, modifier = Modifier.size(side), corner = 14.dp)
                    }
                }
            }

            if (chart != null) {
                BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp)) {
                    if (maxHeight >= minChartHeightDp(chart).dp) {
                        StatChartView(chart = chart, compact = !large, modifier = Modifier.fillMaxSize())
                    }
                }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }

            Text(
                text = narrative.title,
                style = MaterialTheme.typography.titleLarge,
                fontSize = titleSize,
                lineHeight = titleSize * 1.12f,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                maxLines = titleLines,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = narrative.body,
                modifier = Modifier.padding(top = 3.dp),
                fontSize = bodySize,
                lineHeight = bodySize * 1.25f,
                color = Color.White.copy(alpha = 0.88f),
                maxLines = bodyLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Pastille ronde translucide + icône blanche : la « marque » de chaque statistique. */
@Composable
internal fun IconBadge(icon: ImageVector, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(size).background(Color.White.copy(alpha = 0.22f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.58f))
    }
}

/**
 * Pochette d'un morceau de l'utilisateur (même cache Coil que la Story). Un morceau sans
 * pochette garde une vignette de morceau — jamais de trou dans le patchwork.
 */
@Composable
internal fun StatCover(
    song: Song,
    accent: Color,
    modifier: Modifier = Modifier,
    corner: Dp = 14.dp,
    /** true pour les GRANDES pochettes (plein écran, Story, partage) : version haute résolution (voir HighResArtwork). */
    highRes: Boolean = false,
) {
    val shape = RoundedCornerShape(corner)
    val context = LocalContext.current
    val framed = modifier.clip(shape).border(1.dp, Color.White.copy(alpha = 0.25f), shape)
    // Cache standard tout de suite, puis la version haute résolution dès qu'elle est prête.
    val path = if (highRes) rememberHighResArtworkPath(song).value else song.artworkPath
    // Clés de cache DISTINCTES : sinon Coil resservirait la version 512 px à la place de la HD.
    val cacheKey = if (highRes) "artwork_hd_${song.id}" else "artwork_${song.id}"
    if (path != null) {
        SubcomposeAsyncImage(
            model = ImageRequest.Builder(context)
                .data(path)
                .memoryCacheKey(cacheKey + if (path == song.artworkPath) "" else "_ready")
                .diskCacheKey(cacheKey + if (path == song.artworkPath) "" else "_ready")
                .crossfade(true)
                .build(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = framed,
            error = { CoverPlaceholder(accent) },
            loading = { CoverPlaceholder(accent) },
        )
    } else {
        Box(modifier = framed) { CoverPlaceholder(accent) }
    }
}

@Composable
private fun CoverPlaceholder(accent: Color) {
    Box(
        modifier = Modifier.fillMaxSize().background(accent.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.fillMaxSize(0.5f),
        )
    }
}