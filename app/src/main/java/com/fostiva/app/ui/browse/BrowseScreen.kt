package com.fostiva.app.ui.browse

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.viewmodel.BrowseViewModel

/**
 * Écran principal de l'onglet Parcourir.
 *
 * Sections (haut → bas) :
 *  1. [FavoritesSection]      — carrousel horizontal des pistes favorites.
 *  2. [LocalStorageSection]   — arborescence locale (SAF / MediaStore).
 *  3. [NetworkStorageSection] — serveurs NAS / UPnP (Phase 5, masqué si vide).
 *
 * FIX #11 — [LocalStorageSection] reçoit maintenant [FolderContent] en plus
 * de la liste de dossiers racine, pour afficher aussi les fichiers audio
 * directement présents dans un dossier feuille.
 *
 * @param onPlaySong  Lance la lecture par ID de piste et navigue vers le Player.
 */
@Composable
fun BrowseScreen(
    onPlaySong : (Long) -> Unit,
    modifier   : Modifier = Modifier,
    viewModel  : BrowseViewModel = hiltViewModel(),
) {
    val favourites           by viewModel.favourites.collectAsState()
    val localFolders         by viewModel.localFolders.collectAsState()
    val currentFolderContent by viewModel.currentFolderContent.collectAsState()
    val currentFolderPath    by viewModel.currentFolderPath.collectAsState()
    val canNavigateUp        by viewModel.canNavigateUp.collectAsState()
    val networkServers       by viewModel.networkServers.collectAsState()
    val isScanning           by viewModel.isScanning.collectAsState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            text     = "Parcourir",
            style    = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
        )

        FavoritesSection(
            favourites = favourites,
            onPlaySong = onPlaySong,
        )

        // FIX #11 — LocalStorageSection mise à jour pour afficher dossiers + fichiers
        LocalStorageSection(
            rootFolders          = localFolders,
            currentFolderContent = currentFolderContent,
            currentFolderPath    = currentFolderPath,
            canNavigateUp        = canNavigateUp,
            onFolderClick        = viewModel::openFolder,
            onSongClick          = onPlaySong,
            onNavigateUp         = viewModel::navigateUp,
            isScanning           = isScanning,
        )

        NetworkStorageSection(
            servers       = networkServers,
            onServerClick = viewModel::browseServer,
            onSongClick   = onPlaySong,
        )
    }
}