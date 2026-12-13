package com.fostiva.app.ui.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.fostiva.app.data.model.Song

/**
 * Horizontal carousel of [Song] items marked as favourite.
 *
 * Each card shows:
 *  - Square artwork (80×80dp)
 *  - Song title (truncated)
 *  - Artist name (truncated)
 *
 * Tapping a card triggers immediate playback via [onPlaySong].
 *
 * Hidden entirely if [favourites] is empty.
 *
 * @param favourites  Favourite songs from [BrowseViewModel].
 * @param onPlaySong  Start playback by song ID.
 *
 * FIX : `Modifier.padding(horizontal = 20.dp, bottom = 10.dp)` est invalide —
 *       `bottom` n'existe pas dans la surcharge `padding(horizontal, vertical)`.
 *       Remplacé par `padding(start = 20.dp, end = 20.dp, bottom = 10.dp)`
 *       qui utilise la surcharge à paramètres individuels où `bottom` est valide.
 */
@Composable
fun FavoritesSection(
    favourites: List<Song>,
    onPlaySong: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (favourites.isEmpty()) return

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "Favoris",
            style = MaterialTheme.typography.titleLarge,
            // FIX : padding(horizontal, bottom) n'existe pas →
            //       surcharge à paramètres individuels (start, end, bottom)
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(favourites, key = { it.id }) { song ->
                FavoriteCard(
                    song = song,
                    onClick = { onPlaySong(song.id) },
                )
            }
        }
    }
}

// ─── Favorite card ────────────────────────────────────────────────────────────

@Composable
private fun FavoriteCard(song: Song, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(88.dp)
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(song.artworkPath)
                .crossfade(true)
                .build(),
            contentDescription = song.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(80.dp)
                .clip(RoundedCornerShape(10.dp)),
        )
        Text(
            text = song.title,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 5.dp),
        )
        Text(
            text = song.artist,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}