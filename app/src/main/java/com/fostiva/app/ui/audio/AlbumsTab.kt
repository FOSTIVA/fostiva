package com.fostiva.app.ui.audio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.data.model.Song
import com.fostiva.app.util.AlbumEntry
import com.fostiva.app.util.Listing

/**
 * Onglet Albums — grille 2 colonnes groupée par album.
 *
 * Chaque carte affiche :
 *  - La pochette de l'album (carrée, coins arrondis)
 *  - Le titre de l'album
 *  - L'artiste et le nombre de pistes
 *  - Un bouton lecture rapide (premier titre de l'album)
 *  - Un indicateur visuel quand l'album est en cours de lecture
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU — ACTIONS GÉNÉRALISÉES SUR UN ALBUM
 * ════════════════════════════════════════════════════════════════════
 * Un ⋮ à droite du titre de chaque carte, et l'appui prolongé sur la carte, ouvrent
 * [GroupMenuHost] (même affichage que le ⋮ d'une chanson) pour toutes les pistes de
 * l'album.
 *
 * ════════════════════════════════════════════════════════════════════
 * CHANGEMENTS (historique de recherche + pochette sans image)
 * ════════════════════════════════════════════════════════════════════
 * - ALBUM SANS POCHETTE : la carte n'est plus un carré vide ; elle affiche un DISQUE blanc centré sur un dégradé de
 *   couleur stable dérivé de l'album ([AlbumArtwork], EntityArtwork.kt) — comme une chanson sans pochette, avec un
 *   disque à la place de la note.
 * - Le menu d'actions d'un album porte sa cible de recherche ([SearchTarget.Album]) : « Ajouter à la file de
 *   lecture » depuis une recherche compte comme une recherche réussie.
 *
 * ════════════════════════════════════════════════════════════════════
 * CHANGEMENTS (voir discussion — tri + recherche par sous-page)
 * ════════════════════════════════════════════════════════════════════
 * - Reçoit un [Listing] d'[AlbumEntry] DÉJÀ regroupé, filtré et trié par [AudioLibraryIndex]
 *   (hors thread principal) : plus de regroupement ni de filtre dans le composable.
 * - La recherche d'une sous-page Albums ne porte QUE sur le nom de l'album (plus sur l'artiste) ; le
 *   nombre de pistes affiché est celui de l'album entier, donc une carte s'affiche comme sans recherche.
 * - Tri alphabétique (croissant / décroissant), récence ou durée totale : voir [AudioSortSheet].
 * - [gridState] fourni par [AudioScreen] (position mémorisée pour le retour) ; [scrollKey] : la grille
 *   remonte en haut quand la requête ou le tri change.
 *
 * @param listing            Albums à afficher (déjà filtrés / triés).
 * @param currentSong        Chanson en cours de lecture (pour mise en évidence).
 * @param favouriteIds       Favoris (pour "Ajouter/Retirer des favoris" du menu de groupe).
 * @param actions            Actions file / playlist / favori / partage (1..n chansons).
 * @param onAlbumClick       Navigation vers le détail de l'album.
 * @param onPlayFirst        Lance la lecture du premier titre de l'album.
 */
@Composable
fun AlbumsTab(
    listing: Listing<AlbumEntry>,
    favouriteIds: Set<Long>,
    actions: SongActions,
    currentSong: Song? = null,
    onAlbumClick: (albumName: String, artistName: String, artworkUri: String?) -> Unit,
    onPlayFirst: (Song) -> Unit = {},
    modifier: Modifier = Modifier,
    gridState: LazyGridState = rememberLazyGridState(),
    scrollKey: Any? = null,
) {
    val albums = listing.items
    val log = LocalUiLog.current
    val resources = LocalContext.current.resources

    ScrollToTopOnChange(scrollKey, listing) { gridState.scrollToItem(0) }

    // NOUVEAU — menu d'actions de groupe (⋮ ou appui prolongé sur un album)
    var groupRequest by remember { mutableStateOf<GroupRequest?>(null) }
    fun openAlbumMenu(album: AlbumEntry, origin: String) {
        log("Albums", "$origin sur l'album « ${album.name} » (${album.artist}, ${album.songs.size} pistes) → menu d'actions")
        groupRequest = GroupRequest(
            title = album.name,
            songs = album.songs,
            searchTarget = SearchTarget.Album(album.name, album.artist),
            subtitle = resources.getString(R.string.audio_artist_summary, album.artist, resources.getQuantityString(R.plurals.count_tracks, album.songs.size, album.songs.size)),
        )
    }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize(),
    ) {
        items(albums, key = { "${it.name}|${it.artist}" }) { album ->
            AlbumCard(
                album = album.name,
                artist = album.artist,
                artworkUri = album.artworkUri,
                trackCount = album.trackCount,
                isPlayingAlbum = currentSong?.album == album.name &&
                        currentSong.artist == album.artist,
                onClick = { onAlbumClick(album.name, album.artist, album.artworkUri) },
                onPlayFirst = { onPlayFirst(album.firstSong) },
                onMore = { openAlbumMenu(album, "⋮") },
                onLongPress = { openAlbumMenu(album, "appui prolongé") },
            )
        }
    }

    GroupMenuHost(
        request = groupRequest,
        actions = actions,
        favouriteIds = favouriteIds,
        onClose = { groupRequest = null },
    )
}

// ─── Album card ───────────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumCard(
    album: String,
    artist: String,
    artworkUri: String?,
    trackCount: Int,
    isPlayingAlbum: Boolean,
    onClick: () -> Unit,
    onPlayFirst: () -> Unit,
    onMore: () -> Unit,
    onLongPress: () -> Unit,
) {
    val playingColor = MaterialTheme.colorScheme.primaryContainer
    val defaultColor = MaterialTheme.colorScheme.surface
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                },
            ),
    ) {
        // Pochette
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.BottomEnd,
        ) {
            Surface(
                color = if (isPlayingAlbum) playingColor else defaultColor,
                modifier = Modifier.fillMaxSize(),
            ) {
                // Pochette, sinon disque sur fond coloré stable (voir EntityArtwork.kt). Les coins sont déjà arrondis par la Box parente.
                AlbumArtwork(
                    albumName = album,
                    artistName = artist,
                    artworkPath = artworkUri,
                    cornerRadius = 0.dp,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Bouton lecture rapide
            IconButton(onClick = onPlayFirst) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = stringResource(R.string.audio_play_item_cd, album),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        // Titre + artiste · nb pistes, avec ⋮ (actions généralisées) à droite
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = album,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
                )
                Text(
                    text = stringResource(R.string.audio_artist_summary, artist, quantityString(R.plurals.count_tracks, trackCount, trackCount)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 4.dp),
                )
            }
            IconButton(onClick = onMore, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.audio_more_options_for_cd, album),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}