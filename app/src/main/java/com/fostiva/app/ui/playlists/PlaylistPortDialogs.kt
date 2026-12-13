package com.fostiva.app.ui.playlists

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.portability.ExistingChoice
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.viewmodel.PlaylistPortViewModel
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.viewmodel.PlaylistExportFormat
import com.fostiva.app.viewmodel.PortUiState

/**
 * Fostiva — Dialogues de la portabilité des playlists (export, progression, rapport d'import).
 *
 * Même style que les dialogues de [PlaylistsScreen] : [AlertDialog] Material 3, accent [BrandPrimary]
 * (sélection, boutons principaux), textes secondaires en `onSurfaceVariant`, erreurs en `error`.
 */

// ── Choix du format et de la destination ──────────────────────────────────────

@Composable
fun ExportOptionsDialog(
    playlistName: String,
    onDismiss: () -> Unit,
    onSave: (PlaylistExportFormat) -> Unit,
    onShare: (PlaylistExportFormat) -> Unit,
) {
    var format by remember { mutableStateOf(PlaylistExportFormat.PACK) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.playlist_export_title, playlistName)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FormatOption(
                    icon = Icons.Rounded.Archive,
                    title = stringResource(R.string.playlist_export_pack),
                    description = stringResource(R.string.playlist_export_pack_desc),
                    selected = format == PlaylistExportFormat.PACK,
                    onClick = { format = PlaylistExportFormat.PACK },
                )
                FormatOption(
                    icon = Icons.Rounded.Description,
                    title = stringResource(R.string.playlist_export_m3u8),
                    description = stringResource(R.string.playlist_export_m3u8_desc),
                    selected = format == PlaylistExportFormat.M3U8,
                    onClick = { format = PlaylistExportFormat.M3U8 },
                )
                FormatOption(
                    icon = Icons.Rounded.Description,
                    title = stringResource(R.string.playlist_export_xspf),
                    description = stringResource(R.string.playlist_export_xspf_desc),
                    selected = format == PlaylistExportFormat.XSPF,
                    onClick = { format = PlaylistExportFormat.XSPF },
                )
                FormatOption(
                    icon = Icons.Rounded.Description,
                    title = stringResource(R.string.playlist_export_pls),
                    description = stringResource(R.string.playlist_export_pls_desc),
                    selected = format == PlaylistExportFormat.PLS,
                    onClick = { format = PlaylistExportFormat.PLS },
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onSave(format) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_save))
                    }
                    Button(
                        onClick = { onShare(format) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = BrandPrimary, contentColor = Color.Black),
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_share))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun FormatOption(
    icon: ImageVector,
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) BrandPrimary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (selected) BrandPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(title, style = MaterialTheme.typography.titleSmall)
                }
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

// ── Progression (annulable) ───────────────────────────────────────────────────

@Composable
fun PortProgressDialog(state: PortUiState.Working, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = {}, // non fermable par un toucher extérieur : seule l'annulation explicite interrompt
        title = { Text(state.title.asString()) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.total > 0) {
                    LinearProgressIndicator(
                        progress = { (state.done.toFloat() / state.total).coerceIn(0f, 1f) },
                        color = BrandPrimary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(color = BrandPrimary, modifier = Modifier.fillMaxWidth())
                }
                Text(
                    text = if (state.total > 0) stringResource(R.string.playlist_port_progress, state.label.asString(), state.done, state.total) else state.label.asString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } },
    )
}

// ── Question : ajouter aux favoris ? ──────────────────────────────────────────

/**
 * La playlist importée porte un nom qui désigne les favoris : propose d'ajouter ses titres aux favoris plutôt que de créer une
 * deuxième playlist. Fermer le dialogue ou « Annuler » annule l'import.
 */
@Composable
fun AskFavoritesDialog(
    state: PortUiState.AskFavorites,
    onAddToFavorites: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.port_favorites_ask_title)) },
        text = {
            Text(
                text = stringResource(R.string.port_favorites_ask_message, state.playlistName),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onAddToFavorites) {
                    Text(stringResource(R.string.port_favorites_ask_add), color = BrandPrimary)
                }
                TextButton(onClick = onCreatePlaylist) {
                    Text(stringResource(R.string.port_favorites_ask_create))
                }
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } },
    )
}

// ── Question : une playlist de ce nom existe déjà ─────────────────────────────

/**
 * Une playlist locale de même nom existe déjà : l'utilisateur choisit de la mettre à jour (ajouter les titres manquants OU remplacer son
 * contenu par celui de la source) ou de créer une nouvelle playlist. Fermer le dialogue ou « Annuler » annule l'import.
 */
@Composable
fun AskExistingPlaylistDialog(
    state: PortUiState.AskExisting,
    onChoice: (ExistingChoice) -> Unit,
    onCancel: () -> Unit,
) {
    val info = state.info
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.port_existing_ask_title)) },
        text = {
            Text(
                text = stringResource(R.string.port_existing_ask_message, info.existingName, info.existingSongs, info.importedSongs, info.newSongs),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = { onChoice(ExistingChoice.ADD_MISSING) }) {
                    Text(stringResource(R.string.port_existing_ask_add), color = BrandPrimary)
                }
                TextButton(onClick = { onChoice(ExistingChoice.REPLACE) }) {
                    Text(stringResource(R.string.port_existing_ask_replace))
                }
                TextButton(onClick = { onChoice(ExistingChoice.CREATE_NEW) }) {
                    Text(stringResource(R.string.port_favorites_ask_create))
                }
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } },
    )
}

// ── Rapport ───────────────────────────────────────────────────────────────────

@Composable
fun PortResultDialog(
    state: PortUiState.Done,
    onDismiss: () -> Unit,
    onOpenPlaylist: (playlistId: Long, playlistName: String) -> Unit,
) {
    val playlistId = state.playlistId
    val playlistName = state.playlistName
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(state.title.asString()) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = state.message.asString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                if (state.details.isNotEmpty()) {
                    Text(
                        text = state.details.map { it.asString() }.joinToString("\n") { "• $it" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            if (playlistId != null && playlistName != null) {
                TextButton(onClick = { onDismiss(); onOpenPlaylist(playlistId, playlistName) }) {
                    Text(stringResource(R.string.playlist_port_open), color = BrandPrimary)
                }
            } else {
                TextButton(onClick = onDismiss) { Text("OK", color = BrandPrimary) }
            }
        },
        dismissButton = {
            if (playlistId != null && playlistName != null) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
            }
        },
    )
}

// ── Hôte global (monté UNE fois dans FostivaApp) ───────────────────────────────

/**
 * Affiche, par-dessus n'importe quel onglet : la confirmation d'import d'un fichier reçu de l'extérieur
 * (« Ouvrir avec Fostiva »), la progression annulable et le rapport final. Partage la même instance de
 * [PlaylistPortViewModel] que [PlaylistsScreen] (portée activité) : un import lancé depuis l'onglet Playlists
 * et un import venu d'une autre application passent donc par les mêmes dialogues.
 */
@Composable
fun PlaylistPortHost(
    onGoToPlaylists: () -> Unit,
    onOpenPlaylist: (playlistId: Long, playlistName: String) -> Unit,
    viewModel: PlaylistPortViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val incoming by viewModel.incoming.collectAsState()

    incoming?.let { request ->
        AlertDialog(
            onDismissRequest = { viewModel.declineIncoming() },
            title = { Text(stringResource(R.string.playlist_import_title)) },
            text = {
                Text(
                    text = stringResource(R.string.playlist_import_text_dir, request.name ?: stringResource(R.string.playlist_import_unnamed), ShareConfig.RECEIVE_DIR),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = { onGoToPlaylists(); viewModel.acceptIncoming() }) {
                    Text(stringResource(R.string.playlist_import_confirm), color = BrandPrimary)
                }
            },
            dismissButton = { TextButton(onClick = { viewModel.declineIncoming() }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    when (val s = state) {
        is PortUiState.Working -> PortProgressDialog(state = s, onCancel = { viewModel.cancel() })
        is PortUiState.AskFavorites -> AskFavoritesDialog(
            state = s,
            onAddToFavorites = { viewModel.answerFavorites(true) },
            onCreatePlaylist = { viewModel.answerFavorites(false) },
            onCancel = { viewModel.cancel() },
        )
        is PortUiState.AskExisting -> AskExistingPlaylistDialog(
            state = s,
            onChoice = { viewModel.answerExisting(it) },
            onCancel = { viewModel.cancel() },
        )
        is PortUiState.Done -> PortResultDialog(
            state = s,
            onDismiss = { viewModel.dismissResult() },
            onOpenPlaylist = onOpenPlaylist,
        )
        PortUiState.Idle -> Unit
    }
}