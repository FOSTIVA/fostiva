package com.fostiva.app.ui.audio

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.share.ui.ShareOverlayController
import com.fostiva.app.share.ui.components.ShareTransferIcon
import com.fostiva.app.util.DurationFormatter
import kotlinx.coroutines.launch

/**
 * Fostiva — Actions GÉNÉRALISÉES : les mêmes que celles d'une chanson (⋮), appliquées à
 * un groupe de chansons — une sélection multiple, un artiste, un album ou un genre.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * Réutilise tel quel le squelette de [SongContextMenu] ([ContextMenuSheet],
 * [ContextMenuItem]…) : MÊME affichage que les trois petits points d'une chanson.
 * Différences voulues par rapport à une chanson seule :
 *  - pas de "Voir l'artiste" / "Voir l'album" (un groupe n'a pas UN artiste/album) ;
 *  - "Informations complètes" = généralités sur le groupe ([GroupInfoDialog]) ;
 *  - favoris : si TOUT le groupe est déjà favori → "Retirer des favoris", sinon
 *    "Ajouter aux favoris" (n'ajoute que ceux qui ne le sont pas encore).
 */

/** Le groupe sur lequel agir. [onActionDone] est appelé après une action (ex. : quitter le mode sélection). */
data class GroupRequest(
    val title: String,
    val songs: List<Song>,
    val subtitle: String? = null,
    val onActionDone: () -> Unit = {},
    // AJOUT (historique de recherche) : ce que ce groupe représente (artiste / album / genre) ; null pour une sélection
    // multiple. Sert à enregistrer une recherche réussie quand « Ajouter à la file de lecture » est choisi.
    val searchTarget: SearchTarget? = null,
)

/**
 * Callbacks d'action, valables pour UNE ou PLUSIEURS chansons. Construit une seule fois
 * par FostivaApp (ui/FostivaApp.kt) puis transmis aux écrans — [Stable] pour éviter de
 * recomposer les listes à chaque tick de progression de lecture.
 */
@Stable
class SongActions(
    val onAddToQueue: (List<Song>) -> Unit,
    val onAddToPlaylist: (List<Song>) -> Unit,
    val onSetFavourite: (songs: List<Song>, makeFavourite: Boolean) -> Unit,
    val onShare: (List<Song>) -> Unit,
)

/**
 * Affiche (si [request] != null) le menu d'actions de groupe en bottom sheet.
 * Gère lui-même son SheetState et sa fermeture : l'appelant n'a qu'à fournir
 * [request] et remettre son état à null dans [onClose].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupMenuHost(
    request: GroupRequest?,
    actions: SongActions,
    favouriteIds: Set<Long>,
    onClose: () -> Unit,
    // AJOUT : non null UNIQUEMENT dans l'écran d'une playlist → ligne « Retirer de la playlist ».
    onRemoveFromPlaylist: ((List<Song>) -> Unit)? = null,
    // AJOUT : non null UNIQUEMENT dans la file de lecture → ligne « Retirer de la file » (et « Ajouter à la file » masqué).
    onRemoveFromQueue: ((List<Song>) -> Unit)? = null,
    // AJOUT : non null UNIQUEMENT dans l'historique de recherche → ligne « Retirer de l'historique de recherche ».
    onRemoveFromSearchHistory: ((List<Song>) -> Unit)? = null,
) {
    if (request == null) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val log = LocalUiLog.current
    // AJOUT (historique de recherche) : null hors de la page Audio → aucun enregistrement.
    val searchRecorder = LocalSearchSuccess.current
    var showInfo by remember(request) { mutableStateOf(false) }

    val songs = request.songs
    val allFavourite = songs.isNotEmpty() && songs.all { it.id in favouriteIds }
    val summary = "${songs.size} titre(s)"

    LaunchedEffect(request) {
        log(
            "Menu groupe",
            "ouverture — « ${request.title} » : ${songs.size} chanson(s), " +
                    "${songs.count { it.id in favouriteIds }} déjà favorite(s) — " +
                    "ids=${songs.take(15).joinToString(",") { it.id.toString() }}" +
                    if (songs.size > 15) ",… (+${songs.size - 15})" else "",
        )
    }

    val openMetadataEditor = LocalMetadataEditor.current
    // AJOUT (suppression de fichiers audio) : page de confirmation + dialogue système dans SongDeletionHost (FostivaApp).
    val deleteSongs = LocalSongDeleter.current
    val close: () -> Unit = { scope.launch { sheetState.hide() }.invokeOnCompletion { onClose() } }

    /** Journalise, exécute, signale "action faite" (fin de sélection…), ferme. */
    fun act(name: String, block: () -> Unit) {
        log("Menu groupe", "action « $name » sur « ${request.title} » ($summary)")
        block()
        request.onActionDone()
        close()
    }

    ContextMenuSheet(
        title = request.title,
        subtitle = request.subtitle ?: defaultSubtitle(songs),
        sheetState = sheetState,
        onDismiss = {
            log("Menu groupe", "fermeture sans action — « ${request.title} »")
            close()
        },
    ) {
        // Dans la file de lecture, « Ajouter à la file » n'a aucun sens : on le remplace par « Retirer de la file ».
        if (onRemoveFromQueue == null) {
            ContextMenuItem(
                icon = Icons.Rounded.QueueMusic,
                label = stringResource(R.string.song_menu_add_to_queue),
                onClick = {
                    act("file de lecture") {
                        searchRecorder?.group(request.searchTarget, songs.size, "menu d'actions › file de lecture")
                        actions.onAddToQueue(songs)
                    }
                },
            )
        }
        if (onRemoveFromQueue != null) {
            ContextMenuItem(
                icon = Icons.Rounded.PlaylistRemove,
                label = stringResource(R.string.song_menu_remove_from_queue),
                onClick = { act("retirer de la file de lecture") { onRemoveFromQueue(songs) } },
            )
        }
        if (onRemoveFromSearchHistory != null) {
            ContextMenuItem(
                icon = Icons.Rounded.Close,
                label = stringResource(R.string.song_menu_remove_from_search_history),
                onClick = { act("retirer de l'historique de recherche") { onRemoveFromSearchHistory(songs) } },
            )
        }
        ContextMenuItem(
            icon = Icons.Rounded.PlaylistAdd,
            label = stringResource(R.string.song_menu_add_to_playlist),
            onClick = { act("playlist") { actions.onAddToPlaylist(songs) } },
        )
        if (onRemoveFromPlaylist != null) {
            ContextMenuItem(
                icon = Icons.Rounded.PlaylistRemove,
                label = stringResource(R.string.song_menu_remove_from_playlist),
                onClick = { act("retirer de la playlist") { onRemoveFromPlaylist(songs) } },
            )
        }
        ContextMenuItem(
            icon = if (allFavourite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            label = stringResource(if (allFavourite) R.string.song_menu_remove_favorite else R.string.song_menu_add_favorite),
            tint = if (allFavourite) MaterialTheme.colorScheme.primary else null,
            onClick = {
                act(if (allFavourite) "retirer des favoris" else "ajouter aux favoris") {
                    actions.onSetFavourite(songs, !allFavourite)
                }
            },
        )

        ContextMenuDivider()

        ContextMenuItem(
            icon = Icons.Rounded.Info,
            label = stringResource(R.string.song_menu_full_info),
            // Le dialogue vit DANS ce composable : on ne ferme pas le menu avant de l'afficher.
            onClick = {
                log("Menu groupe", "action « informations » sur « ${request.title} » ($summary)")
                showInfo = true
            },
        )
        // AJOUT (métadonnées) : édition groupée (champs communs/différents, voir MetadataEditorScreen).
        ContextMenuItem(
            icon = Icons.Rounded.Edit,
            label = stringResource(R.string.song_menu_edit_metadata),
            onClick = { act("modifier les métadonnées") { openMetadataEditor(songs) } },
        )
        ContextMenuItem(
            icon = Icons.Rounded.Share,
            label = stringResource(R.string.song_menu_share),
            onClick = { act("partager") { actions.onShare(songs) } },
        )
        ContextMenuItem(
            icon = ShareTransferIcon,
            label = stringResource(R.string.song_menu_share_fostiva),
            onClick = { act("partager via Fostiva") { ShareOverlayController.open(context, songs) } },
        )
        // AJOUT (suppression de fichiers audio) : sélection, artiste, album, genre… — même action que pour une piste.
        ContextMenuItem(
            icon = Icons.Rounded.DeleteOutline,
            label = if (songs.size > 1) stringResource(R.string.song_menu_delete_count, songs.size) else stringResource(R.string.song_menu_delete),
            destructive = true,
            onClick = { act("supprimer les fichiers (${songs.size})") { deleteSongs(songs) } },
        )
    }

    if (showInfo) {
        GroupInfoDialog(
            title = request.title,
            songs = songs,
            favouriteCount = songs.count { it.id in favouriteIds },
            onDismiss = {
                showInfo = false
                close()
            },
        )
    }
}

@Composable
private fun defaultSubtitle(songs: List<Song>): String {
    val n = songs.size
    val total = DurationFormatter.format(songs.sumOf { it.durationMs })
    return stringResource(R.string.group_menu_tracks_and_duration, quantityString(R.plurals.count_tracks, n, n), total)
}

// ─── Informations générales sur le groupe ─────────────────────────────────────

@Composable
private fun GroupInfoDialog(
    title: String,
    songs: List<Song>,
    favouriteCount: Int,
    onDismiss: () -> Unit,
) {
    val artists = songs.map { it.artist.ifBlank { stringResource(R.string.unknown_artist) } }.distinct()
    val albums = songs.map { "${it.album}|${it.artist}" }.distinct()
    val genres = songs.map { it.genre.ifBlank { stringResource(R.string.unknown_genre) } }.distinct()
    val formats = songs.map { it.format.uppercase() }.filter { it.isNotBlank() }.distinct()
    val years = songs.map { it.year }.filter { it > 0 }
    val totalSize = songs.sumOf { it.fileSizeBytes }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
        title = { Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                InfoRow(stringResource(R.string.group_menu_stat_tracks), songs.size.toString())
                InfoRow(stringResource(R.string.group_menu_stat_duration), DurationFormatter.format(songs.sumOf { it.durationMs }))
                if (totalSize > 0) InfoRow(stringResource(R.string.group_menu_stat_size), formatSize(totalSize))
                Divider(modifier = Modifier.padding(vertical = 6.dp))
                InfoRow(stringResource(R.string.group_menu_stat_artists), summarize(artists))
                InfoRow(stringResource(R.string.group_menu_stat_albums), albums.size.toString())
                InfoRow(stringResource(R.string.group_menu_stat_genres), summarize(genres))
                if (years.isNotEmpty()) {
                    val min = years.min()
                    val max = years.max()
                    InfoRow(stringResource(R.string.group_menu_stat_years), if (min == max) "$min" else "$min – $max")
                }
                if (formats.isNotEmpty()) InfoRow(stringResource(R.string.group_menu_stat_formats), formats.joinToString(", "))
                Divider(modifier = Modifier.padding(vertical = 6.dp))
                InfoRow(stringResource(R.string.group_menu_stat_favorites), "$favouriteCount / ${songs.size}")
            }
        },
    )
}

/** Un seul élément → son nom ; jusqu'à 3 → la liste ; au-delà → le nombre. */
@Composable
private fun summarize(values: List<String>): String = when {
    values.size == 1 -> values[0]
    values.size <= 3 -> values.joinToString(", ")
    else -> stringResource(R.string.group_menu_stat_different, values.size)
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun formatSize(bytes: Long): String = when {
    bytes >= 1_048_576L -> stringResource(R.string.size_megabytes, bytes / 1_048_576.0)
    bytes >= 1_024L     -> stringResource(R.string.size_kilobytes, bytes / 1_024.0)
    else                -> stringResource(R.string.size_bytes, bytes)
}