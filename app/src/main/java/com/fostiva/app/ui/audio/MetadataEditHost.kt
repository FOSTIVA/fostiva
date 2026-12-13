package com.fostiva.app.ui.audio

import android.app.Activity
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.viewmodel.MetadataEditViewModel

/**
 * Point d'entrée « Modifier les métadonnées » pour TOUS les menus ⋮ (piste, sélection, page Lecture).
 * Fourni une fois par FostivaApp — même principe que [LocalUiLog] : aucun menu n'a besoin d'un nouveau
 * paramètre, et le menu peut se refermer sans fermer l'éditeur (celui-ci vit dans [MetadataEditHost]).
 */
val LocalMetadataEditor = staticCompositionLocalOf<(List<Song>) -> Unit> { {} }

/**
 * Fostiva — Hôte global de l'édition des métadonnées (placé une fois dans FostivaApp).
 *
 * NOUVEAU FICHIER. Affiche, selon l'état du [MetadataEditViewModel] :
 *  - un message bloquant (téléphone trop ancien / formats non modifiables) ;
 *  - l'éditeur plein écran [MetadataEditorScreen] ;
 *  - le dialogue système d'autorisation d'écriture (MediaStore.createWriteRequest, Android 11+) ;
 *  - la progression, puis un bilan s'il y a des échecs ou des modifications différées ;
 *  - des Toasts (modification appliquée, etc.).
 */
@Composable
fun MetadataEditHost(viewModel: MetadataEditViewModel) {
    val context = LocalContext.current
    val editor by viewModel.editor.collectAsState()
    val blocker by viewModel.blocker.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val grant by viewModel.grantRequest.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.events.collect { Toast.makeText(context, it.asString(context), Toast.LENGTH_LONG).show() }
    }

    // ── Autorisation système d'écriture ──────────────────────────────────────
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
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw IllegalStateException("createWriteRequest nécessite Android 11")
            val pendingIntent = MediaStore.createWriteRequest(context.contentResolver, g.uris)
            viewModel.logUi("Autorisation", "dialogue système ouvert pour ${g.uris.size} fichier(s) — ${g.reason}")
            grantLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } catch (t: Throwable) {
            viewModel.onGrantError(t)
        }
    }

    // ── Message bloquant ─────────────────────────────────────────────────────
    blocker?.let { message ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissBlocker() },
            title = { Text(stringResource(R.string.meta_edit_failed_title)) },
            text = { Text(message.asString()) },
            confirmButton = { TextButton(onClick = { viewModel.dismissBlocker() }) { Text(stringResource(R.string.action_ok)) } },
        )
    }

    // ── Éditeur ──────────────────────────────────────────────────────────────
    editor?.let { state ->
        MetadataEditorScreen(
            songs = state.songs,
            skippedNotes = state.skippedNotes,
            loadExtras = { viewModel.loadExtras(it) },
            importArtwork = { viewModel.importArtwork(it) },
            onSubmit = { viewModel.submit(it) },
            onCancel = { viewModel.closeEditor("annulé par l'utilisateur") },
            onLog = viewModel::logUi,
        )
    }

    // ── Progression / bilan ──────────────────────────────────────────────────
    progress?.let { p ->
        if (!p.finished) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text(stringResource(R.string.meta_edit_progress_title)) },
                text = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BusySpinner()
                            Spacer(Modifier.width(16.dp))
                            Text(
                                if (p.total > 1) stringResource(R.string.meta_edit_progress_count, p.done + 1, p.total) else stringResource(R.string.meta_edit_saving),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (p.total > 1) {
                            Spacer(Modifier.height(12.dp))
                            LinearProgressIndicator(progress = { if (p.total > 0) p.done.toFloat() / p.total else 0f }, modifier = Modifier.fillMaxWidth())
                        }
                        if (p.current.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(p.current, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                },
                confirmButton = {},
            )
        } else {
            AlertDialog(
                onDismissRequest = { viewModel.dismissProgress() },
                title = { Text(stringResource(if (p.failures.isEmpty()) R.string.meta_edit_done_title else R.string.meta_edit_done_with_problems_title)) },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        if (p.ok > 0) Text(stringResource(R.string.meta_edit_done_count, p.ok), style = MaterialTheme.typography.bodyMedium)
                        if (p.deferred.isNotEmpty()) {
                            Text(
                                stringResource(R.string.meta_edit_deferred),
                                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp),
                            )
                            p.deferred.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        }
                        if (p.failures.isNotEmpty()) {
                            Text(stringResource(R.string.meta_edit_problems), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                            p.failures.forEach { Text("• ${it.asString()}", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { viewModel.dismissProgress() }) { Text(stringResource(R.string.action_ok)) } },
            )
        }
    }
}