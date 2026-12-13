package com.fostiva.app.ui.playlists

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.data.dao.PlaylistSummary
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.playlistDisplayName
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.util.UiState
import com.fostiva.app.viewmodel.PlaylistViewModel
import com.fostiva.app.ui.common.FostivaBottomSheet

/**
 * Bottom sheet de sélection de playlist(s) pour ajouter une chanson.
 *
 * Fonctionnalités :
 *  - Liste toutes les playlists existantes avec case à cocher.
 *  - Plusieurs playlists sélectionnables simultanément pour une même chanson.
 *  - Bouton "Nouvelle playlist" pour en créer une à la volée et l'ajouter.
 *  - Confirmation via bouton "Ajouter" → appelle [PlaylistViewModel.addSongToPlaylist]
 *    pour chaque playlist cochée.
 *
 * NOUVEAU (actions généralisées) : la version principale prend une LISTE de chansons
 * (sélection multiple, artiste, album, genre). La signature historique à UNE chanson
 * est conservée (surcharge ci-dessous) pour les appelants existants.
 *
 * @param songs      Chansons à ajouter aux playlists.
 * @param sheetState État du sheet (contrôlé par l'appelant).
 * @param onDismiss  Ferme le sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPickerSheet(
    song       : Song,
    sheetState : SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    onDismiss  : () -> Unit,
    viewModel  : PlaylistViewModel = hiltViewModel(),
) = PlaylistPickerSheet(
    songs      = listOf(song),
    sheetState = sheetState,
    onDismiss  = onDismiss,
    viewModel  = viewModel,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPickerSheet(
    songs      : List<Song>,
    sheetState : SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    onDismiss  : () -> Unit,
    viewModel  : PlaylistViewModel = hiltViewModel(),
) {
    val playlistsState by viewModel.playlists.collectAsState()
    val playlists = (playlistsState as? UiState.Success)?.data ?: emptyList()

    // IDs des playlists cochées
    var selectedIds by remember { mutableStateOf(emptySet<Long>()) }

    // Dialog "Nouvelle playlist"
    var showCreateDialog by remember { mutableStateOf(false) }
    var newName          by remember { mutableStateOf("") }

    FostivaBottomSheet(
        name             = "Sélecteur de playlist",
        onDismissRequest = onDismiss,
        sheetState       = sheetState,
    ) {
        // ── En-tête ───────────────────────────────────────────────────────────
        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            Text(
                text  = stringResource(R.string.playlist_picker_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text  = if (songs.size == 1) songs[0].displayTitle else quantityString(R.plurals.count_tracks, songs.size, songs.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(8.dp))
        Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

        // ── Liste des playlists ───────────────────────────────────────────────
        // weight(fill = false) : la liste défile, mais les boutons Annuler / Ajouter restent visibles dessous.
        LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
            // Bouton "Nouvelle playlist" en premier
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showCreateDialog = true }
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                ) {
                    Icon(
                        imageVector        = Icons.Rounded.Add,
                        contentDescription = null,
                        tint               = MaterialTheme.colorScheme.primary,
                        modifier           = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text  = stringResource(R.string.playlist_picker_new),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Divider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color    = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                )
            }

            // Playlists existantes
            items(playlists, key = { it.id }) { playlist ->
                PlaylistPickerRow(
                    playlist   = playlist,
                    isSelected = playlist.id in selectedIds,
                    onToggle   = {
                        selectedIds = if (playlist.id in selectedIds)
                            selectedIds - playlist.id
                        else
                            selectedIds + playlist.id
                    },
                )
            }

            item { Spacer(Modifier.height(16.dp)) }
        }

        // ── Bouton Ajouter ────────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            Spacer(Modifier.width(8.dp))
            TextButton(
                enabled = selectedIds.isNotEmpty(),
                onClick = {
                    selectedIds.forEach { playlistId ->
                        if (songs.size == 1) viewModel.addSongToPlaylist(playlistId, songs[0])
                        else viewModel.addSongsToPlaylist(playlistId, songs.map { it.id })
                    }
                    onDismiss()
                },
            ) {
                Text(
                    text = if (selectedIds.size > 1) stringResource(R.string.playlist_picker_add_count, selectedIds.size)
                    else stringResource(R.string.action_add)
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }

    // ── Dialog création de playlist à la volée ────────────────────────────────
    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false; newName = "" },
            title = { Text(stringResource(R.string.playlists_dialog_new_title)) },
            text = {
                OutlinedTextField(
                    value         = newName,
                    onValueChange = { newName = it },
                    label         = { Text(stringResource(R.string.playlists_dialog_name_label)) },
                    singleLine    = true,
                    modifier      = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        viewModel.createPlaylistAndAdd(newName.trim(), songs)
                        showCreateDialog = false
                        newName = ""
                        onDismiss()
                    },
                ) { Text(stringResource(R.string.playlist_picker_create_and_add)) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false; newName = "" }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

// ─── Ligne playlist avec case à cocher ───────────────────────────────────────

@Composable
private fun PlaylistPickerRow(
    playlist  : PlaylistSummary,
    isSelected: Boolean,
    onToggle  : () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Icon(
            imageVector        = Icons.Rounded.QueueMusic,
            contentDescription = null,
            tint               = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier           = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text  = playlistDisplayName(playlist.name),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text  = quantityString(R.plurals.count_tracks, playlist.songCount, playlist.songCount),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = if (isSelected)
                Icons.Rounded.CheckBox
            else
                Icons.Rounded.CheckBoxOutlineBlank,
            contentDescription = stringResource(if (isSelected) R.string.state_selected else R.string.state_not_selected),
            tint = if (isSelected)
                MaterialTheme.colorScheme.primary
            else
                MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}