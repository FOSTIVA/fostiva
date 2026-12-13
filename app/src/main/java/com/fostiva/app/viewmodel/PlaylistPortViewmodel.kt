package com.fostiva.app.viewmodel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.portability.ExistingChoice
import com.fostiva.app.portability.ExistingPlaylistInfo
import com.fostiva.app.portability.ImportPrompts
import com.fostiva.app.portability.PlaylistExporter
import com.fostiva.app.portability.PlaylistImportRouter
import com.fostiva.app.portability.PlaylistImporter
import com.fostiva.app.portability.PlaylistPackFormat
import com.fostiva.app.portability.PlaylistPortLog
import com.fostiva.app.portability.PlaylistTextCodec
import com.fostiva.app.portability.PortProgress
import com.fostiva.app.share.model.ShareException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.FileOutputStream
import javax.inject.Inject

/** Format d'export d'une playlist. */
enum class PlaylistExportFormat(val extension: String, val mime: String) {
    /** Archive autonome : playlist + fichiers audio + analyses (voir PlaylistPackFormat). */
    PACK("zip", "application/zip"),

    /** Liste seule, sans musique, M3U en UTF-8 (accents et alphabets non latins). Format par défaut des listes. */
    M3U8("m3u8", "audio/x-mpegurl"),

    /** Liste seule, XML : métadonnées riches (titre, artiste, album, durée). */
    XSPF("xspf", "application/xspf+xml"),

    /** Liste seule, format INI très répandu. */
    PLS("pls", "audio/x-scpls"),
}

/** État de l'opération d'export / d'import affiché par PlaylistPortDialogs. */
sealed interface PortUiState {
    data object Idle : PortUiState

    data class Working(val title: UiText, val label: UiText, val done: Int, val total: Int) : PortUiState

    /**
     * Question posée en cours d'import : la playlist importée porte un nom qui désigne les FAVORIS ([playlistName]).
     * Réponse : [PlaylistPortViewModel.answerFavorites] (ajouter aux favoris / créer une playlist) ou [PlaylistPortViewModel.cancel].
     */
    data class AskFavorites(val title: UiText, val playlistName: String) : PortUiState

    /**
     * Question posée en cours d'import : une playlist locale de même nom existe déjà ([info]). Réponse :
     * [PlaylistPortViewModel.answerExisting] (ajouter les manquants / remplacer / créer une nouvelle) ou [PlaylistPortViewModel.cancel].
     */
    data class AskExisting(val title: UiText, val info: ExistingPlaylistInfo) : PortUiState

    /** [playlistId] / [playlistName] non nuls : une playlist a été créée et peut être ouverte. */
    data class Done(
        val title: UiText,
        val message: UiText,
        val details: List<UiText> = emptyList(),
        val isError: Boolean = false,
        val playlistId: Long? = null,
        val playlistName: String? = null,
    ) : PortUiState
}

/**
 * ViewModel — Portabilité des playlists (menu ⋮ de l'onglet Playlists).
 *
 * Une seule opération à la fois ; elle survit aux rotations d'écran (viewModelScope) et peut être annulée.
 * Toutes les étapes sont tracées dans le fichier de logs commun via [PlaylistPortLog] (catégorie PORT).
 */
@HiltViewModel
class PlaylistPortViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val exporter: PlaylistExporter,
    private val importer: PlaylistImporter,
    private val router: PlaylistImportRouter,
    private val log: PlaylistPortLog,
) : ViewModel() {

    private val _state = MutableStateFlow<PortUiState>(PortUiState.Idle)
    val state: StateFlow<PortUiState> = _state.asStateFlow()

    /** Feuille de partage à ouvrir (le fichier temporaire est déjà prêt). */
    private val _shareRequests = MutableSharedFlow<Intent>(extraBufferCapacity = 1)
    val shareRequests: SharedFlow<Intent> = _shareRequests.asSharedFlow()

    /** Playlist reçue de l'extérieur (« Ouvrir avec Fostiva ») en attente de confirmation. */
    val incoming: StateFlow<PlaylistImportRouter.Request?> = router.pending

    private var job: Job? = null

    /** Réponse en attente à la question « ajouter aux favoris ? » (voir [askFavorites]) ; null hors question. */
    private var favoritesAnswer: CompletableDeferred<Boolean>? = null

    /** Réponse en attente à la question « une playlist de ce nom existe déjà » (voir [askExisting]) ; null hors question. */
    private var existingAnswer: CompletableDeferred<ExistingChoice>? = null

    // ── Actions d'interface (journalisées) ────────────────────────────────────

    fun logUi(message: String) = log.ui(message)

    fun fileNameFor(playlistName: String, format: PlaylistExportFormat): String =
        "${PlaylistPackFormat.sanitize(playlistName).ifBlank { "playlist" }}.${format.extension}"

    fun cancel() {
        log.ui("annulation demandée par l'utilisateur")
        job?.cancel()
    }

    fun acceptIncoming() {
        val request = router.pending.value ?: return
        router.consume()
        log.ui("fichier reçu de l'extérieur accepté par l'utilisateur : '${request.name}'")
        importFrom(request.uri)
    }

    fun declineIncoming() {
        log.ui("fichier reçu de l'extérieur refusé par l'utilisateur : '${router.pending.value?.name}'")
        router.consume()
    }

    /** Réponse de l'utilisateur à la question « ajouter aux favoris au lieu de créer une playlist ? » (true = favoris). */
    fun answerFavorites(addToFavorites: Boolean) {
        val pending = favoritesAnswer ?: return
        log.ui("question « Favoris » : l'utilisateur choisit ${if (addToFavorites) "d'AJOUTER aux favoris" else "de CRÉER une nouvelle playlist"}")
        pending.complete(addToFavorites)
    }

    /** Réponse de l'utilisateur à la question « une playlist de ce nom existe déjà » (mettre à jour / remplacer / créer une nouvelle). */
    fun answerExisting(choice: ExistingChoice) {
        val pending = existingAnswer ?: return
        log.ui("question « Playlist existante » : l'utilisateur choisit $choice")
        pending.complete(choice)
    }

    fun dismissResult() {
        if (_state.value is PortUiState.Done) _state.value = PortUiState.Idle
    }

    fun onShareChooserResult(error: String?) {
        if (error == null) log.ui("feuille de partage ouverte") else log.ui("feuille de partage impossible : $error")
        if (error != null) {
            _state.value = PortUiState.Done(UiText.res(R.string.port_share_impossible_title), UiText.res(R.string.port_share_impossible, error ?: ""), isError = true)
        }
    }

    // ── Export vers un fichier choisi par l'utilisateur (sélecteur Android) ───

    fun exportToUri(playlistId: Long, playlistName: String, format: PlaylistExportFormat, target: Uri?) {
        if (target == null) {
            log.ui("sélecteur de destination fermé sans choix (export ${format.name} de « $playlistName »)")
            return
        }
        start(UiText.res(R.string.port_title_export, playlistName), "Export de « $playlistName »") { title ->
            log.begin("Export ${format.name} vers un fichier")
            log.i("EXPORT", "playlist='$playlistName' id=$playlistId cible=$target")
            val out = context.contentResolver.openOutputStream(target, "w")
                ?: throw ShareException(UiText.res(R.string.port_err_cannot_write_target), "openOutputStream a renvoyé null pour $target")
            try {
                val result = write(playlistId, playlistName, format, out, title)
                finishExport(format, result, "enregistré", R.string.port_verb_saved)
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) }
                    .onSuccess { log.w("EXPORT", "export interrompu : fichier partiel supprimé") }
                throw e
            }
        }
    }

    // ── Export + feuille de partage ───────────────────────────────────────────

    fun exportAndShare(playlistId: Long, playlistName: String, format: PlaylistExportFormat) {
        start(UiText.res(R.string.port_title_preparing, playlistName), "Préparation de « $playlistName »") { title ->
            log.begin("Export ${format.name} pour partage")
            log.i("EXPORT", "playlist='$playlistName' id=$playlistId")
            if (format == PlaylistExportFormat.PACK) {
                val needed = exporter.estimateBytes(playlistId)
                if (!exporter.hasCacheSpaceFor(needed)) {
                    throw ShareException(
                        UiText.res(R.string.port_err_cache_space, mb(needed)),
                        "cache insuffisant pour $needed octets",
                    )
                }
            }
            val file = exporter.newShareFile(fileNameFor(playlistName, format))
            try {
                val result = FileOutputStream(file).let { write(playlistId, playlistName, format, it, title) }
                log.i("EXPORT", "fichier de partage prêt : ${file.name} (${file.length()} o)")
                _shareRequests.tryEmit(exporter.shareIntent(file, format.mime, playlistName))
                if (result.skipped > 0) finishExport(format, result, "prêt", R.string.port_verb_ready) else PortUiState.Idle
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }
    }

    // ── Import ────────────────────────────────────────────────────────────────

    fun importFrom(uri: Uri?) {
        if (uri == null) {
            log.ui("sélecteur de fichier fermé sans choix (import)")
            return
        }
        start(UiText.res(R.string.port_title_import), "Import d'une playlist") { title ->
            val report = importer.import(uri, { p -> progress(title, p) }, promptsFor(title))
            describe(title, report)
        }
    }

    // ── Dossier → playlist ────────────────────────────────────────────────────

    fun importFolder(treeUri: Uri?) {
        if (treeUri == null) {
            log.ui("sélecteur de dossier fermé sans choix")
            return
        }
        start(UiText.res(R.string.port_title_folder), "Playlist depuis un dossier") { title ->
            describe(title, importer.importFolder(treeUri, { p -> progress(title, p) }, promptsFor(title)))
        }
    }

    // ── Interne ───────────────────────────────────────────────────────────────

    /** Questions d'import branchées sur les dialogues de l'écran (voir [askFavorites] et [askExisting]). */
    private fun promptsFor(title: UiText) = object : ImportPrompts {
        override suspend fun askFavorites(playlistName: String): Boolean = askFavorites(title, playlistName)
        override suspend fun askExistingPlaylist(info: ExistingPlaylistInfo): ExistingChoice = askExisting(title, info)
    }

    /** Affiche la question « une playlist de ce nom existe déjà » et SUSPEND l'import jusqu'à la réponse (annuler = annuler l'import). */
    private suspend fun askExisting(title: UiText, info: ExistingPlaylistInfo): ExistingChoice {
        val answer = CompletableDeferred<ExistingChoice>()
        existingAnswer = answer
        log.ui("question « Playlist existante » affichée : « ${info.importedName} » ↔ « ${info.existingName} » (locale=${info.existingSongs}, importée=${info.importedSongs}, nouveaux=${info.newSongs})")
        _state.value = PortUiState.AskExisting(title, info)
        try {
            return answer.await()
        } finally {
            existingAnswer = null
            _state.value = PortUiState.Working(title, UiText.res(R.string.port_progress_preparing), 0, 0)
        }
    }

    /**
     * Affiche la question « Ajouter aux favoris ? » et SUSPEND l'import jusqu'à la réponse. Annulation (bouton Annuler, retour, toucher
     * extérieur) = annulation de l'import entier (CancellationException). Après la réponse, la progression reprend.
     */
    private suspend fun askFavorites(title: UiText, playlistName: String): Boolean {
        val answer = CompletableDeferred<Boolean>()
        favoritesAnswer = answer
        log.ui("question « Favoris » affichée : la playlist « $playlistName » porte un nom de favoris")
        _state.value = PortUiState.AskFavorites(title, playlistName)
        try {
            return answer.await()
        } finally {
            favoritesAnswer = null
            _state.value = PortUiState.Working(title, UiText.res(R.string.port_progress_preparing), 0, 0)
        }
    }

    private suspend fun write(
        playlistId: Long,
        playlistName: String,
        format: PlaylistExportFormat,
        out: java.io.OutputStream,
        title: UiText,
    ): PlaylistExporter.Result = when (format) {
        PlaylistExportFormat.PACK -> exporter.exportPack(playlistId, playlistName, out) { p -> progress(title, p) }
        PlaylistExportFormat.M3U8 -> exporter.exportList(playlistId, playlistName, PlaylistTextCodec.Kind.M3U, out)
        PlaylistExportFormat.XSPF -> exporter.exportList(playlistId, playlistName, PlaylistTextCodec.Kind.XSPF, out)
        PlaylistExportFormat.PLS -> exporter.exportList(playlistId, playlistName, PlaylistTextCodec.Kind.PLS, out)
    }

    private fun finishExport(format: PlaylistExportFormat, r: PlaylistExporter.Result, verb: String, @androidx.annotation.StringRes verbRes: Int): PortUiState.Done {
        val isPack = format == PlaylistExportFormat.PACK
        val what = if (isPack) UiText.res(R.string.port_what_pack) else UiText.res(R.string.port_what_list, format.name)
        val message = if (isPack) UiText.plural(R.plurals.port_export_message_pack, r.tracks, what, UiText.res(verbRes), mb(r.bytes))
        else UiText.plural(R.plurals.port_export_message_list, r.tracks, what, UiText.res(verbRes))
        val details = if (r.skipped > 0) listOf(UiText.plural(R.plurals.port_export_unreadable, r.skipped)) else emptyList()
        val done = PortUiState.Done(UiText.res(R.string.port_export_done_title), message, details)
        log.i("EXPORT", "terminé : ${format.name} $verb — ${r.tracks} titre(s), ${r.skipped} illisible(s)")
        return done
    }

    private fun describe(title: UiText, r: PlaylistImporter.Report): PortUiState.Done {
        val source = r.source.name
        if (r.playlistId < 0) {
            val hint = when (r.source) {
                PlaylistImporter.Source.LIST -> R.string.port_hint_list
                PlaylistImporter.Source.FOLDER -> R.string.port_hint_folder
                PlaylistImporter.Source.PACK -> R.string.port_hint_pack
            }
            log.w("IMPORT", "import $source sans résultat (${r.source.name})")
            return PortUiState.Done(title, UiText.res(R.string.port_import_none, UiText.res(hint)), cap(r.missing + r.failed), isError = true)
        }
        val parts = mutableListOf<UiText>()
        val fav = r.favorites
        val upd = r.update
        parts += if (fav != null) UiText.res(R.string.port_import_favorites_done, fav.newlyFavorite, fav.alreadyFavorite, r.totalInSource)
        else if (upd != null && upd.replaced) UiText.res(R.string.port_import_update_replace_done, r.playlistName, upd.total, upd.added, upd.removed)
        else if (upd != null) UiText.res(R.string.port_import_update_add_done, r.playlistName, upd.added, upd.alreadyThere, r.totalInSource)
        else if (r.source == PlaylistImporter.Source.PACK)
            UiText.res(R.string.port_import_main_pack, r.playlistName, r.inPlaylist, r.totalInSource, r.copied, r.alreadyOnDevice)
        else UiText.res(R.string.port_import_main_other, r.playlistName, r.inPlaylist, r.totalInSource)
        if (r.missing.isNotEmpty() && r.source == PlaylistImporter.Source.LIST) parts += UiText.res(R.string.port_import_missing_list, r.missing.size)
        else if (r.missing.isNotEmpty()) parts += UiText.res(R.string.port_import_missing_other, r.missing.size)
        val message = UiText.Joined(parts, "")
        val details = cap(r.missing + r.failed)
        log.i("IMPORT", "import $source terminé : ${r.inPlaylist}/${r.totalInSource} titre(s) ${if (fav != null) "ajoutés aux FAVORIS (${fav.newlyFavorite} nouveau(x), ${fav.alreadyFavorite} déjà favori(s))" else if (upd != null) "— playlist EXISTANTE « ${r.playlistName} » ${if (upd.replaced) "REMPLACÉE" else "complétée"} (+${upd.added}, déjà présents ${upd.alreadyThere}, retirés ${upd.removed}, total ${upd.total})" else "dans « ${r.playlistName} »"}, ${r.missing.size} manquant(s), ${r.failed.size} en échec")
        return PortUiState.Done(title, message, details, isError = false, playlistId = r.playlistId, playlistName = r.playlistName)
    }

    /** Lance [block] (une seule opération à la fois) et traduit succès / annulation / erreur en [PortUiState]. */
    /** [title] : titre AFFICHÉ (traduit) ; [logTitle] : le même, en français, pour les logs. */
    private fun start(title: UiText, logTitle: String, block: suspend (UiText) -> PortUiState) {
        if (job?.isActive == true) {
            log.ui("opération déjà en cours : « $logTitle » ignorée")
            return
        }
        job = viewModelScope.launch {
            _state.value = PortUiState.Working(title, UiText.res(R.string.port_progress_preparing), 0, 0)
            try {
                _state.value = block(title)
            } catch (e: CancellationException) {
                log.w("VM", "« $logTitle » annulé")
                _state.value = PortUiState.Idle
                throw e
            } catch (e: ShareException) {
                log.e("VM", "« $logTitle » : ${e.technical}", e.cause)
                _state.value = PortUiState.Done(title, e.userMessage, isError = true)
            } catch (e: Exception) {
                log.e("VM", "« $logTitle » : échec inattendu", e)
                _state.value = PortUiState.Done(title, UiText.res(R.string.port_failed_generic, e.message ?: e.javaClass.simpleName), isError = true)
            }
        }
    }

    private fun progress(title: UiText, p: PortProgress) {
        _state.update { current -> if (current is PortUiState.Working) PortUiState.Working(title, p.label, p.done, p.total) else current }
    }

    private fun cap(lines: List<UiText>): List<UiText> =
        if (lines.size <= MAX_DETAIL_LINES) lines
        else lines.take(MAX_DETAIL_LINES) + UiText.plural(R.plurals.port_more_lines, lines.size - MAX_DETAIL_LINES)

    private fun mb(bytes: Long): String = "%.1f".format(bytes / 1_048_576.0)

    private companion object {
        const val MAX_DETAIL_LINES = 30
    }
}