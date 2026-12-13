package com.fostiva.app.ui.audio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.viewmodel.AudioViewModel
import kotlinx.coroutines.launch

/**
 * Écran détail d'un album : en-tête avec pochette + titre + artiste,
 * puis liste des pistes triées par numéro de piste.
 *
 * Accessible depuis :
 *  - [ArtistsTab] → [ArtistDetailScreen] → tap sur un album
 *  - [AlbumsTab] → tap sur un album
 *  - [SongContextMenu] → "Voir l'album"
 *
 * @param albumName     Nom de l'album à afficher.
 * @param artistName    Nom de l'artiste (pour filtrer les chansons).
 * @param artworkPath   Chemin local de la pochette (peut être null).
 * @param onPlaySong    Callback appelé quand l'utilisateur tape sur une piste.
 *                      Reçoit (song, queue complète, index dans la queue).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU — SÉLECTION MULTIPLE + ACTIONS GÉNÉRALISÉES
 * ════════════════════════════════════════════════════════════════════
 * Appui prolongé sur une piste = sélection multiple (barre [SelectionTopBar] en haut,
 * pastilles à droite) ; ⋮ de la barre = [GroupMenuHost]. Les callbacks
 * file/playlist/partage sont regroupés dans [SongActions] (1..n chansons).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    albumName   : String,
    artistName  : String,
    artworkPath : String?,
    onPlaySong  : (song: Song, queue: List<Song>, startIndex: Int) -> Unit,
    onGoToArtist: (Song) -> Unit,
    actions     : SongActions,
    onShowInfo  : (Song) -> Unit,
    modifier    : Modifier = Modifier,
    viewModel   : AudioViewModel = hiltViewModel(),
) {
    val allSongs     by viewModel.songs.collectAsState()
    val favouriteIds by viewModel.favouriteIds.collectAsState()

    // Pistes de l'album triées par numéro de piste
    val tracks = remember(allSongs, albumName, artistName) {
        allSongs
            .filter {
                it.album.equals(albumName, ignoreCase = true) &&
                        it.artist.equals(artistName, ignoreCase = true)
            }
            .sortedBy { it.trackNumber }
    }

    val scope         = rememberCoroutineScope()
    val menuSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var contextMenuSong by remember { mutableStateOf<Song?>(null) }

    // NOUVEAU — sélection multiple + menu d'actions de groupe
    val selectionResources = androidx.compose.ui.platform.LocalContext.current.resources
    val selection = rememberSelectionState("Album")
    var groupRequest by remember { mutableStateOf<GroupRequest?>(null) }
    val log = LocalUiLog.current

    Column(modifier = modifier.fillMaxSize()) {
        if (selection.isActive) {
            SelectionTopBar(
                state = selection,
                onOpenActions = {
                    log("Album", "menu d'actions sur la sélection (${selection.count}) — album « $albumName »")
                    groupRequest = GroupRequest(
                        title = selectionLabel(selectionResources, selection.count),
                        songs = selection.songs,
                        onActionDone = { selection.clear("action effectuée") },
                    )
                },
            )
        }

        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {

            // ── En-tête album ─────────────────────────────────────────────────────
            item(key = "album_header") {
                AlbumHeader(
                    albumName   = albumName,
                    artistName  = artistName,
                    artworkPath = artworkPath,
                    trackCount  = tracks.size,
                    onPlayAll   = {
                        if (tracks.isNotEmpty()) onPlaySong(tracks.first(), tracks, 0)
                    },
                    onShuffle   = {
                        if (tracks.isNotEmpty()) {
                            val shuffled = tracks.shuffled()
                            onPlaySong(shuffled.first(), shuffled, 0)
                        }
                    },
                )
            }

            // ── Liste des pistes ──────────────────────────────────────────────────
            itemsIndexed(
                items = tracks,
                key   = { _, song -> song.id },
            ) { index, song ->
                SongListItem(
                    song        = song,
                    showArtwork = false,       // pochette déjà affichée dans l'en-tête
                    onClick     = {
                        if (selection.isActive) selection.toggle(song) else onPlaySong(song, tracks, index)
                    },
                    onMoreClick = {
                        contextMenuSong = song
                        scope.launch { menuSheetState.show() }
                    },
                    onLongClick   = { selection.toggle(song) },
                    selectionMode = selection.isActive,
                    selected      = selection.isSelected(song.id),
                )
            }

            // Espace bas pour ne pas être coupé par la MiniPlayer / NavigationBar
            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    } // fin Column (barre de sélection + liste)

    // ── Menu contextuel piste ─────────────────────────────────────────────────
    contextMenuSong?.let { song ->
        SongContextMenu(
            song              = song,
            sheetState        = menuSheetState,
            isFavourite       = song.id in favouriteIds,
            onDismiss         = {
                scope.launch { menuSheetState.hide() }.invokeOnCompletion { contextMenuSong = null }
            },
            onAddToQueue      = { actions.onAddToQueue(listOf(song)) },
            onAddToPlaylist   = { actions.onAddToPlaylist(listOf(song)) },
            onToggleFavourite = { actions.onSetFavourite(listOf(song), song.id !in favouriteIds) },
            onGoToArtist      = { onGoToArtist(song) },
            onGoToAlbum       = { /* déjà sur cet album */ },
            onShare           = { actions.onShare(listOf(song)) },
            onShowInfo        = { onShowInfo(song) },
        )
    }

    // ── Menu d'actions de groupe (sélection) ──────────────────────────────────
    GroupMenuHost(
        request      = groupRequest,
        actions      = actions,
        favouriteIds = favouriteIds,
        onClose      = { groupRequest = null },
    )
}

// ─── En-tête album ────────────────────────────────────────────────────────────

@Composable
private fun AlbumHeader(
    albumName   : String,
    artistName  : String,
    artworkPath : String?,
    trackCount  : Int,
    onPlayAll   : () -> Unit,
    onShuffle   : () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        // Pochette — sinon disque sur fond coloré stable (même visuel que dans la grille Albums, voir EntityArtwork.kt).
        AlbumArtwork(
            albumName = albumName,
            artistName = artistName,
            artworkPath = artworkPath,
            modifier = Modifier.size(180.dp),
        )

        Spacer(Modifier.height(16.dp))

        // Titre album
        Text(
            text  = albumName,
            style = MaterialTheme.typography.headlineSmall,
        )

        Spacer(Modifier.height(4.dp))

        // Artiste
        Text(
            text  = artistName,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )

        Spacer(Modifier.height(4.dp))

        // Nombre de pistes
        Text(
            text  = quantityString(R.plurals.count_tracks, trackCount, trackCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(16.dp))

        // Boutons Lire tout / Aléatoire
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick  = onPlayAll,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector        = Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(R.string.audio_album_play),
                    modifier           = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.audio_play_all))
            }

            Spacer(Modifier.width(12.dp))

            OutlinedButton(
                onClick  = onShuffle,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector        = Icons.Rounded.Shuffle,
                    contentDescription = stringResource(R.string.audio_shuffle_all),
                    modifier           = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.audio_shuffle_short))
            }
        }
    }
}