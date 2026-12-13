package com.fostiva.app.ui.audio

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.UiText
import com.fostiva.app.metadata.ArtworkAction
import com.fostiva.app.metadata.EditRequest
import com.fostiva.app.metadata.MoveMode
import com.fostiva.app.metadata.MoveSpec
import com.fostiva.app.metadata.TagPatch
import com.fostiva.app.metadata.TagSupport
import com.fostiva.app.ui.background.LocalHasCustomWallpaper
import com.fostiva.app.ui.background.solidBackground
import kotlinx.coroutines.launch
import java.io.File

/**
 * Fostiva — Éditeur de métadonnées (une piste ou une sélection), plein écran.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — style : mêmes couleurs/typos que l'app (MaterialTheme Fostiva, accent crimson),
 * mêmes libellés « petit titre de section » que la fiche « Informations complètes ».
 * ════════════════════════════════════════════════════════════════════
 * UNE PISTE : tous les champs sont modifiables, pré-remplis depuis la base (compositeur et
 * commentaire sont lus dans le fichier). Le nom de fichier SUIT le titre tant qu'ils étaient identiques
 * au départ (« les deux sont pareils de base et doivent le rester ») ; il reste modifiable à la main.
 *
 * SÉLECTION : un champ identique pour toutes les pistes est pré-rempli ; un champ qui diffère affiche
 * « Valeurs multiples » et n'est modifié QUE si on y tape quelque chose (un champ différent laissé
 * vide est donc inchangé). Titre, n° de piste et nom de fichier sont désactivés (ils n'ont de sens que
 * piste par piste).
 *
 * Seuls les champs réellement changés sont envoyés ([TagPatch]) : rien n'est réécrit pour rien.
 */

@Stable
private class FieldState(initial: String = "", mixed: Boolean = false) {
    var original by mutableStateOf(initial)
    var mixed by mutableStateOf(mixed)
    var text by mutableStateOf(if (mixed) "" else initial)

    /** Un champ « multiple » n'est modifié que s'il a reçu du texte ; un champ commun, dès qu'il diffère de l'original. */
    val changed: Boolean get() = if (mixed) text.isNotEmpty() else text != original

    fun load(values: List<String>) {
        val distinct = values.distinct()
        if (distinct.size <= 1) { original = distinct.firstOrNull().orEmpty(); mixed = false; text = original }
        else { original = ""; mixed = true; text = "" }
    }

    companion object {
        fun of(values: List<String>) = FieldState().also { it.load(values) }
    }
}

@Stable
private class EditorForm(val songs: List<Song>) {
    val single = songs.size == 1
    val first = songs.first()

    val title = FieldState.of(songs.map { it.title })
    val artist = FieldState.of(songs.map { it.artist })
    val albumArtist = FieldState.of(songs.map { it.albumArtist })
    val album = FieldState.of(songs.map { it.album })
    val genre = FieldState.of(songs.map { it.genre })
    val year = FieldState.of(songs.map { if (it.year > 0) it.year.toString() else "" })
    val track = FieldState.of(songs.map { if (it.trackNumber > 0) it.trackNumber.toString() else "" })
    val disc = FieldState.of(songs.map { it.discNumber.toString() })
    val composer = FieldState()
    val comment = FieldState()
    var extrasLoaded by mutableStateOf(false)

    val origName: String = File(first.filePath).nameWithoutExtension
    val ext: String = TagSupport.extensionOf(first)
    /** Titre et nom de fichier identiques au départ → le nom suit le titre. */
    val linked: Boolean = single && origName == TagSupport.sanitizeFileName(first.title)
    var fileName by mutableStateOf(origName)
    var fileNameTouched by mutableStateOf(false)

    var artAction by mutableStateOf(ArtworkAction.KEEP)
    var artFile by mutableStateOf<String?>(null)

    var moveMode by mutableStateOf(MoveMode.NONE)
    var baseDir by mutableStateOf("Music")
    var subPath by mutableStateOf("")

    val currentDir: String = TagSupport.relativeDirOf(first.filePath)

    // ── Validation ──
    // INTERNATIONALISATION : les erreurs sont des UiText (résolus par l'écran dans la langue courante).
    val titleError: UiText? get() = if (single && title.changed && title.text.isBlank()) UiText.res(R.string.meta_editor_err_title_empty) else null
    val yearError: UiText? get() = if (year.changed && year.text.isNotBlank() && year.text.trim().toIntOrNull()?.let { it in 1000..2999 } != true) UiText.res(R.string.meta_editor_err_year) else null
    val trackError: UiText? get() = if (single && track.changed && track.text.isNotBlank() && track.text.trim().toIntOrNull()?.let { it in 0..9999 } != true) UiText.res(R.string.meta_editor_err_number) else null
    val discError: UiText? get() = if (disc.changed && disc.text.isNotBlank() && disc.text.trim().toIntOrNull()?.let { it in 0..999 } != true) UiText.res(R.string.meta_editor_err_number) else null
    val fileNameError: UiText? get() = if (single && TagSupport.sanitizeFileName(fileName).isBlank()) UiText.res(R.string.meta_editor_err_filename) else null
    val hasError get() = listOf(titleError, yearError, trackError, discError, fileNameError).any { it != null }

    private val effectiveRename: String? get() {
        if (!single) return null
        val eff = TagSupport.sanitizeFileName(fileName)
        return eff.takeIf { it.isNotBlank() && it != origName }
    }

    val hasChanges: Boolean get() =
        title.changed || artist.changed || albumArtist.changed || album.changed || genre.changed || year.changed ||
                track.changed || disc.changed || (extrasLoaded && (composer.changed || comment.changed)) ||
                artAction != ArtworkAction.KEEP || effectiveRename != null || moveMode != MoveMode.NONE

    fun onTitleChange(v: String) {
        title.text = v
        if (linked && !fileNameTouched) fileName = TagSupport.sanitizeFileName(v).ifBlank { origName }
    }

    fun toRequest(): EditRequest {
        fun s(f: FieldState): String? = if (f.changed) f.text.trim() else null
        val patch = TagPatch(
            title = if (single) s(title) else null,
            artist = s(artist), albumArtist = s(albumArtist), album = s(album), genre = s(genre),
            year = if (year.changed) year.text.trim().toIntOrNull() ?: 0 else null,
            trackNumber = if (single && track.changed) track.text.trim().toIntOrNull() ?: 0 else null,
            discNumber = if (disc.changed) disc.text.trim().toIntOrNull() ?: 0 else null,
            composer = if (extrasLoaded) s(composer) else null,
            comment = if (extrasLoaded) s(comment) else null,
        )
        return EditRequest(
            songIds = songs.map { it.id },
            patch = patch,
            artwork = artAction,
            artworkFile = if (artAction == ArtworkAction.REPLACE) artFile else null,
            renameTo = effectiveRename,
            move = MoveSpec(moveMode, baseDir, subPath),
        )
    }
}

@Composable
fun MetadataEditorScreen(
    songs: List<Song>,
    skippedNotes: List<UiText>,
    loadExtras: suspend (List<Song>) -> Pair<List<String>, List<String>>,
    importArtwork: suspend (Uri) -> String?,
    onSubmit: (EditRequest) -> Unit,
    onCancel: () -> Unit,
    onLog: (String, String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val form = remember(songs) { EditorForm(songs) }
    var confirmDiscard by remember { mutableStateOf(false) }

    LaunchedEffect(songs) {
        val (composers, comments) = loadExtras(songs)
        form.composer.load(composers)
        form.comment.load(comments)
        form.extrasLoaded = true
    }

    val unreadableImageText = stringResource(R.string.meta_editor_unreadable_image)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val path = importArtwork(uri)
            if (path != null) {
                form.artAction = ArtworkAction.REPLACE; form.artFile = path
                onLog("Éditeur", "pochette choisie dans la galerie → $path")
            } else {
                Toast.makeText(context, unreadableImageText, Toast.LENGTH_SHORT).show()
                onLog("Éditeur", "image de pochette illisible : $uri")
            }
        }
    }

    fun tryClose() {
        if (form.hasChanges) confirmDiscard = true else onCancel()
    }
    BackHandler { tryClose() }

    // CORRECTIF « panneau transparent » : cet éditeur est un dialogue plein écran ; avec un fond d'écran personnalisé,
    // colorScheme.background est transparent et laissait voir l'application (boutons compris) derrière lui.
    val hasWallpaper = LocalHasCustomWallpaper.current
    LaunchedEffect(Unit) {
        onLog("Éditeur", "panneau plein écran : fond OPAQUE " +
                "(fond d'écran personnalisé ${if (hasWallpaper) "actif — masqué derrière l'éditeur" else "absent"})")
    }

    Dialog(
        onDismissRequest = { tryClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(color = solidBackground(), modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {

                // ── Barre du haut ──
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    IconButton(onClick = { tryClose() }) { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.meta_editor_close_cd)) }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.meta_editor_title), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(
                            if (form.single) form.first.displayTitle else stringResource(R.string.meta_editor_selected_count, songs.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        )
                    }
                    TextButton(
                        enabled = form.hasChanges && !form.hasError,
                        onClick = {
                            onLog("Éditeur", "bouton « Enregistrer » — ${form.toRequest().describe()}")
                            onSubmit(form.toRequest())
                        },
                    ) { Text(stringResource(R.string.meta_editor_save)) }
                }

                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                ) {
                    if (skippedNotes.isNotEmpty()) {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
                            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                                skippedNotes.forEach {
                                    Text(it.asString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    // ── Pochette ──
                    SectionLabel(stringResource(R.string.meta_editor_section_cover))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(96.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                        ) {
                            val model: Any? = when (form.artAction) {
                                ArtworkAction.REPLACE -> form.artFile?.let { File(it) }
                                ArtworkAction.REMOVE -> null
                                ArtworkAction.KEEP -> if (form.single) form.first.artworkPath else null
                            }
                            if (model != null) {
                                AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            } else {
                                Icon(Icons.Rounded.Image, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
                            }
                        }
                        Spacer(Modifier.width(16.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                when (form.artAction) {
                                    ArtworkAction.KEEP -> stringResource(if (form.single) R.string.meta_editor_cover_kept_one else R.string.meta_editor_cover_kept_many)
                                    ArtworkAction.REPLACE -> stringResource(R.string.meta_editor_cover_new)
                                    ArtworkAction.REMOVE -> stringResource(R.string.meta_editor_cover_removed)
                                },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { picker.launch("image/*") }) {
                                    Icon(Icons.Rounded.AddPhotoAlternate, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.meta_editor_cover_gallery))
                                }
                                OutlinedButton(onClick = { form.artAction = ArtworkAction.REMOVE; form.artFile = null }) {
                                    Icon(Icons.Rounded.Delete, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.meta_editor_cover_remove))
                                }
                            }
                            if (form.artAction != ArtworkAction.KEEP) {
                                TextButton(onClick = { form.artAction = ArtworkAction.KEEP; form.artFile = null }) { Text(stringResource(R.string.meta_editor_cover_undo)) }
                            }
                        }
                    }

                    // ── Tags ──
                    SectionLabel(stringResource(R.string.meta_editor_section_info))
                    val multiNote = stringResource(R.string.meta_editor_unavailable_multi)
                    val readingNote = stringResource(R.string.meta_editor_reading_file)
                    FieldRow(stringResource(R.string.meta_editor_field_title), form.title, enabled = form.single, disabledNote = multiNote, error = form.titleError, onChange = form::onTitleChange)
                    FieldRow(stringResource(R.string.meta_editor_field_artist), form.artist)
                    FieldRow(stringResource(R.string.meta_editor_field_album_artist), form.albumArtist)
                    FieldRow(stringResource(R.string.meta_editor_field_album), form.album)
                    FieldRow(stringResource(R.string.meta_editor_field_genre), form.genre)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        FieldRow(stringResource(R.string.meta_editor_field_year), form.year, keyboard = KeyboardType.Number, error = form.yearError, modifier = Modifier.weight(1f))
                        FieldRow(stringResource(R.string.meta_editor_field_disc), form.disc, keyboard = KeyboardType.Number, error = form.discError, modifier = Modifier.weight(1f))
                    }
                    FieldRow(stringResource(R.string.meta_editor_field_track), form.track, enabled = form.single, disabledNote = multiNote, keyboard = KeyboardType.Number, error = form.trackError)
                    FieldRow(stringResource(R.string.meta_editor_field_composer), form.composer, enabled = form.extrasLoaded, disabledNote = readingNote)
                    FieldRow(stringResource(R.string.meta_editor_field_comment), form.comment, enabled = form.extrasLoaded, disabledNote = readingNote, singleLine = false)

                    // ── Fichier ──
                    SectionLabel(stringResource(R.string.meta_editor_section_file))
                    OutlinedTextField(
                        value = if (form.single) form.fileName else "",
                        onValueChange = { form.fileName = it; form.fileNameTouched = true },
                        label = { Text(stringResource(R.string.meta_editor_field_filename)) },
                        enabled = form.single,
                        singleLine = true,
                        suffix = { if (form.single) Text(".${form.ext}") },
                        isError = form.fileNameError != null,
                        supportingText = {
                            Text(
                                form.fileNameError?.asString() ?: if (!form.single) multiNote
                                else if (form.linked && !form.fileNameTouched) stringResource(R.string.meta_editor_filename_follows_title) else stringResource(R.string.meta_editor_filename_free),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.meta_editor_section_folder), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (form.single) {
                        Text(stringResource(R.string.meta_editor_current_folder, form.currentDir.ifEmpty { "—" }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        FilterChip(selected = form.moveMode == MoveMode.NONE, onClick = { form.moveMode = MoveMode.NONE }, label = { Text(stringResource(R.string.meta_editor_folder_keep)) })
                        FilterChip(selected = form.moveMode == MoveMode.FIXED, onClick = { form.moveMode = MoveMode.FIXED }, label = { Text(stringResource(R.string.meta_editor_folder_choose)) })
                        FilterChip(selected = form.moveMode == MoveMode.ARTIST_ALBUM, onClick = { form.moveMode = MoveMode.ARTIST_ALBUM }, label = { Text(stringResource(R.string.meta_editor_folder_artist_album)) })
                    }
                    when (form.moveMode) {
                        MoveMode.NONE -> Unit
                        MoveMode.FIXED -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                                TagSupport.moveBaseDirs.forEach { dir ->
                                    FilterChip(selected = form.baseDir == dir, onClick = { form.baseDir = dir }, label = { Text(dir) })
                                }
                            }
                            OutlinedTextField(
                                value = form.subPath, onValueChange = { form.subPath = it },
                                label = { Text(stringResource(R.string.meta_editor_subfolders)) }, singleLine = true,
                                supportingText = { Text(stringResource(R.string.meta_editor_destination, TagSupport.buildRelativePath(form.baseDir, form.subPath))) },
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            )
                        }
                        MoveMode.ARTIST_ALBUM -> Text(
                            stringResource(R.string.meta_editor_artist_album_hint),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    Text(
                        stringResource(R.string.meta_editor_move_restriction, TagSupport.moveBaseDirs.joinToString(", ")),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Spacer(Modifier.height(32.dp))
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.meta_editor_discard_title)) },
            text = { Text(stringResource(R.string.meta_editor_discard_text)) },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onCancel() }) { Text(stringResource(R.string.meta_editor_discard_confirm)) } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.meta_editor_discard_keep)) } },
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun FieldRow(
    label: String,
    state: FieldState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    disabledNote: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    error: UiText? = null,
    onChange: ((String) -> Unit)? = null,
) {
    OutlinedTextField(
        value = if (enabled) state.text else "",
        onValueChange = { onChange?.invoke(it) ?: run { state.text = it } },
        label = { Text(label) },
        placeholder = { if (state.mixed && enabled) Text(stringResource(R.string.meta_editor_multiple_values)) },
        enabled = enabled,
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 2,
        isError = error != null,
        supportingText = {
            val msg = error?.asString() ?: if (!enabled) disabledNote else null
            if (msg != null) Text(msg)
        },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = modifier.fillMaxWidth().padding(bottom = 4.dp),
    )
}

/** Petit indicateur d'attente réutilisable (dialogue de progression de l'hôte). */
@Composable
internal fun BusySpinner(modifier: Modifier = Modifier) {
    CircularProgressIndicator(modifier = modifier.size(28.dp), strokeWidth = 3.dp)
}