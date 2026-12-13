package com.fostiva.app.ui.audio

import android.app.Activity
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.ui.common.FostivaBottomSheet
import com.fostiva.app.viewmodel.SongDeletionViewModel
import kotlinx.coroutines.launch

/**
 * Point d'entrée « Supprimer de mon téléphone » pour TOUS les menus ⋮ (piste, sélection, artiste, album…).
 * Fourni une fois par FostivaApp — même principe que [LocalMetadataEditor] : aucun menu n'a besoin d'un nouveau
 * paramètre, et le menu peut se refermer sans fermer la confirmation (qui vit dans [SongDeletionHost]).
 */
val LocalSongDeleter = staticCompositionLocalOf<(List<Song>) -> Unit> { {} }

/**
 * Fostiva — Hôte global de la suppression de fichiers audio (placé une fois dans FostivaApp).
 *
 * NOUVEAU FICHIER. Affiche, selon l'état du [SongDeletionViewModel] :
 *  - un message bloquant (téléphone trop ancien) ;
 *  - la page de confirmation Fostiva (désactivable dans Préférences › Bibliothèque) ;
 *  - le dialogue système d'autorisation (MediaStore.createDeleteRequest, Android 11+) — toujours affiché ;
 *  - un court indicateur de progression, puis un bilan s'il y a des échecs ;
 *  - des Toasts (« Chanson supprimée », « Suppression annulée »…).
 */
@Composable
fun SongDeletionHost(viewModel: SongDeletionViewModel) {
    val context = LocalContext.current
    val pending by viewModel.pending.collectAsState()
    val blocker by viewModel.blocker.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val grant by viewModel.grantRequest.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.events.collect { Toast.makeText(context, it.asString(context), Toast.LENGTH_LONG).show() }
    }

    // ── Autorisation système de suppression ──────────────────────────────────
    var launchedGrantId by rememberSaveable { mutableStateOf(-1L) }
    val grantLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.logUi("Autorisation", "résultat du dialogue système : resultCode=${result.resultCode}")
        viewModel.onGrantResult(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(grant?.id) {
        val g = grant ?: return@LaunchedEffect
        if (g.id == launchedGrantId) return@LaunchedEffect
        launchedGrantId = g.id
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw IllegalStateException("createDeleteRequest nécessite Android 11")
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, g.uris)
            viewModel.logUi("Autorisation", "dialogue système ouvert pour ${g.uris.size} fichier(s)")
            grantLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } catch (t: Throwable) {
            viewModel.onGrantError(t)
        }
    }

    // ── Message bloquant ─────────────────────────────────────────────────────
    blocker?.let { message ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissBlocker() },
            title = { Text(stringResource(R.string.delete_failed_title)) },
            text = { Text(message.asString()) },
            confirmButton = { TextButton(onClick = { viewModel.dismissBlocker() }) { Text(stringResource(R.string.action_ok)) } },
        )
    }

    // ── Page de confirmation Fostiva ──────────────────────────────────────────
    pending?.let { req ->
        DeleteConfirmationSheet(
            songs = req.songs,
            onConfirm = { viewModel.confirm() },
            onCancel = { viewModel.cancel() },
            onLog = viewModel::logUi,
        )
    }

    // ── Progression / bilan ──────────────────────────────────────────────────
    progress?.let { p ->
        if (!p.finished) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text(stringResource(R.string.delete_progress_title)) },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BusySpinner()
                        Spacer(Modifier.width(16.dp))
                        Text(p.phase, style = MaterialTheme.typography.bodyMedium)
                    }
                },
                confirmButton = {},
            )
        } else {
            AlertDialog(
                onDismissRequest = { viewModel.dismissProgress() },
                title = { Text(stringResource(if (p.deleted > 0) R.string.delete_done_with_problems_title else R.string.delete_failed_title)) },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        if (p.deleted > 0) Text(stringResource(R.string.delete_done_count, p.deleted), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.delete_problems),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = if (p.deleted > 0) 8.dp else 0.dp),
                        )
                        p.failures.forEach { Text("• ${it.asString()}", style = MaterialTheme.typography.bodySmall) }
                    }
                },
                confirmButton = { TextButton(onClick = { viewModel.dismissProgress() }) { Text(stringResource(R.string.action_ok)) } },
            )
        }
    }
}

/**
 * Page de confirmation : icône corbeille dans une pastille rouge douce, titre, avertissement « irréversible »,
 * aperçu des premières chansons concernées, puis deux boutons — « Annuler » (par défaut, neutre) et
 * « Supprimer » (rouge). Même squelette que les autres panneaux ([FostivaBottomSheet]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeleteConfirmationSheet(
    songs: List<Song>,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onLog: (String, String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val many = songs.size > 1

    LaunchedEffect(Unit) { onLog("Confirmation", "page de confirmation affichée pour ${songs.size} chanson(s)") }

    fun closeThen(action: () -> Unit) {
        scope.launch { sheetState.hide() }.invokeOnCompletion { action() }
    }

    FostivaBottomSheet(
        name = "Confirmation de suppression",
        onDismissRequest = onCancel,
        sheetState = sheetState,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(60.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.errorContainer),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(30.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = if (many) stringResource(R.string.delete_confirm_many, songs.size) else stringResource(R.string.delete_confirm_one),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(if (many) R.string.delete_confirm_text_many else R.string.delete_confirm_text_one),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))

            // Aperçu : 3 premières chansons + « et N autres »
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                songs.take(PREVIEW_COUNT).forEach { s ->
                    Column {
                        Text(s.displayTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(s.displayArtist, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (songs.size > PREVIEW_COUNT) {
                    Text(stringResource(R.string.delete_confirm_and_others, songs.size - PREVIEW_COUNT), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.delete_confirm_android_asks),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { closeThen(onCancel) },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text(stringResource(R.string.action_cancel)) }
                Button(
                    onClick = { closeThen(onConfirm) },
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text(stringResource(R.string.action_delete), fontWeight = FontWeight.Bold) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private const val PREVIEW_COUNT = 3