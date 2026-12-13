package com.fostiva.app.ui.audio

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.viewmodel.AudioViewModel
import kotlinx.coroutines.launch

/**
 * Écran détail d'un artiste — REFONTE pour reprendre exactement le même
 * gabarit que [AlbumDetailScreen] : en-tête (icône + nom + compteur +
 * boutons Lire tout/Aléatoire) puis liste plate des chansons, avec le même
 * menu contextuel [SongContextMenu].
 *
 * ════════════════════════════════════════════════════════════════════
 * CHANGEMENTS PAR RAPPORT À L'ANCIENNE VERSION
 * ════════════════════════════════════════════════════════════════════
 * - Avant : liste des chansons regroupées par album, chaque groupe précédé
 *   d'un en-tête cliquable vers [AlbumDetailScreen], pas de bouton Lire/
 *   Aléatoire, pas d'icône d'artiste.
 * - Maintenant : plus de regroupement par album ni de lien vers l'album
 *   (demandé explicitement) — une seule liste plate, triée par album puis
 *   numéro de piste (ordre stable et logique sans avoir besoin d'en-têtes
 *   de section). En-tête avec [ArtistAvatar] (LA MÊME icône — pochette
 *   recadrée sur le visage, ou lettre en secours — que dans [ArtistsTab],
 *   juste agrandie) + boutons "Lire tout"/"Aléatoire" comme sur la page
 *   album.
 * - `onPlaySong` prend maintenant (song, queue, index) comme sur
 *   [AlbumDetailScreen], pour que "Lire tout"/"Aléatoire" et le tap sur une
 *   piste lancent la lecture avec la file complète des chansons de
 *   l'artiste (pas juste la chanson seule).
 * - `showArtwork = true` sur chaque [SongListItem] (contrairement à la page
 *   album qui le met à `false`) : ici les chansons viennent de plusieurs
 *   albums différents, donc la pochette par piste reste une information
 *   utile — sur la page album, elle serait redondante avec l'en-tête.
 *
 * Accessible depuis [ArtistsTab] et via "Voir l'artiste" dans
 * [SongContextMenu].
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU — SÉLECTION MULTIPLE + ACTIONS GÉNÉRALISÉES
 * ════════════════════════════════════════════════════════════════════
 * Appui prolongé sur une piste = sélection multiple (barre [SelectionTopBar] en haut,
 * pastilles à droite) ; ⋮ de la barre = [GroupMenuHost]. Les callbacks
 * file/playlist/partage sont regroupés dans [SongActions] (1..n chansons) ; le favori
 * passe aussi par [SongActions.onSetFavourite].
 *
 * @param onNavigateToAlbum Conservé uniquement pour le menu contextuel ⋮
 *                          d'une piste ("Voir l'album") — plus de lien
 *                          direct dans l'en-tête ou par groupe d'album.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistDetailScreen(
    artistName       : String,
    onPlaySong       : (song: Song, queue: List<Song>, startIndex: Int) -> Unit,
    onNavigateToAlbum: (albumName: String, artistName: String, artworkPath: String?) -> Unit,
    actions          : SongActions,
    onShowInfo       : (Song) -> Unit,
    modifier         : Modifier = Modifier,
    viewModel        : AudioViewModel = hiltViewModel(),
) {
    val allSongs     by viewModel.songs.collectAsState()
    val favouriteIds by viewModel.favouriteIds.collectAsState()

    // NOUVEAU — FIX cohérence d'image avec ArtistsTab.
    // AVANT : `representativeArtwork` était dérivée de `tracks`, DÉJÀ TRIÉE
    // par album puis numéro de piste — un ordre différent de celui utilisé
    // par ArtistsTab (qui prend la 1ère chanson avec pochette dans l'ORDRE
    // BRUT de la bibliothèque). Résultat : "1ère chanson avec pochette"
    // pouvait désigner une chanson différente selon l'écran → une icône
    // différente pour le même artiste entre la liste et le détail, alors
    // que le mécanisme (ArtistAvatar/FaceAwareArtwork) est identique.
    //
    // FIX : on calcule la pochette représentative sur la liste BRUTE
    // (avant tri), exactement comme ArtistsTab — puis on trie séparément
    // pour l'affichage de la liste des pistes. Les deux écrans convergent
    // maintenant vers la même pochette, donc le même avatar.
    val artistSongsRaw = remember(allSongs, artistName) {
        allSongs.filter { it.artist.equals(artistName, ignoreCase = true) }
    }
    val representativeArtwork = remember(artistSongsRaw) {
        artistSongsRaw.firstOrNull { !it.artworkPath.isNullOrBlank() }?.artworkPath
    }
    val tracks = remember(artistSongsRaw) {
        artistSongsRaw.sortedWith(compareBy({ it.album }, { it.trackNumber }))
    }

    val scope           = rememberCoroutineScope()
    val menuSheetState  = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var contextMenuSong by remember { mutableStateOf<Song?>(null) }

    // NOUVEAU — sélection multiple + menu d'actions de groupe
    val selectionResources = androidx.compose.ui.platform.LocalContext.current.resources
    val selection = rememberSelectionState("Artiste")
    var groupRequest by remember { mutableStateOf<GroupRequest?>(null) }
    val log = LocalUiLog.current

    Column(modifier = modifier.fillMaxSize()) {
        if (selection.isActive) {
            SelectionTopBar(
                state = selection,
                onOpenActions = {
                    log("Artiste", "menu d'actions sur la sélection (${selection.count}) — artiste « $artistName »")
                    groupRequest = GroupRequest(
                        title = selectionLabel(selectionResources, selection.count),
                        songs = selection.songs,
                        onActionDone = { selection.clear("action effectuée") },
                    )
                },
            )
        }

        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {

            // ── En-tête artiste (même gabarit que AlbumHeader) ──────────────────────
            item(key = "artist_header") {
                ArtistHeader(
                    artistName  = artistName,
                    artworkPath = representativeArtwork,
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

            // ── Liste plate des chansons de l'artiste ───────────────────────────────
            itemsIndexed(
                items = tracks,
                key   = { _, song -> song.id },
            ) { index, song ->
                SongListItem(
                    song        = song,
                    showArtwork = true, // plusieurs albums → pochette par piste utile ici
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
            onGoToArtist      = { /* déjà sur cet artiste */ },
            onGoToAlbum       = { onNavigateToAlbum(song.album, song.artist, song.artworkPath) },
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

// ─── En-tête artiste (même gabarit que AlbumHeader) ────────────────────────────

@Composable
private fun ArtistHeader(
    artistName : String,
    artworkPath: String?,
    trackCount : Int,
    onPlayAll  : () -> Unit,
    onShuffle  : () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        // Icône — LA MÊME que dans ArtistsTab (pochette recadrée sur le
        // visage si détecté, sinon lettre), juste agrandie à 180dp pour
        // correspondre à la taille de la pochette sur AlbumHeader.
        ArtistAvatar(name = artistName.ifBlank { UNKNOWN_ARTIST_LABEL }, artworkPath = artworkPath, size = 180.dp)

        Spacer(Modifier.height(16.dp))

        // Nom de l'artiste
        Text(
            text  = artistName.ifBlank { UNKNOWN_ARTIST_LABEL },
            style = MaterialTheme.typography.headlineSmall,
        )

        Spacer(Modifier.height(4.dp))

        // Nombre de pistes
        Text(
            text  = quantityString(R.plurals.count_tracks, trackCount, trackCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(16.dp))

        // Boutons Lire tout / Aléatoire — identiques à AlbumHeader
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick  = onPlayAll,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector        = Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(R.string.audio_artist_play),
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