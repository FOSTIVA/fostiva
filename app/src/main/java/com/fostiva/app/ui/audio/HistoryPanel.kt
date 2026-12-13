package com.fostiva.app.ui.audio

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.PlayHistory
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.ui.common.FostivaBottomSheet
import kotlinx.coroutines.launch

/**
 * Bottom sheet displaying the 30 most recently played songs.
 *
 * Each row shows:
 *  - Song artwork, title, artist · album (via [SongListItem])
 *  - Relative timestamp ("il y a 5 min", "hier", …) sous la durée
 *  - NOUVEAU : ⋮ (menu d'actions de la chanson, comme partout ailleurs)
 *
 * Tapping a row immediately starts playback of that song.
 *
 * v2 — HAUTEUR : la feuille passe par [FostivaBottomSheet] (contenu plafonné à 70 % de l'écran, la liste
 * défile ensuite) pour que l'utilisateur garde un repère de l'écran d'où il vient.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU — ⋮ + SÉLECTION MULTIPLE DANS L'HISTORIQUE
 * ════════════════════════════════════════════════════════════════════
 * - Avant : `onMoreClick` était un lambda vide (pas de ⋮) et le temps relatif
 *   était passé via `trailingContent`, ce qui supprimait le ⋮. Il passe maintenant par
 *   `trailingLabel` (sous la durée), le ⋮ reste donc affiché.
 * - Appui prolongé sur une ligne = sélection multiple propre à l'historique
 *   ([rememberSelectionState] local) ; la barre de sélection remplace le titre.
 * - "Voir l'artiste / l'album" ferment d'abord l'historique avant de naviguer.
 *
 * @param history    List of [PlayHistory] entries (max 30), newest first.
 * @param songs      Map of songId → [Song] for fast lookup.
 * @param sheetState Caller-controlled [SheetState].
 * @param favouriteIds Favoris (indicateur du menu ⋮ et du menu de groupe).
 * @param actions    Actions file / playlist / favori / partage (1..n chansons).
 * @param onDismiss  Called when the sheet should close.
 * @param onPlaySong Starts playback of the given [Song].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryPanel(
    history: List<PlayHistory>,
    songs: Map<Long, Song>,
    sheetState: SheetState,
    favouriteIds: Set<Long>,
    actions: SongActions,
    onDismiss: () -> Unit,
    onPlaySong: (Song) -> Unit,
    onGoToArtist: (Song) -> Unit,
    onGoToAlbum: (Song) -> Unit,
    onShowInfo: (Song) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val log = LocalUiLog.current
    val selectionResources = androidx.compose.ui.platform.LocalContext.current.resources
    val selection = rememberSelectionState("Historique")

    val menuSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var menuSong by remember { mutableStateOf<Song?>(null) }
    var groupRequest by remember { mutableStateOf<GroupRequest?>(null) }

    LaunchedEffect(Unit) { log("Historique", "ouverture du panneau (${history.size} entrées)") }

    FostivaBottomSheet(
        name = "Historique",
        onDismissRequest = {
            log("Historique", "fermeture du panneau")
            selection.clear("fermeture de l'historique")
            onDismiss()
        },
        sheetState = sheetState,
    ) {
        Column(modifier = Modifier.padding(bottom = 24.dp)) {
            // ── Header : titre, ou barre de sélection si une sélection est en cours ──
            if (selection.isActive) {
                SelectionTopBar(
                    state = selection,
                    onOpenActions = {
                        log("Historique", "ouverture du menu d'actions sur la sélection (${selection.count})")
                        groupRequest = GroupRequest(
                            title = selectionLabel(selectionResources, selection.count),
                            songs = selection.songs,
                            onActionDone = { selection.clear("action effectuée") },
                        )
                    },
                )
            } else {
                Text(
                    text = stringResource(R.string.history_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
            Spacer(modifier = Modifier.height(4.dp))

            // ── List ───────────────────────────────────────────────────────────
            if (history.isEmpty()) {
                Text(
                    text = stringResource(R.string.history_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 32.dp),
                )
            } else {
                LazyColumn {
                    itemsIndexed(history, key = { _, entry -> entry.id }) { _, entry ->
                        val song = songs[entry.songId] ?: return@itemsIndexed
                        SongListItem(
                            song = song,
                            onClick = {
                                if (selection.isActive) selection.toggle(song)
                                else { onPlaySong(song); onDismiss() }
                            },
                            onMoreClick = {
                                menuSong = song
                                scope.launch { menuSheetState.show() }
                            },
                            onLongClick = { selection.toggle(song) },
                            selectionMode = selection.isActive,
                            selected = selection.isSelected(song.id),
                            trailingLabel = formatRelativeTime(entry.playedAt),
                        )
                    }
                }
            }
        }
    }

    // ── Menu ⋮ d'une chanson de l'historique ──────────────────────────────────
    menuSong?.let { song ->
        SongContextMenu(
            song = song,
            sheetState = menuSheetState,
            isFavourite = song.id in favouriteIds,
            onDismiss = { scope.launch { menuSheetState.hide() }.invokeOnCompletion { menuSong = null } },
            onAddToQueue = { actions.onAddToQueue(listOf(song)) },
            onAddToPlaylist = { actions.onAddToPlaylist(listOf(song)) },
            onToggleFavourite = { actions.onSetFavourite(listOf(song), song.id !in favouriteIds) },
            // Navigation : on ferme d'abord l'historique, sinon il resterait par-dessus l'écran visé.
            onGoToArtist = { onDismiss(); onGoToArtist(song) },
            onGoToAlbum = { onDismiss(); onGoToAlbum(song) },
            onShare = { actions.onShare(listOf(song)) },
            onShowInfo = { onShowInfo(song) },
        )
    }

    // ── Menu d'actions de groupe (sélection) ──────────────────────────────────
    GroupMenuHost(
        request = groupRequest,
        actions = actions,
        favouriteIds = favouriteIds,
        onClose = { groupRequest = null },
    )
}

/**
 * Formate un timestamp Unix (ms) en chaîne relative lisible.
 *
 * Exemples : "il y a 2 min", "il y a 1 h", "hier", "il y a 3 j"
 *
 * @param playedAt Timestamp Unix en millisecondes du moment de lecture.
 * @return Chaîne localisée décrivant l'écart par rapport à maintenant.
 */
@Composable
private fun formatRelativeTime(playedAt: Long): String {
    val diffMs = System.currentTimeMillis() - playedAt
    val minutes = diffMs / 60_000
    val hours   = diffMs / 3_600_000
    val days    = diffMs / 86_400_000
    return when {
        minutes < 1   -> stringResource(R.string.time_just_now)
        minutes < 60  -> stringResource(R.string.time_minutes_ago, minutes.toInt())
        hours   < 24  -> stringResource(R.string.time_hours_ago, hours.toInt())
        days    == 1L -> stringResource(R.string.time_yesterday)
        else          -> stringResource(R.string.time_days_ago, days.toInt())
    }
}