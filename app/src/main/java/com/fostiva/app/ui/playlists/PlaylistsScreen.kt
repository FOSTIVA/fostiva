package com.fostiva.app.ui.playlists

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.ui.tutorial.TutorialTarget
import com.fostiva.app.ui.tutorial.tutorialTarget
import com.fostiva.app.R
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.util.UiState
import com.fostiva.app.share.ui.ShareOverlayController
import com.fostiva.app.viewmodel.PlaylistExportFormat
import com.fostiva.app.viewmodel.PlaylistPortViewModel
import com.fostiva.app.viewmodel.PlaylistViewModel

/**
 * Root composable for the **Playlists** tab (third tab in the bottom nav).
 *
 * FIX — playlists est UiState<List<PlaylistSummary>>, pas une List directe.
 *   On extrait la liste via (playlists as? UiState.Success)?.data et on
 *   gère les états Loading / Error / Success séparément.
 *
 * CORRECTIF (portabilité RGPD) — import / export de playlists :
 *   - menu ⋮ de la barre du haut → « Importer une playlist » (M3U ou pack ZIP Fostiva, via le sélecteur Android) ;
 *   - menu ⋮ d'une carte → « Exporter / partager… » : choix pack ZIP (playlist + musiques) ou liste M3U,
 *     puis « Enregistrer » (sélecteur Android) ou « Partager » (feuille de partage Android) ;
 *   - menu ⋮ de la page → « Créer depuis un dossier » ; menu ⋮ d'une carte → « Partager via Fostiva » (la playlist
 *     voyage avec les titres, voir ShareOverlayController.openPlaylist) ;
 *   - progression annulable et rapport final : [PlaylistPortHost] (monté dans FostivaApp) ; tout est journalisé (PORT).
 *   L'ancien callback d'export ne sauvegardait rien (`{ _ -> }`) ; l'ancien bouton d'import n'existait pas.
 *
 * FIX — PlaylistCard accepte désormais PlaylistSummary directement
 *   (voir PlaylistCard.kt corrigé) pour éviter une conversion inutile.
 *
 * FIX — signatures des méthodes VM :
 *   renamePlaylist(id) → dialog de renommage avec saisie du nom
 *   duplicatePlaylist(id) → dialog de duplication avec saisie du nom
 *   deletePlaylist(id) → deletePlaylist(id, name)
 *   exportM3u(id) (ancien) → [PlaylistPortViewModel.exportToUri] / [PlaylistPortViewModel.exportAndShare]
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistsScreen(
    onOpenPlaylist: (playlistId: Long, playlistName: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PlaylistViewModel = hiltViewModel(),
    portViewModel: PlaylistPortViewModel = hiltViewModel(),
) {
    val playlistsState by viewModel.playlists.collectAsState()

    // FIX : extraire la liste depuis UiState
    val playlistList = (playlistsState as? UiState.Success)?.data ?: emptyList()

    var showCreateDialog  by remember { mutableStateOf(false) }
    var newPlaylistName   by remember { mutableStateOf("") }

    // Dialogs de renommage / duplication (nécessitent une saisie de nom)
    var renameTargetId    by remember { mutableStateOf<Long?>(null) }
    var renameTargetName  by remember { mutableStateOf("") }
    var duplicateTargetId by remember { mutableStateOf<Long?>(null) }
    var duplicateName     by remember { mutableStateOf("") }

    // ── Portabilité : export / import ──────────────────────────────────────────
    val context = LocalContext.current
    var exportTarget by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var pendingSave  by remember { mutableStateOf<Triple<Long, String, PlaylistExportFormat>?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        portViewModel.importFrom(uri)
    }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        portViewModel.importFolder(uri)
    }
    // CreateDocument fixe son type MIME à la construction : un lanceur par format d'export.
    val onSaved: (Uri?) -> Unit = { uri ->
        pendingSave?.let { (id, name, format) -> portViewModel.exportToUri(id, name, format, uri) }
        pendingSave = null
    }
    val saveLaunchers = mapOf(
        PlaylistExportFormat.PACK to rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PlaylistExportFormat.PACK.mime), onSaved),
        PlaylistExportFormat.M3U8 to rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PlaylistExportFormat.M3U8.mime), onSaved),
        PlaylistExportFormat.XSPF to rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PlaylistExportFormat.XSPF.mime), onSaved),
        PlaylistExportFormat.PLS to rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PlaylistExportFormat.PLS.mime), onSaved),
    )

    // Feuille de partage : ouverte dès que le fichier temporaire est prêt.
    LaunchedEffect(Unit) {
        portViewModel.shareRequests.collect { intent ->
            val failure = runCatching { context.startActivity(Intent.createChooser(intent, context.getString(R.string.playlists_share_cd))) }
                .exceptionOrNull()
            portViewModel.onShareChooserResult(failure?.let { it.message ?: it.javaClass.simpleName })
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nav_playlists)) },
                actions = {
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more_options))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.playlists_import)) },
                                leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    portViewModel.logUi("menu ⋮ de la page → Importer une playlist : ouverture du sélecteur de fichier")
                                    importLauncher.launch(arrayOf("*/*"))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.playlists_create_from_folder)) },
                                leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    portViewModel.logUi("menu ⋮ de la page → Créer depuis un dossier : ouverture du sélecteur de dossier")
                                    folderLauncher.launch(null)
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text(stringResource(R.string.playlists_new)) },
                icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                onClick = { showCreateDialog = true },
                containerColor = BrandPrimary,
                contentColor = Color.Black,
                modifier = Modifier.tutorialTarget(TutorialTarget.PLAYLISTS_NEW),
            )
        },
        modifier = modifier,
    ) { innerPadding ->

        when (playlistsState) {
            is UiState.Loading -> {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                ) {
                    Text(stringResource(R.string.action_loading), style = MaterialTheme.typography.bodyMedium)
                }
            }

            is UiState.Error -> {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                ) {
                    Text(
                        text = stringResource(R.string.playlists_error, (playlistsState as UiState.Error).message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            is UiState.Success -> {
                // FIX : isEmpty() sur UiState → sur la liste extraite
                if (playlistList.isEmpty()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(32.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.playlists_empty_title),
                                style = MaterialTheme.typography.headlineSmall,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.playlists_empty_text),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = innerPadding.calculateTopPadding() + 8.dp,
                            bottom = innerPadding.calculateBottomPadding() + 88.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        // FIX : playlist est PlaylistSummary, pas Playlist
                        items(playlistList, key = { it.id }) { playlist ->
                            PlaylistCard(
                                playlist  = playlist,
                                onClick   = { onOpenPlaylist(playlist.id, playlist.name) },
                                // FIX : renamePlaylist(id, name) → dialog pour saisir le nom
                                onRename  = {
                                    renameTargetId   = playlist.id
                                    renameTargetName = playlist.name
                                },
                                // FIX : duplicatePlaylist(id, name) → dialog pour saisir le nom
                                onDuplicate = {
                                    duplicateTargetId = playlist.id
                                    duplicateName     = context.getString(R.string.playlists_copy_name, playlist.name)
                                },
                                // FIX : deletePlaylist(id, name) — name requis pour l'event
                                onDelete  = {
                                    viewModel.deletePlaylist(playlist.id, playlist.name)
                                },
                                // Export / partage : dialogue de choix du format et de la destination
                                onExport = {
                                    portViewModel.logUi("menu ⋮ de « ${playlist.name} » (id=${playlist.id}) → Exporter / partager")
                                    exportTarget = playlist.id to playlist.name
                                },
                                // Partage direct Fostiva → Fostiva : la playlist voyage avec les titres, sans ZIP
                                onShareViaFostiva = {
                                    portViewModel.logUi("menu ⋮ de « ${playlist.name} » (id=${playlist.id}) → Partager via Fostiva")
                                    ShareOverlayController.openPlaylist(context, playlist.id, playlist.name)
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    // ── Create playlist dialog ─────────────────────────────────────────────────
    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false; newPlaylistName = "" },
            title = { Text(stringResource(R.string.playlists_dialog_new_title)) },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    label = { Text(stringResource(R.string.playlists_dialog_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newPlaylistName.isNotBlank()) {
                            viewModel.createPlaylist(newPlaylistName.trim())
                            showCreateDialog = false
                            newPlaylistName  = ""
                        }
                    },
                ) { Text(stringResource(R.string.action_create)) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false; newPlaylistName = "" }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    // ── Rename dialog ──────────────────────────────────────────────────────────
    if (renameTargetId != null) {
        AlertDialog(
            onDismissRequest = { renameTargetId = null },
            title = { Text(stringResource(R.string.action_rename)) },
            text = {
                OutlinedTextField(
                    value = renameTargetName,
                    onValueChange = { renameTargetName = it },
                    label = { Text(stringResource(R.string.playlists_dialog_new_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        renameTargetId?.let {
                            viewModel.renamePlaylist(it, renameTargetName.trim())
                        }
                        renameTargetId = null
                    },
                ) { Text(stringResource(R.string.action_rename)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTargetId = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    // ── Duplicate dialog ───────────────────────────────────────────────────────
    if (duplicateTargetId != null) {
        AlertDialog(
            onDismissRequest = { duplicateTargetId = null },
            title = { Text(stringResource(R.string.playlist_card_duplicate)) },
            text = {
                OutlinedTextField(
                    value = duplicateName,
                    onValueChange = { duplicateName = it },
                    label = { Text(stringResource(R.string.playlists_dialog_copy_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        duplicateTargetId?.let {
                            viewModel.duplicatePlaylist(it, duplicateName.trim())
                        }
                        duplicateTargetId = null
                    },
                ) { Text(stringResource(R.string.playlist_card_duplicate)) }
            },
            dismissButton = {
                TextButton(onClick = { duplicateTargetId = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    // ── Portabilité : choix du format et de la destination ────────────────────
    exportTarget?.let { (id, name) ->
        ExportOptionsDialog(
            playlistName = name,
            onDismiss = {
                portViewModel.logUi("dialogue d'export de « $name » fermé sans choix")
                exportTarget = null
            },
            onSave = { format ->
                portViewModel.logUi("export de « $name » : format ${format.name}, destination = Enregistrer")
                pendingSave = Triple(id, name, format)
                exportTarget = null
                val fileName = portViewModel.fileNameFor(name, format)
                saveLaunchers.getValue(format).launch(fileName)
            },
            onShare = { format ->
                portViewModel.logUi("export de « $name » : format ${format.name}, destination = Partager")
                exportTarget = null
                portViewModel.exportAndShare(id, name, format)
            },
        )
    }
}