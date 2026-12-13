package com.fostiva.app.ui.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fostiva.app.data.model.Song
import com.fostiva.app.util.DurationFormatter

/**
 * FIX #11 — Section stockage local complètement revue.
 *
 * AVANT : n'affichait que des [LocalFolder] (sous-dossiers).
 *   → Les fichiers audio dans un dossier feuille (sans sous-dossiers)
 *     n'apparaissaient jamais → impossible de les lire.
 *
 * APRÈS : affiche [FolderContent] qui contient :
 *   - [FolderContent.subFolders] → dossiers cliquables pour naviguer
 *   - [FolderContent.songs]      → fichiers audio cliquables pour lire
 *
 * À la racine (content == null), affiche la liste [rootFolders] classique.
 *
 * Un bouton "Retour" est affiché quand [canNavigateUp] est true.
 */
@Composable
fun LocalStorageSection(
    rootFolders: List<LocalFolder>,
    currentFolderContent: FolderContent?,
    currentFolderPath: String?,
    canNavigateUp: Boolean,
    onFolderClick: (LocalFolder) -> Unit,
    onSongClick: (Long) -> Unit,
    onNavigateUp: () -> Unit,
    modifier: Modifier = Modifier,
    // Fostiva — DJ IA v3 : affiche un message de découverte tant que la bibliothèque
    // est vide ET que le scan initial est en cours (voir LibraryScanner.isScanning) —
    // évite que l'utilisateur pense que l'app est cassée/vide au premier lancement.
    isScanning: Boolean = false,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 24.dp),
    ) {
        // ── En-tête avec bouton Retour ────────────────────────────────────────
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 8.dp, end = 20.dp, bottom = 4.dp),
        ) {
            if (canNavigateUp) {
                IconButton(onClick = onNavigateUp) {
                    Icon(
                        imageVector        = Icons.Rounded.ArrowBack,
                        contentDescription = "Retour",
                        tint               = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f).padding(start = if (canNavigateUp) 0.dp else 12.dp)) {
                Text(
                    text  = "Stockage local",
                    style = MaterialTheme.typography.titleLarge,
                )
                if (currentFolderPath != null) {
                    Text(
                        text     = currentFolderPath.substringAfterLast('/'),
                        style    = MaterialTheme.typography.labelSmall,
                        color    = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        val content = currentFolderContent

        if (content == null) {
            // ── Vue racine : liste de dossiers root ───────────────────────────
            if (rootFolders.isEmpty()) {
                if (isScanning) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.padding(bottom = 12.dp))
                        Text(
                            text  = "Découverte de la bibliothèque en cours…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        text     = "Aucun dossier détecté.",
                        style    = MaterialTheme.typography.bodyMedium,
                        color    = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    rootFolders.forEach { folder ->
                        FolderRow(folder = folder, onClick = { onFolderClick(folder) })
                    }
                }
            }
        } else {
            // ── Vue dossier ouvert ────────────────────────────────────────────
            val hasSubFolders = content.subFolders.isNotEmpty()
            val hasSongs      = content.songs.isNotEmpty()

            if (!hasSubFolders && !hasSongs) {
                Text(
                    text     = "Dossier vide.",
                    style    = MaterialTheme.typography.bodyMedium,
                    color    = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    // Sous-dossiers en premier
                    content.subFolders.forEach { folder ->
                        FolderRow(folder = folder, onClick = { onFolderClick(folder) })
                    }

                    // Séparateur entre dossiers et fichiers
                    if (hasSubFolders && hasSongs) {
                        Text(
                            text     = "Fichiers audio",
                            style    = MaterialTheme.typography.labelSmall,
                            color    = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                        )
                    }

                    // FIX #11 — Fichiers audio dans ce dossier
                    content.songs.forEach { song ->
                        SongFileRow(
                            song    = song,
                            onClick = { onSongClick(song.id) },
                        )
                    }
                }
            }
        }
    }
}

// ─── Ligne dossier ─────────────────────────────────────────────────────────────

@Composable
private fun FolderRow(folder: LocalFolder, onClick: () -> Unit) {
    Surface(
        shape  = RoundedCornerShape(10.dp),
        color  = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment     = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Icon(
                imageVector        = Icons.Rounded.FolderOpen,
                contentDescription = null,
                tint               = MaterialTheme.colorScheme.primary,
                modifier           = Modifier.size(24.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text     = folder.displayName,
                    style    = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (folder.trackCount > 0) {
                    Text(
                        text  = "${folder.trackCount} piste${if (folder.trackCount > 1) "s" else ""}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(
                imageVector        = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint               = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier           = Modifier.size(20.dp),
            )
        }
    }
}

// ─── Ligne fichier audio (FIX #11) ────────────────────────────────────────────

/**
 * Ligne représentant un fichier audio directement dans le dossier.
 * Moins de détails qu'un [SongListItem] complet (pas d'artwork, pas de ⋮ menu)
 * mais cliquable pour lire.
 */
@Composable
private fun SongFileRow(song: Song, onClick: () -> Unit) {
    Surface(
        shape  = RoundedCornerShape(10.dp),
        color  = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment     = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Icon(
                imageVector        = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint               = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier           = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text     = song.displayTitle,
                    style    = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = buildList {
                    if (song.artist.isNotBlank()) add(song.artist)
                    if (song.format.isNotBlank()) add(song.format.uppercase())
                }.joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(
                        text  = sub,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (song.durationMs > 0) {
                Text(
                    text  = DurationFormatter.format(song.durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ─── Models ────────────────────────────────────────────────────────────────────

data class LocalFolder(
    val path: String,
    val displayName: String,
    val trackCount: Int,
)

/**
 * FIX #11 — Contenu d'un dossier ouvert.
 *
 * @param subFolders Sous-dossiers immédiats (navigation).
 * @param songs      Fichiers audio directement dans ce dossier (lecture).
 */
data class FolderContent(
    val subFolders: List<LocalFolder>,
    val songs: List<Song>,
)