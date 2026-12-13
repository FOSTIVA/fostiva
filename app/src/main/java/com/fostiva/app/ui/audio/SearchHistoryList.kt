package com.fostiva.app.ui.audio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.quantityString
import kotlinx.coroutines.launch

/**
 * Fostiva — Liste de l'HISTORIQUE DE RECHERCHE (voir [SearchHistory.kt]).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * Affichée dans la zone de résultats de la barre de recherche tant que celle-ci est active ET vide (quelle que soit la
 * sous-page) ; elle disparaît dès qu'on tape une lettre. UNE seule liste, du plus récent au plus ancien :
 *  - CHANSON : la ligne habituelle ([SongListItem], icône comprise) — appui = lecture, ⋮ = menu de la chanson,
 *    glissé vers la droite = ajout à la file ;
 *  - ARTISTE : avatar ROND ([ArtistAvatar]) — appui = page de l'artiste, glissé = tout son contenu à la file ;
 *  - ALBUM : pochette en DISQUE percé ([AlbumArtwork] en donut) — appui = page de l'album, glissé = tout l'album à la file ;
 *  - GENRE LU : icône de genre + ▶ — appui ou ▶ = relance la lecture du genre, glissé = tout le genre à la file.
 * Aucun ⋮ pour les artistes, albums et genres (comme demandé) ; le glissé réutilise le même composant que partout
 * ([SwipeToQueueBox]), donc le même geste, le même retour haptique et le même toast.
 *
 * AJOUTS :
 *  - une petite croix × sur CHAQUE ligne (comme dans la file de lecture) retire cet élément de l'historique ;
 *  - SÉLECTION MULTIPLE des chansons, même comportement que partout ailleurs (appui prolongé, rond de sélection, barre du haut,
 *    menu d'actions de groupe) : les artistes, albums et genres ne sont pas sélectionnables et sont GRISÉS (et inactifs) tant
 *    qu'une sélection est en cours.
 *
 * Le journal commun reçoit chaque appui (catégorie UI, via [LocalUiLog]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchHistoryList(
    items: List<SearchHistoryItem>,
    currentSong: Song?,
    favouriteIds: Set<Long>,
    actions: SongActions,
    onPlayTrack: (Song) -> Unit,
    onOpenArtist: (artistName: String) -> Unit,
    onOpenAlbum: (albumName: String, artistName: String, artworkUri: String?) -> Unit,
    onPlayGenre: (GenreHistoryItem) -> Unit,
    onQueueItem: (SearchHistoryItem) -> Unit,
    onGoToArtist: (Song) -> Unit,
    onGoToAlbum: (Song) -> Unit,
    onShowInfo: (Song) -> Unit,
    // AJOUT : sélection multiple partagée avec AudioScreen, et retrait d'un seul élément (croix).
    selection: SelectionState,
    onRemoveItem: (SearchHistoryItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val log = LocalUiLog.current
    // Pendant une sélection, seules les chansons restent actives : le reste est grisé.
    val dimOthers = selection.isActive

    if (items.isEmpty()) {
        SearchHistoryEmpty(modifier = modifier)
        return
    }

    // Menu ⋮ d'une chanson (même squelette que TracksTab / ArtistsTab).
    val menuSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var menuSong by remember { mutableStateOf<Song?>(null) }

    LazyColumn(modifier = modifier.fillMaxSize()) {
        items(items, key = { it.target.storageKey }) { item ->
            when (item) {
                is TrackHistoryItem -> SongListItem(
                    song = item.song,
                    isPlaying = currentSong?.id == item.song.id,
                    onClick = {
                        if (selection.isActive) {
                            selection.toggle(item.song)
                        } else {
                            log("Historique de recherche", "appui sur la chanson « ${item.song.displayTitle.take(40)} » (id=${item.song.id}) → lecture")
                            onPlayTrack(item.song)
                        }
                    },
                    onMoreClick = { menuSong = item.song },
                    onLongClick = { selection.toggle(item.song) },
                    selectionMode = selection.isActive,
                    selected = selection.isSelected(item.song.id),
                    // Croix + ⋮ (remplacés par le rond de sélection pendant une sélection).
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            HistoryRemoveButton(label = item.song.displayTitle, onClick = {
                                log("Historique de recherche", "croix sur la chanson « ${item.song.displayTitle.take(40)} » (id=${item.song.id}) → retirée de l'historique")
                                onRemoveItem(item)
                            })
                            IconButton(onClick = { menuSong = item.song }) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(R.string.action_more_options),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                )

                is ArtistHistoryItem -> HistoryEntityRow(
                    leading = { ArtistAvatar(name = item.label, artworkPath = item.artworkPath) },
                    title = item.label,
                    subtitle = buildString {
                        if (item.albumCount > 0) append(quantityString(R.plurals.count_albums, item.albumCount, item.albumCount))
                        if (item.albumCount > 0 && item.trackCount > 0) append(" · ")
                        if (item.trackCount > 0) append(quantityString(R.plurals.count_tracks, item.trackCount, item.trackCount))
                    },
                    onClick = {
                        log("Historique de recherche", "appui sur l'artiste « ${item.label} » → page de l'artiste")
                        onOpenArtist(item.name)
                    },
                    onQueue = { onQueueItem(item) },
                    queueLog = "artiste « ${item.label} » (${item.trackCount} pistes) ajouté à la file par glissé depuis l'historique de recherche",
                    dimmed = dimOthers,
                    removeLabel = item.label,
                    onRemove = {
                        log("Historique de recherche", "croix sur l'artiste « ${item.label} » → retiré de l'historique")
                        onRemoveItem(item)
                    },
                )

                is AlbumHistoryItem -> HistoryEntityRow(
                    leading = {
                        AlbumArtwork(
                            albumName = item.name,
                            artistName = item.artist,
                            artworkPath = item.artworkPath,
                            donut = true,
                            modifier = Modifier.size(HISTORY_ART_SIZE),
                        )
                    },
                    title = item.name,
                    subtitle = stringResource(
                        R.string.audio_artist_summary,
                        item.artist.ifBlank { UNKNOWN_ARTIST_LABEL },
                        quantityString(R.plurals.count_tracks, item.trackCount, item.trackCount),
                    ),
                    onClick = {
                        log("Historique de recherche", "appui sur l'album « ${item.name} » (${item.artist}) → page de l'album")
                        onOpenAlbum(item.name, item.artist, item.artworkPath)
                    },
                    onQueue = { onQueueItem(item) },
                    queueLog = "album « ${item.name} » (${item.artist}, ${item.trackCount} pistes) ajouté à la file par glissé depuis l'historique de recherche",
                    dimmed = dimOthers,
                    removeLabel = item.name,
                    onRemove = {
                        log("Historique de recherche", "croix sur l'album « ${item.name} » (${item.artist}) → retiré de l'historique")
                        onRemoveItem(item)
                    },
                )

                is GenreHistoryItem -> HistoryEntityRow(
                    leading = {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(HISTORY_ART_SIZE)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(HISTORY_ART_SIZE * 0.5f),
                            )
                        }
                    },
                    title = item.name,
                    subtitle = stringResource(
                        R.string.search_history_genre_subtitle,
                        quantityString(R.plurals.count_tracks, item.trackCount, item.trackCount),
                    ),
                    onClick = {
                        log("Historique de recherche", "appui sur le genre « ${item.name} » → lecture du genre (${item.trackCount} pistes)")
                        onPlayGenre(item)
                    },
                    onQueue = { onQueueItem(item) },
                    queueLog = "genre « ${item.name} » (${item.trackCount} pistes) ajouté à la file par glissé depuis l'historique de recherche",
                    dimmed = dimOthers,
                    removeLabel = item.name,
                    onRemove = {
                        log("Historique de recherche", "croix sur le genre « ${item.name} » → retiré de l'historique")
                        onRemoveItem(item)
                    },
                    trailing = {
                        IconButton(enabled = !dimOthers, onClick = {
                            log("Historique de recherche", "bouton ▶ du genre « ${item.name} » → lecture du genre (${item.trackCount} pistes)")
                            onPlayGenre(item)
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = stringResource(R.string.audio_play_genre_cd, item.name),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                )
            }
        }
    }

    menuSong?.let { song ->
        SongContextMenu(
            song = song,
            sheetState = menuSheetState,
            isFavourite = song.id in favouriteIds,
            onDismiss = { scope.launch { menuSheetState.hide() }.invokeOnCompletion { menuSong = null } },
            onAddToQueue = { actions.onAddToQueue(listOf(song)) },
            onAddToPlaylist = { actions.onAddToPlaylist(listOf(song)) },
            onToggleFavourite = { actions.onSetFavourite(listOf(song), song.id !in favouriteIds) },
            onGoToArtist = { onGoToArtist(song) },
            onGoToAlbum = { onGoToAlbum(song) },
            onShare = { actions.onShare(listOf(song)) },
            onShowInfo = { onShowInfo(song) },
        )
    }
}

/** Même gabarit que la vignette d'une chanson ([SongListItem] : 48 dp). */
private val HISTORY_ART_SIZE = 48.dp

/**
 * Ligne d'un artiste / album / genre : même gabarit que [SongListItem] (marges, vignette 48 dp, deux lignes de texte),
 * avec le glissé vers la droite « ajouter à la file » ([SwipeToQueueBox]) — actif seulement si l'écran le permet
 * ([LocalSongQueueAdder] fourni : pas sur l'onglet Lecture).
 */
@Composable
private fun HistoryEntityRow(
    leading: @Composable () -> Unit,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    onQueue: () -> Unit,
    queueLog: String,
    dimmed: Boolean,
    removeLabel: String,
    onRemove: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    SwipeToQueueBox(
        enabled = !dimmed && LocalSongQueueAdder.current != null,
        onTrigger = onQueue,
        logDescription = queueLog,
        toastRes = R.string.search_history_toast_added,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                // Grisé et inactif pendant une sélection de chansons (non sélectionnable).
                .alpha(if (dimmed) HISTORY_DIMMED_ALPHA else 1f)
                .clickable(enabled = !dimmed, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            leading()
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            trailing?.invoke()
            HistoryRemoveButton(label = removeLabel, enabled = !dimmed, onClick = onRemove)
        }
    }
}

/** Opacité des lignes non sélectionnables (artistes, albums, genres) pendant une sélection de chansons. */
private const val HISTORY_DIMMED_ALPHA = 0.38f

/** Petite croix « retirer de l'historique » — même gabarit que la croix de la file de lecture (QueuePanel). */
@Composable
private fun HistoryRemoveButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(36.dp)) {
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.search_history_remove_cd, label),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(18.dp),
        )
    }
}

/** Historique vide : invitation discrète (icône + deux lignes). */
@Composable
private fun SearchHistoryEmpty(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.search_history_empty_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.search_history_empty_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}