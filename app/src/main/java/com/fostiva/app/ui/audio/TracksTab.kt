package com.fostiva.app.ui.audio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.ui.tutorial.TutorialTarget
import com.fostiva.app.ui.tutorial.tutorialTarget
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.util.TrackListing
import kotlinx.coroutines.launch

/**
 * Sub-tab inside [AudioScreen] showing the songs.
 *
 * Features:
 *  - Sticky alphabetical section headers (A, B, C, …) quand l'ordre affiché est alphabétique
 *  - Playing indicator on the current song row
 *  - [SongContextMenu] bottom sheet on ⋮ tap
 *  - Appui prolongé = sélection multiple (voir [SelectionState])
 *
 * ════════════════════════════════════════════════════════════════════
 * CHANGEMENTS (voir discussion — tri + recherche par sous-page)
 * ════════════════════════════════════════════════════════════════════
 * - Reçoit un [TrackListing] DÉJÀ filtré, trié et découpé en sections par [AudioLibraryIndex]
 *   (hors thread principal) : plus de regroupement par lettre dans le composable.
 *   `listing.sections` != null ⇔ ordre alphabétique (croissant OU décroissant) → en-têtes collants
 *   + barre alphabétique ; sinon (pertinence, récence, durée) → liste à plat.
 *   La ligne de piste ([SongListItem]) est la même dans tous les cas : les résultats d'une recherche
 *   s'affichent comme la sous-page sans recherche.
 * - L'alphabet est celui du NOM DE FICHIER (clé du tri), pas du titre : l'en-tête d'une section
 *   correspond donc à l'ordre réel de la liste.
 * - CORRECTION barre alphabétique : l'index de saut ignorait les en-têtes collants (qui sont des
 *   items de la LazyColumn) et tombait de plus en plus loin de la bonne lettre. Il est maintenant
 *   calculé sur les items réellement affichés (en-têtes compris).
 * - [listState] fourni par [AudioScreen] (position mémorisée pour le retour) ; [scrollKey] : la liste
 *   remonte en haut quand la requête ou le tri change (voir [ScrollToTopOnChange]).
 *
 * @param listing       Pistes à afficher (déjà filtrées / triées).
 * @param currentSong   The song currently playing, used to highlight its row.
 * @param favouriteIds  Set of favourite song IDs for the ⋮ menu indicator.
 * @param selection     Sélection multiple en cours (partagée avec AudioScreen).
 * @param actions       Actions file / playlist / favori / partage (1..n chansons).
 * @param onPlaySong    Starts playback from this song.
 * @param onPlayAll     Lit la liste affichée depuis une piste aléatoire (bouton flottant).
 * @param onGoToArtist  Navigate to artist view.
 * @param onGoToAlbum   Navigate to album view.
 * @param onShowInfo    Open full metadata dialog.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TracksTab(
    listing: TrackListing,
    currentSong: Song?,
    favouriteIds: Set<Long>,
    selection: SelectionState,
    actions: SongActions,
    onPlaySong: (Song) -> Unit,
    onPlayAll: () -> Unit,
    onGoToArtist: (Song) -> Unit,
    onGoToAlbum: (Song) -> Unit,
    onShowInfo: (Song) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    scrollKey: Any? = null,
) {
    val scope = rememberCoroutineScope()
    val menuSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var menuSong by remember { mutableStateOf<Song?>(null) }

    ScrollToTopOnChange(scrollKey, listing) { listState.scrollToItem(0) }

    // Une seule définition de ligne pour les deux modes d'affichage (à plat / sections alphabétiques).
    // AJOUT (tutoriels) : première piste affichée = cible « première ligne de la liste ».
    val firstSongId = (listing.sections?.firstOrNull()?.songs?.firstOrNull() ?: listing.songs.firstOrNull())?.id
    val songRow: @Composable (Song) -> Unit = { song ->
        SongListItem(
            modifier = if (song.id == firstSongId) Modifier.tutorialTarget(TutorialTarget.AUDIO_FIRST_SONG) else Modifier,
            song = song,
            isPlaying = song.id == currentSong?.id,
            onClick = { if (selection.isActive) selection.toggle(song) else onPlaySong(song) },
            onMoreClick = {
                menuSong = song
                scope.launch { menuSheetState.show() }
            },
            onLongClick = { selection.toggle(song) },
            selectionMode = selection.isActive,
            selected = selection.isSelected(song.id),
        )
    }

    val sections = listing.sections

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(state = listState) {
            if (sections == null) {
                // ── Liste à plat : pertinence (saisie), récence ou durée ───────────
                items(listing.songs, key = { it.id }) { song -> songRow(song) }
            } else {
                sections.forEach { section ->
                    // ── Sticky header ──────────────────────────────────────────────
                    stickyHeader(key = "header_${section.letter}") {
                        Text(
                            text = section.letter.toString(),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.background)
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }

                    // ── Song rows ──────────────────────────────────────────────────
                    items(section.songs, key = { it.id }) { song -> songRow(song) }
                }
            }
        }

        // Bouton play flottant — masqué pendant une sélection (il serait ambigu : lire
        // toute la liste alors que l'utilisateur est en train de choisir).
        if (!selection.isActive) {
            androidx.compose.material3.FloatingActionButton(
                onClick = onPlayAll,
                containerColor = com.fostiva.app.ui.theme.BrandPrimary,
                contentColor = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                androidx.compose.material3.Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(R.string.audio_play_whole_list),
                )
            }
        }

        // Barre alphabétique — seulement si l'ordre affiché est alphabétique (elle cible les
        // sections, absentes en liste à plat). '#' (chiffres…) n'a pas de lettre à viser.
        if (sections != null) {
            val alphaScope = rememberCoroutineScope()
            val letters = remember(sections) { sections.map { it.letter }.filter { it != '#' } }
            // Index (dans la LazyColumn, en-têtes compris) du 1er item de chaque section.
            val startIndex = remember(sections) {
                val map = HashMap<Char, Int>()
                var idx = 0
                sections.forEach { s -> map[s.letter] = idx; idx += 1 + s.songs.size }
                map
            }
            AlphaScrollBar(
                listState = listState,
                letters   = letters,
                onLetterSelected = { letter ->
                    startIndex[letter]?.let { idx -> alphaScope.launch { listState.scrollToItem(idx) } }
                },
                modifier = Modifier.padding(bottom = 80.dp),
            )
        }
    }

    // ── Context menu ───────────────────────────────────────────────────────────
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