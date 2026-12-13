package com.fostiva.app.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.dj.stats.catalog.StatCardCategory
import com.fostiva.app.dj.stats.catalog.StatCardContent
import com.fostiva.app.dj.stats.catalog.StatNarrator
import com.fostiva.app.ui.theme.StatAccentContrasts
import com.fostiva.app.ui.theme.StatAccentDiscovery
import com.fostiva.app.ui.theme.StatAccentHabits
import com.fostiva.app.ui.theme.StatAccentIdentity
import com.fostiva.app.ui.theme.StatAccentLibrary
import com.fostiva.app.ui.theme.StatAccentRecords

/**
 * Fostiva — Page Statistiques : couleur d'accent par catégorie. Les valeurs sont centralisées dans
 * ui/theme/ColorPalettes.kt (StatAccent*) : marque (identité), bleu (habitudes), or (records),
 * pourpre (découverte), turquoise (contrastes), gris rosé (bibliothèque).
 */
private fun accentColorFor(category: StatCardCategory): Color = when (category) {
    StatCardCategory.IDENTITE -> StatAccentIdentity
    StatCardCategory.HABITUDES -> StatAccentHabits
    StatCardCategory.RECORDS -> StatAccentRecords
    StatCardCategory.DECOUVERTE -> StatAccentDiscovery
    StatCardCategory.CONTRASTES -> StatAccentContrasts
    StatCardCategory.BIBLIOTHEQUE -> StatAccentLibrary
}

/** Icône « en lien » avec la statistique — aussi utilisée par le patchwork du Dashboard (voir PatchworkTile). */
internal fun iconFor(content: StatCardContent): ImageVector = when (content) {
    is StatCardContent.CoverageIntro -> Icons.Filled.History
    is StatCardContent.TotalListening -> Icons.Filled.Schedule
    is StatCardContent.TopArtist -> Icons.Filled.TrendingUp
    is StatCardContent.TopSongByPlays -> Icons.Filled.Album
    is StatCardContent.TopSongByMinutes -> Icons.Filled.Album
    is StatCardContent.TopGenre -> Icons.Filled.Album
    is StatCardContent.Diversity -> Icons.Filled.Explore
    is StatCardContent.ListeningHabits -> Icons.Filled.TrendingUp
    is StatCardContent.HourHabits -> Icons.Filled.Bedtime
    is StatCardContent.MostReplayed -> Icons.Filled.Repeat
    is StatCardContent.LongestSession -> Icons.Filled.Schedule
    is StatCardContent.Discovery -> Icons.Filled.AutoAwesome
    is StatCardContent.Comeback -> Icons.Filled.History
    is StatCardContent.DormantLibrary -> Icons.Filled.Bedtime
    is StatCardContent.ContrastArtist -> Icons.Filled.CompareArrows
    is StatCardContent.ContrastGenre -> Icons.Filled.CompareArrows
    is StatCardContent.FavoritesUsage -> Icons.Filled.Favorite
}

/** Morceau associé à une carte, s'il y en a un (pour la pochette) — voir aussi StatsViewModel.songFor. */
private fun artworkPathFor(content: StatCardContent): Pair<Long, String?>? = when (content) {
    is StatCardContent.TopSongByPlays -> content.song.song.id to content.song.song.artworkPath
    is StatCardContent.TopSongByMinutes -> content.song.song.id to content.song.song.artworkPath
    is StatCardContent.MostReplayed -> content.song.song.id to content.song.song.artworkPath
    is StatCardContent.Discovery -> content.highlight.song.id to content.highlight.song.artworkPath
    else -> null
}

/**
 * Carte pleine page pour la Story (voir StoryPager) — fond animé "spots
 * lumineux" (voir DynamicStoryBackground), palette différente par carte via
 * [paletteSeed] (index de la carte dans la séquence), pochette optionnelle,
 * texte centré.
 */
@Composable
fun StoryStatCard(
    content: StatCardContent,
    paletteSeed: Int,
    modifier: Modifier = Modifier,
    /** Morceau dont la pochette illustre la carte (voir StatsViewModel.assignStoryArtwork) — jamais deux cartes avec la même. */
    artworkSong: Song? = null,
) {
    val narrateContext = LocalContext.current
    val narrative = remember(content, narrateContext) { StatNarrator.narrate(narrateContext, content) }
    val palette = remember(paletteSeed) { com.fostiva.app.dj.stats.catalog.StoryPalettes.paletteFor(paletteSeed) }
    // true quand la pochette est celle du morceau de la carte elle-même (ex. « morceau n°1 ») : inutile
    // de répéter son titre en légende. Sinon la légende « titre · artiste » dit d'où vient la pochette.
    val coverIsOwn = artworkPathFor(content) != null

    Box(modifier = modifier.fillMaxSize()) {
        DynamicStoryBackground(seed = paletteSeed, modifier = Modifier.fillMaxSize())
        // MÊME composition que le plein écran du Dashboard (voir StatFullCardContent) : mise en page,
        // marges et zone du logo identiques — l'image partagée a donc le même aspect dans les deux modes.
        // La Story n'affiche pas de graphe (chart = null) : elle garde toujours sa pochette de morceau.
        StatFullCardContent(
            content = content,
            narrative = narrative,
            accent = palette.primary,
            chart = null,
            cover = artworkSong,
            coverIsOwn = coverIsOwn,
        )
    }
}

/** Carte compacte pour le Dashboard (voir DashboardFeed) — liste défilable, chrome minimal. */
@Composable
fun DashboardStatCard(content: StatCardContent, onShare: () -> Unit, modifier: Modifier = Modifier) {
    val narrative = StatNarrator.narrate(LocalContext.current, content)
    val accent = accentColorFor(content.category)

    androidx.compose.material3.Card(
        modifier = modifier.fillMaxWidth(),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        androidx.compose.foundation.layout.Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(imageVector = iconFor(content), contentDescription = null, tint = accent)
            }
            androidx.compose.foundation.layout.Spacer(Modifier.size(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = narrative.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = narrative.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
            androidx.compose.material3.IconButton(onClick = onShare) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = stringResource(R.string.action_share),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Vignette de repli quand le morceau n'a pas de pochette : aplat d'accent + note de musique. */
@Composable
private fun NoArtworkBox(accent: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(accent.copy(alpha = 0.4f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.size(56.dp),
        )
    }
}

@Composable
private fun FallbackArtworkBox(accent: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(accent.copy(alpha = 0.4f)),
    )
}