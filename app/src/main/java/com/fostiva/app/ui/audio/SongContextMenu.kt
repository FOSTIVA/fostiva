package com.fostiva.app.ui.audio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.share.ui.ShareOverlayController
import com.fostiva.app.share.ui.components.ShareTransferIcon
import com.fostiva.app.ui.common.FostivaBottomSheet

/**
 * Bottom sheet context menu shown when the user taps ⋮ on a [SongListItem].
 *
 * Actions available:
 *  - Add to play queue
 *  - Add to playlist / New playlist
 *  - Toggle favourite
 *  - Song info (full metadata)
 *  - Go to artist
 *  - Go to album
 *  - Share file
 *  - Share via Fostiva
 *
 * ════════════════════════════════════════════════════════════════════
 * REFACTOR (actions généralisées à une sélection / un artiste / un album / un genre)
 * ════════════════════════════════════════════════════════════════════
 * L'API de [SongContextMenu] est INCHANGÉE (PlaylistDetailScreen, etc. continuent
 * de l'appeler tel quel). Le squelette visuel — en-tête + séparateurs + lignes
 * d'action — est extrait en [ContextMenuSheet] / [ContextMenuItem] /
 * [ContextMenuDivider] (internal) pour être réutilisé à l'identique par
 * [GroupMenuHost] (même affichage que les trois petits points d'une chanson).
 * Chaque action est désormais journalisée (fichier de logs commun, catégorie UI).
 *
 * @param song          The song this menu refers to.
 * @param sheetState    Caller-controlled [SheetState] for show/hide.
 * @param isFavourite   Current favourite state of the song.
 * @param onDismiss     Called when the sheet should be hidden.
 * @param onAddToQueue  Adds song to the current play queue.
 * @param onAddToPlaylist Opens the playlist picker.
 * @param onToggleFavourite Toggles the favourite flag via [PlayerViewModel].
 * @param onGoToArtist  Navigates to the artist sub-screen in [AudioScreen].
 * @param onGoToAlbum   Navigates to the album sub-screen in [AudioScreen].
 * @param onShare       Triggers the Android share sheet.
 * @param onShowInfo    Opens the song info dialog (full ID3 metadata).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongContextMenu(
    song: Song,
    sheetState: SheetState,
    isFavourite: Boolean,
    onDismiss: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onToggleFavourite: () -> Unit,
    onGoToArtist: () -> Unit,
    onGoToAlbum: () -> Unit,
    onShare: () -> Unit,
    onShowInfo: () -> Unit,
    // AJOUT : non null UNIQUEMENT dans l'écran d'une playlist → ligne « Retirer de la playlist ».
    onRemoveFromPlaylist: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val log = LocalUiLog.current
    // AJOUT (métadonnées) : l'éditeur vit dans MetadataEditHost (FostivaApp) ; ce menu ne fait que le déclencher.
    val openMetadataEditor = LocalMetadataEditor.current
    // AJOUT (suppression de fichiers audio) : la page de confirmation et le dialogue système vivent dans SongDeletionHost (FostivaApp).
    val deleteSongs = LocalSongDeleter.current
    val label = "'${song.displayTitle.take(40)}' (id=${song.id})"

    LaunchedEffect(song.id) { log("Menu piste", "ouverture du menu ⋮ pour $label (favori=$isFavourite)") }

    /** Journalise l'action, l'exécute, puis ferme le menu. */
    fun act(name: String, block: () -> Unit) {
        log("Menu piste", "action « $name » sur $label")
        block()
        onDismiss()
    }

    ContextMenuSheet(
        title = song.title,
        subtitle = stringResource(R.string.audio_artist_summary, song.artist, song.album),
        sheetState = sheetState,
        onDismiss = onDismiss,
    ) {
        ContextMenuItem(
            icon = Icons.Rounded.QueueMusic,
            label = stringResource(R.string.song_menu_add_to_queue),
            onClick = { act("file de lecture", onAddToQueue) },
        )
        ContextMenuItem(
            icon = Icons.Rounded.PlaylistAdd,
            label = stringResource(R.string.song_menu_add_to_playlist),
            onClick = { act("playlist", onAddToPlaylist) },
        )

        if (onRemoveFromPlaylist != null) {
            ContextMenuItem(
                icon = Icons.Rounded.PlaylistRemove,
                label = stringResource(R.string.song_menu_remove_from_playlist),
                onClick = { act("retirer de la playlist", onRemoveFromPlaylist) },
            )
        }
        ContextMenuItem(
            icon = if (isFavourite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            label = stringResource(if (isFavourite) R.string.song_menu_remove_favorite else R.string.song_menu_add_favorite),
            tint = if (isFavourite) MaterialTheme.colorScheme.primary else null,
            onClick = { act(if (isFavourite) "retirer des favoris" else "ajouter aux favoris", onToggleFavourite) },
        )

        ContextMenuDivider()

        ContextMenuItem(
            icon = Icons.Rounded.Person,
            label = stringResource(R.string.song_menu_view_artist),
            onClick = { act("voir l'artiste", onGoToArtist) },
        )
        ContextMenuItem(
            icon = Icons.Rounded.Album,
            label = stringResource(R.string.song_menu_view_album),
            onClick = { act("voir l'album", onGoToAlbum) },
        )

        ContextMenuDivider()

        ContextMenuItem(
            icon = Icons.Rounded.Info,
            label = stringResource(R.string.song_menu_full_info),
            onClick = { act("informations complètes", onShowInfo) },
        )
        ContextMenuItem(
            icon = Icons.Rounded.Edit,
            label = stringResource(R.string.song_menu_edit_metadata),
            onClick = { act("modifier les métadonnées") { openMetadataEditor(listOf(song)) } },
        )
        ContextMenuItem(
            icon = Icons.Rounded.Share,
            label = stringResource(R.string.song_menu_share),
            onClick = { act("partager", onShare) },
        )
        ContextMenuItem(
            icon = ShareTransferIcon,
            label = stringResource(R.string.song_menu_share_fostiva),
            onClick = { act("partager via Fostiva") { ShareOverlayController.open(context, listOf(song)) } },
        )
        // AJOUT (suppression de fichiers audio) : action destructive, en dernier et en rouge.
        ContextMenuItem(
            icon = Icons.Rounded.DeleteOutline,
            label = stringResource(R.string.song_menu_delete),
            destructive = true,
            onClick = { act("supprimer le fichier") { deleteSongs(listOf(song)) } },
        )
    }
}

// ─── Squelette partagé (chanson seule ET groupes) ─────────────────────────────

/**
 * Bottom sheet standard : en-tête (titre + sous-titre), séparateur, lignes d'action
 * fournies par [content] (défilantes si la hauteur max de [FostivaBottomSheet] est atteinte), marge basse. Utilisé par [SongContextMenu] et [GroupMenuHost].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContextMenuSheet(
    title: String,
    subtitle: String,
    sheetState: SheetState,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    FostivaBottomSheet(
        name = "Menu · $title",
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        // ── Header ─────────────────────────────────────────────────────────────
        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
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

        Spacer(modifier = Modifier.height(12.dp))
        Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

        // ── Actions ────────────────────────────────────────────────────────────
        // L'en-tête reste fixe ; seules les actions défilent si la feuille atteint sa hauteur max.
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            content()
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
internal fun ContextMenuDivider() {
    Divider(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
    )
}

@Composable
internal fun ContextMenuItem(
    icon: ImageVector,
    label: String,
    tint: Color? = null,
    /** AJOUT (suppression) : action irréversible → icône et libellé en rouge (couleur d'erreur du thème). */
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (destructive) MaterialTheme.colorScheme.error else tint ?: MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}