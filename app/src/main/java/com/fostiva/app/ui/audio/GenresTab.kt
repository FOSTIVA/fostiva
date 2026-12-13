package com.fostiva.app.ui.audio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.util.GenreEntry
import com.fostiva.app.util.Listing
import com.fostiva.app.viewmodel.AudioUiMemory
import kotlinx.coroutines.launch

private const val PREVIEW_COUNT = 4

/**
 * Sub-tab inside [AudioScreen] displaying songs grouped by ID3 genre.
 *
 * Each genre section:
 *  - Collapsible header with genre name and track count
 *  - Shows first [PREVIEW_COUNT] tracks initially
 *  - "Voir tout" button expands the section to full list
 *
 * ════════════════════════════════════════════════════════════════════
 * CORRECTIONS ANTÉRIEURES (conservées)
 * ════════════════════════════════════════════════════════════════════
 * 1. MENU ⋮ INOPÉRANT : GenresTab gère lui-même son [SongContextMenu].
 * 2. GENRES OUVERTS PAR DÉFAUT : `collapsed[genre] ?: true` → tous rétractés.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU — ACTIONS GÉNÉRALISÉES + SÉLECTION MULTIPLE
 * ════════════════════════════════════════════════════════════════════
 * - En-tête de genre : ⋮ (entre ▶ et le chevron) ET appui prolongé sur l'en-tête
 *   ouvrent [GroupMenuHost] pour TOUTES les chansons du genre.
 * - Chansons : appui prolongé = sélection multiple ([selection], partagée avec
 *   [AudioScreen]) ; tap = coche/décoche tant qu'une sélection est active.
 * - Les callbacks file/playlist/favori/partage sont regroupés dans [SongActions].
 *
 * ════════════════════════════════════════════════════════════════════
 * CHANGEMENTS (voir discussion — tri + recherche par sous-page)
 * ════════════════════════════════════════════════════════════════════
 * - Reçoit un [Listing] de [GenreEntry] DÉJÀ regroupé, filtré et trié par [AudioLibraryIndex]
 *   (hors thread principal). Plus de regroupement dans le composable.
 * - La recherche d'une sous-page Genres ne porte QUE sur le nom du genre ; un genre trouvé garde TOUTES
 *   ses pistes (comme sans recherche).
 * - Genres triés par ordre alphabétique (croissant / décroissant), récence ou durée totale ; les pistes
 *   à l'intérieur d'un genre sont TOUJOURS alphabétiques (critère secondaire).
 * - Genres dépliés / affichés en entier : gardés dans [AudioUiMemory] (ViewModel) pour que « retour »
 *   retrouve la page telle qu'elle était. [listState] fourni par [AudioScreen] ; [scrollKey] : la liste
 *   remonte en haut quand la requête ou le tri change.
 * - CORRECTION barre alphabétique : l'index de saut supposait tous les genres dépliés (header + pistes
 *   + « voir tout ») alors qu'ils sont rétractés par défaut → la lettre tombait au mauvais endroit.
 *   Il est maintenant calculé sur les items réellement affichés, au moment du geste.
 *
 * @param listing       Genres à afficher (déjà filtrés / triés).
 * @param favouriteIds  Set of favourite song IDs for the ⋮ menu indicator.
 * @param selection     Sélection multiple en cours (partagée avec AudioScreen).
 * @param actions       Actions file / playlist / favori / partage (1..n chansons).
 * @param memory        Genres dépliés mémorisés.
 * @param autoCollapse  Un seul genre déplié à la fois : en déplier un replie les autres (et remet leur « Voir tout » à zéro).
 * @param onPlaySong    Start playback from the tapped song.
 * @param onPlayGenre   Play every song in a genre.
 * @param onGoToArtist  Navigate to artist view.
 * @param onGoToAlbum   Navigate to album view.
 * @param onShowInfo    Open full metadata dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GenresTab(
    listing: Listing<GenreEntry>,
    favouriteIds: Set<Long>,
    selection: SelectionState,
    actions: SongActions,
    memory: AudioUiMemory,
    onPlaySong: (Song) -> Unit,
    onPlayGenre: (List<Song>) -> Unit,
    onGoToArtist: (Song) -> Unit,
    onGoToAlbum: (Song) -> Unit,
    onShowInfo: (Song) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    scrollKey: Any? = null,
    /** Réglage « Replier automatiquement les genres » : un seul genre déplié à la fois (activé par défaut). */
    autoCollapse: Boolean = true,
) {
    val genres = listing.items

    // Sections dépliées / affichées en entier (absent = rétracté, comme avant) — mémorisées dans le ViewModel.
    val opened = memory.genreOpen
    val fullyExpanded = memory.genreFull

    val scope = rememberCoroutineScope()
    val log   = LocalUiLog.current

    ScrollToTopOnChange(scrollKey, listing) { listState.scrollToItem(0) }

    // ── Menu contextuel ⋮ d'une chanson (même pattern que TracksTab) ────────
    val menuSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var menuSong by remember { mutableStateOf<Song?>(null) }

    // ── NOUVEAU : menu d'actions de groupe pour un genre entier ─────────────
    var groupRequest by remember { mutableStateOf<GroupRequest?>(null) }
    fun openGenreMenu(genre: String, genreSongs: List<Song>, origin: String) {
        log("Genres", "$origin sur le genre « $genre » (${genreSongs.size} pistes) → menu d'actions")
        groupRequest = GroupRequest(title = genre, songs = genreSongs, searchTarget = SearchTarget.GenrePlay(genre))
    }

    // Barre alphabétique : seulement en ordre alphabétique ; lettres dans l'ordre affiché ('#' exclu).
    val genreLetters = remember(genres, listing.alphabetical) {
        if (!listing.alphabetical) emptyList()
        else genres.map { it.letter }.filter { it != '#' }.distinct()
    }

    /** Nombre d'items LazyColumn d'un genre dans son état ACTUEL (header + pistes + « voir tout »). */
    fun itemCount(g: GenreEntry): Int {
        if (opened[g.name] != true) return 1
        val full = fullyExpanded[g.name] ?: false
        val shown = if (full) g.songs.size else minOf(g.songs.size, PREVIEW_COUNT)
        return 1 + shown + (if (!full && g.songs.size > PREVIEW_COUNT) 1 else 0)
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            genres.forEach { entry ->
                val genre = entry.name
                val genreSongs = entry.songs
                // Rétracté par défaut
                val isCollapsed = opened[genre] != true
                val isFullyExpanded = fullyExpanded[genre] ?: false
                val displayedSongs = if (isFullyExpanded) genreSongs else genreSongs.take(PREVIEW_COUNT)

                item(key = "header_$genre") {
                    GenreSectionHeader(
                        genre = genre,
                        trackCount = genreSongs.size,
                        isCollapsed = isCollapsed,
                        onToggle = {
                            if (!isCollapsed) {
                                // Repli manuel (« Voir tout » remis à zéro en mode automatique, pour repartir propre)
                                opened[genre] = false
                                if (autoCollapse) fullyExpanded[genre] = false
                            } else {
                                var collapsedAbove = false
                                if (autoCollapse) {
                                    // Un seul genre déplié à la fois : les autres se referment.
                                    val others = opened.filterValues { it }.keys.filter { it != genre }
                                    val position = genres.indexOfFirst { it.name == genre }
                                    others.forEach { other ->
                                        opened[other] = false; fullyExpanded[other] = false
                                        if (genres.indexOfFirst { it.name == other } in 0 until position) collapsedAbove = true
                                    }
                                    if (others.isNotEmpty()) log("Genres", "« $genre » déplié → ${others.size} autre(s) genre(s) replié(s) automatiquement : ${others.joinToString()}")
                                }
                                opened[genre] = true
                                // Si un genre PLUS HAUT s'est refermé, la liste s'est raccourcie sous le doigt : on recale l'en-tête déplié en haut.
                                if (collapsedAbove) {
                                    val headerIndex = genres.takeWhile { it.name != genre }.sumOf { itemCount(it) }
                                    scope.launch { listState.animateScrollToItem(headerIndex) }
                                }
                            }
                        },
                        onPlay = { onPlayGenre(genreSongs) },
                        onMore = { openGenreMenu(genre, genreSongs, "⋮") },
                        onLongPress = { openGenreMenu(genre, genreSongs, "appui prolongé") },
                    )
                    Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                }

                if (!isCollapsed) {
                    items(displayedSongs, key = { "${genre}_${it.id}" }) { song ->
                        SongListItem(
                            song = song,
                            onClick = { if (selection.isActive) selection.toggle(song) else onPlaySong(song) },
                            onMoreClick = { menuSong = song },
                            onLongClick = { selection.toggle(song) },
                            selectionMode = selection.isActive,
                            selected = selection.isSelected(song.id),
                        )
                    }

                    if (!isFullyExpanded && genreSongs.size > PREVIEW_COUNT) {
                        item(key = "expand_$genre") {
                            TextButton(
                                onClick = { fullyExpanded[genre] = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, bottom = 4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.audio_genre_see_all_more, genreSongs.size - PREVIEW_COUNT),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
        AlphaScrollBar(
            listState = listState,
            letters   = genreLetters,
            onLetterSelected = { letter ->
                // Premier genre (dans l'ordre affiché) commençant par cette lettre
                var idx = 0
                for (g in genres) {
                    if (g.letter == letter) { scope.launch { listState.scrollToItem(idx) }; break }
                    idx += itemCount(g)
                }
            },
        )
    }

    // ── Menu contextuel d'une chanson ─────────────────────────────────────────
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

    // ── Menu d'actions de groupe (genre entier) ───────────────────────────────
    GroupMenuHost(
        request = groupRequest,
        actions = actions,
        favouriteIds = favouriteIds,
        onClose = { groupRequest = null },
    )
}

// ─── Section header ───────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GenreSectionHeader(
    genre: String,
    trackCount: Int,
    isCollapsed: Boolean,
    onToggle: () -> Unit,
    onPlay: () -> Unit,
    onMore: () -> Unit,
    onLongPress: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onToggle,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = genre,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = quantityString(R.plurals.count_tracks, trackCount, trackCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // FIX : Bouton lire toutes les chansons du genre
        IconButton(onClick = onPlay) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = stringResource(R.string.audio_play_genre_cd, genre),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        // NOUVEAU : ⋮ — actions généralisées sur tout le genre
        IconButton(onClick = onMore) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.audio_more_options_for_genre_cd, genre),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = if (isCollapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
            contentDescription = stringResource(if (isCollapsed) R.string.audio_genre_expand_cd else R.string.audio_genre_collapse_cd),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}