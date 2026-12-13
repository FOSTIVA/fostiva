package com.fostiva.app.viewmodel

import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import com.fostiva.app.R
import com.fostiva.app.data.model.Song
import com.fostiva.app.i18n.UiText
import com.fostiva.app.metadata.EditRequest
import com.fostiva.app.metadata.SongMetadataManager
import com.fostiva.app.metadata.TagSupport
import com.fostiva.app.metadata.TagsLog
import com.fostiva.app.scanner.MetadataReader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Fostiva — ViewModel de l'éditeur de métadonnées (hôte global dans FostivaApp).
 *
 * NOUVEAU FICHIER. Décide si l'édition est possible (version d'Android, formats), prépare les valeurs
 * lues dans les fichiers (compositeur, commentaire) et transmet la demande à [SongMetadataManager].
 * Tout est écrit dans le fichier de logs commun (catégorie TAGS) via [TagsLog].
 */
@HiltViewModel
class MetadataEditViewModel @Inject constructor(
    private val manager: SongMetadataManager,
    private val metadataReader: MetadataReader,
    private val log: TagsLog,
) : ViewModel() {

    /** Pistes réellement modifiables + notes sur celles qui sont ignorées. */
    data class EditorState(val songs: List<Song>, val skippedNotes: List<UiText>)

    private val _editor = MutableStateFlow<EditorState?>(null)
    val editor: StateFlow<EditorState?> = _editor.asStateFlow()

    private val _blocker = MutableStateFlow<UiText?>(null)
    val blocker: StateFlow<UiText?> = _blocker.asStateFlow()

    val grantRequest: StateFlow<SongMetadataManager.GrantRequest?> = manager.grantRequest
    val progress: StateFlow<SongMetadataManager.Progress?> = manager.progress
    val events: SharedFlow<UiText> = manager.events

    /** Point d'entrée : menu ⋮ d'une piste, d'une sélection, ou de la piste en cours de lecture. */
    fun open(songs: List<Song>) {
        val unique = songs.distinctBy { it.id }
        log.section("Ouverture de l'éditeur — ${unique.size} piste(s) demandée(s)")
        if (unique.isEmpty()) return

        if (!TagSupport.isDeviceSupported()) {
            log.w("Éditeur", "refusé : Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) < Android 11")
            _blocker.value = UiText.res(R.string.meta_blocker_android11, Build.VERSION.RELEASE)
            return
        }

        val (editable, skipped) = unique.partition { TagSupport.isEditable(it) }
        if (editable.isEmpty()) {
            val formats = skipped.map { it.format.ifBlank { TagSupport.extensionOf(it) }.uppercase() }.distinct().joinToString(", ")
            log.w("Éditeur", "refusé : aucun fichier modifiable (formats : $formats)")
            _blocker.value = if (skipped.all { it.isMissing }) UiText.res(R.string.meta_blocker_missing)
            else UiText.res(R.string.meta_blocker_formats, formats, TagSupport.EDITABLE_LABEL)
            return
        }

        val notes = ArrayList<UiText>()
        if (skipped.isNotEmpty()) {
            val formats = skipped.filter { !it.isMissing }.map { it.format.ifBlank { TagSupport.extensionOf(it) }.uppercase() }.distinct()
            val missing = skipped.count { it.isMissing }
            val formatNote = if (formats.isNotEmpty()) UiText.res(R.string.meta_note_format_ignored, skipped.size - missing, formats.joinToString(", ")) else null
            formatNote?.let { notes += it }
            if (missing > 0) notes += UiText.res(R.string.meta_note_missing_ignored, missing)
            log.w("Éditeur", "pistes ignorées : ${skipped.map { "#${it.id}(${TagSupport.extensionOf(it)}${if (it.isMissing) ",absent" else ""})" }}")
        }
        log.i("Éditeur", "ouvert : ${editable.size} piste(s) modifiable(s) — ${editable.take(10).joinToString(" | ") { "'${it.displayTitle.take(30)}'(${it.id})" }}" +
                if (editable.size > 10) " … (+${editable.size - 10})" else "")
        _editor.value = EditorState(editable, notes)
    }

    fun closeEditor(reason: String) {
        log.i("Éditeur", "fermé : $reason")
        _editor.value = null
    }

    fun dismissBlocker() { _blocker.value = null }

    fun dismissProgress() = manager.dismissProgress()

    /** Compositeur et commentaire ne sont pas en base : on les lit dans les fichiers (pour pré-remplir l'éditeur). */
    suspend fun loadExtras(songs: List<Song>): Pair<List<String>, List<String>> = withContext(Dispatchers.IO) {
        val composers = ArrayList<String>(songs.size)
        val comments = ArrayList<String>(songs.size)
        songs.forEach { s ->
            val m = runCatching { metadataReader.read(s.filePath) }.getOrNull()
            composers += m?.composer.orEmpty()
            comments += m?.comment.orEmpty()
        }
        log.i("Éditeur", "compositeur/commentaire lus dans ${songs.size} fichier(s)")
        composers to comments
    }

    suspend fun importArtwork(uri: Uri): String? = manager.importArtwork(uri)

    fun submit(request: EditRequest) {
        log.i("Éditeur", "enregistrement demandé : ${request.describe()}")
        manager.launch(request)
        _editor.value = null
    }

    fun onGrantResult(granted: Boolean) = manager.onGrantResult(granted)
    fun onGrantError(t: Throwable) = manager.onGrantError(t)
    fun logUi(tag: String, message: String) = log.i(tag, message)
}