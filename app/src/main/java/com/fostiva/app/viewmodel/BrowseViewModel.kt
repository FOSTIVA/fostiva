package com.fostiva.app.viewmodel

import android.content.Context
import timber.log.Timber
import android.net.Uri
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.CastRepository
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.ui.browse.FolderContent
import com.fostiva.app.ui.browse.LocalFolder
import com.fostiva.app.ui.browse.NetworkServer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * ViewModel de l'onglet Parcourir.
 *
 * CORRECTIONS :
 *
 * 1. BUG NAVIGATION : [openFolder] appelait [collect] dans une coroutine sans
 *    jamais annuler la précédente → les émissions s'accumulaient ; cliquer sur
 *    un dossier faisait apparaître puis disparaître les items (race condition).
 *    Fix : on utilise [first()] (une seule émission) + annulation du [Job]
 *    précédent via [currentFolderJob].
 *
 * 2. BUG RACINE VIDE : [_localFolders] démarrait vide et n'était jamais
 *    initialisé. Fix : [loadRootFolders] appelé dans [init].
 *
 * 3. Ajout de [onFolderPicked] pour traiter l'URI SAF renvoyée par
 *    [MainActivity.openFolderPicker] et persister le dossier inclus.
 *
 * FIX #11 — FICHIERS AUDIO NON AFFICHÉS dans les dossiers feuilles :
 *   L'ancienne [openFolder] ne retournait que des [LocalFolder] (sous-dossiers).
 *   Quand un dossier ne contenait que des fichiers audio (pas de sous-dossiers),
 *   la liste était vide et l'utilisateur ne pouvait pas lire les fichiers.
 *
 *   Fix : [FolderContent] remplace la liste simple de [LocalFolder].
 *   Il contient à la fois :
 *     - [FolderContent.subFolders] : sous-dossiers à explorer
 *     - [FolderContent.songs] : fichiers audio directement dans ce dossier
 *   Les deux listes sont calculées séparément depuis la DB + le système de fichiers.
 *   [LocalStorageSection] est mis à jour pour afficher les deux.
 */
@HiltViewModel
class BrowseViewModel @Inject constructor(
    private val songRepository: SongRepository,
    private val castRepository: CastRepository,
    private val libraryScanner: com.fostiva.app.scanner.LibraryScanner,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    companion object {
        private const val TIMEOUT = 5_000L
    }

    // Fostiva — DJ IA v3 : état du scan initial, pour afficher "découverte de la
    // bibliothèque en cours" tant qu'aucun dossier/chanson n'est encore visible.
    val isScanning: StateFlow<Boolean> = libraryScanner.scanResults
        .map { result ->
            result !is com.fostiva.app.data.model.ScanResult.Completed &&
                    result !is com.fostiva.app.data.model.ScanResult.Failed
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT), libraryScanner.isScanning)

    // ── Favoris ───────────────────────────────────────────────────────────────

    val favourites: StateFlow<List<Song>> = songRepository.observeFavorites()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(TIMEOUT), emptyList())

    fun toggleFavourite(song: Song) {
        viewModelScope.launch { songRepository.setFavorite(song.id, !song.isFavorite) }
    }

    // ── Navigation dossiers ───────────────────────────────────────────────────

    /** Pile de navigation : liste des chemins visités (pour le bouton Retour). */
    private val folderStack = ArrayDeque<String>()

    private val _currentFolderPath = MutableStateFlow<String?>(null)
    val currentFolderPath: StateFlow<String?> = _currentFolderPath.asStateFlow()

    private val _localFolders = MutableStateFlow<List<LocalFolder>>(emptyList())
    val localFolders: StateFlow<List<LocalFolder>> = _localFolders.asStateFlow()

    /**
     * FIX #11 — Contenu du dossier courant (sous-dossiers + chansons).
     * Null = on est à la racine (afficher [localFolders] uniquement).
     */
    private val _currentFolderContent = MutableStateFlow<FolderContent?>(null)
    val currentFolderContent: StateFlow<FolderContent?> = _currentFolderContent.asStateFlow()

    private val _isLoadingFolder = MutableStateFlow(false)
    val isLoadingFolder: StateFlow<Boolean> = _isLoadingFolder.asStateFlow()

    /** Job courant de chargement — annulé avant chaque nouveau chargement. */
    private var currentFolderJob: Job? = null

    val canNavigateUp: MutableStateFlow<Boolean> = MutableStateFlow(false)

    init {
        loadRootFolders()
    }

    /** Charge les dossiers racines (premier niveau). */
    private fun loadRootFolders() {
        currentFolderJob?.cancel()
        _currentFolderPath.value = null
        _currentFolderContent.value = null
        canNavigateUp.value = false

        currentFolderJob = viewModelScope.launch {
            _isLoadingFolder.value = true
            runCatching {
                val songs = songRepository.observeAllSongs().first()
                _localFolders.value = if (songs.isNotEmpty()) {
                    buildRootFoldersFromSongs(songs)
                } else {
                    buildFallbackFolders()
                }
            }.onFailure {
                _error.value = it.message
                runCatching { _localFolders.value = buildFallbackFolders() }
            }
            _isLoadingFolder.value = false
        }
    }

    /**
     * Ouvre un dossier et charge ses enfants immédiats.
     *
     * FIX #11 — Calcule maintenant DEUX listes :
     *   1. [FolderContent.subFolders] : sous-dossiers immédiats
     *   2. [FolderContent.songs] : fichiers audio directement dans ce dossier
     *      (rel.contains('/') == false → c'est un fichier dans ce dossier exact)
     *
     * Ainsi, quand on atteint un dossier feuille (pas de sous-dossiers),
     * les fichiers audio sont quand même affichés et jouables.
     */
    fun openFolder(folder: LocalFolder) {
        currentFolderJob?.cancel()
        folderStack.addLast(folder.path)
        _currentFolderPath.value = folder.path
        canNavigateUp.value = true

        currentFolderJob = viewModelScope.launch {
            _isLoadingFolder.value = true
            runCatching {
                val songs = songRepository.observeSongsInFolder(folder.path).first()

                // FIX #11 : Séparer sous-dossiers et fichiers directs
                val subFolders: List<LocalFolder>
                val directSongs: List<Song>

                if (songs.isNotEmpty()) {
                    // Calculer les sous-dossiers immédiats
                    val subFolderMap = mutableMapOf<String, MutableList<Song>>()
                    val songsInThisFolder = mutableListOf<Song>()

                    songs.forEach { song ->
                        val rel = song.filePath
                            .removePrefix(folder.path)
                            .trimStart('/')
                        val parts = rel.split("/")
                        if (parts.size == 1) {
                            // Fichier directement dans ce dossier
                            songsInThisFolder.add(song)
                        } else {
                            // Fichier dans un sous-dossier
                            val subDir = parts.first()
                            subFolderMap.getOrPut(subDir) { mutableListOf() }.add(song)
                        }
                    }

                    subFolders = subFolderMap.map { (sub, subSongs) ->
                        val subPath = "${folder.path}/$sub"
                        LocalFolder(
                            path        = subPath,
                            displayName = sub,
                            trackCount  = subSongs.size,
                        )
                    }.sortedByDescending { it.trackCount }

                    directSongs = songsInThisFolder
                } else {
                    // DB vide pour ce dossier → lister physiquement
                    subFolders = listPhysicalSubFolders(folder.path)
                    directSongs = listPhysicalAudioFiles(folder.path)
                }

                _currentFolderContent.value = FolderContent(
                    subFolders = subFolders,
                    songs      = directSongs,
                )
            }.onFailure { _error.value = it.message }
            _isLoadingFolder.value = false
        }
    }

    /** Remonte d'un niveau dans l'arborescence. */
    fun navigateUp() {
        if (folderStack.isNotEmpty()) folderStack.removeLast()
        if (folderStack.isEmpty()) {
            loadRootFolders()
        } else {
            val parent = folderStack.last()
            folderStack.removeLast() // openFolder le remettra
            openFolder(LocalFolder(parent, parent.substringAfterLast('/'), 0))
        }
        canNavigateUp.value = folderStack.isNotEmpty()
    }

    // ── Picker SAF ────────────────────────────────────────────────────────────

    fun onFolderPicked(uri: Uri) {
        viewModelScope.launch {
            val path = uriToPath(uri) ?: uri.toString()
            Timber.tag("BrowseViewModel").d("Dossier sélectionné : $path")
            openFolder(LocalFolder(path = path, displayName = path.substringAfterLast('/'), trackCount = 0))
        }
    }

    // ── Réseau ────────────────────────────────────────────────────────────────

    private val _networkServers = MutableStateFlow<List<NetworkServer>>(emptyList())
    val networkServers: StateFlow<List<NetworkServer>> = _networkServers.asStateFlow()

    fun browseServer(server: NetworkServer) { /* Phase 5 */ }

    // ── Erreurs ───────────────────────────────────────────────────────────────

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    fun clearError() { _error.value = null }

    // ── Helpers privés ────────────────────────────────────────────────────────

    private suspend fun buildRootFoldersFromSongs(songs: List<Song>): List<LocalFolder> =
        withContext(Dispatchers.Default) {
            val storageRoots = listOf(
                "/storage/emulated/0/", "/sdcard/", "/storage/sdcard0/", "/storage/sdcard1/",
            )
            songs.groupBy { song ->
                var found = ""
                for (root in storageRoots) {
                    if (song.filePath.startsWith(root)) {
                        val rel = song.filePath.removePrefix(root)
                        val seg = rel.substringBefore('/')
                        if (seg.isNotEmpty() && rel.contains('/')) {
                            found = root.trimEnd('/') + '/' + seg; break
                        }
                    }
                }
                found.ifEmpty { File(song.filePath).parent ?: "" }
            }
                .filter { (path, _) -> path.isNotEmpty() }
                .map { (path, list) ->
                    LocalFolder(path, path.substringAfterLast('/').ifEmpty { path }, list.size)
                }
                .sortedByDescending { it.trackCount }
        }

    private suspend fun buildFallbackFolders(): List<LocalFolder> =
        withContext(Dispatchers.IO) {
            val ext = Environment.getExternalStorageDirectory()
            listOf("Music", "Downloads", "Podcasts", "Audiobooks")
                .mapNotNull { name ->
                    File(ext, name).takeIf { it.exists() && it.isDirectory }?.let { dir ->
                        LocalFolder(dir.absolutePath, name,
                            dir.walkTopDown().count { it.isFile && isAudioFile(it.name) })
                    }
                }
                .filter { it.trackCount > 0 }
                .ifEmpty { listOf(LocalFolder(ext.absolutePath, "Stockage interne", 0)) }
        }

    private suspend fun listPhysicalSubFolders(path: String): List<LocalFolder> =
        withContext(Dispatchers.IO) {
            File(path).listFiles()
                ?.filter { it.isDirectory && !it.name.startsWith('.') }
                ?.map { d ->
                    LocalFolder(d.absolutePath, d.name,
                        d.walkTopDown().count { it.isFile && isAudioFile(it.name) })
                }
                ?.filter { it.trackCount > 0 }
                ?.sortedByDescending { it.trackCount }
                ?: emptyList()
        }

    /**
     * FIX #11 — Liste les fichiers audio directement dans un dossier physique.
     * Utilisé comme fallback quand la DB ne contient rien pour ce chemin.
     * Retourne des [Song] minimaux (sans ID DB, metadata limitée).
     */
    private suspend fun listPhysicalAudioFiles(path: String): List<Song> =
        withContext(Dispatchers.IO) {
            File(path).listFiles()
                ?.filter { it.isFile && isAudioFile(it.name) }
                ?.map { file ->
                    // Song minimal sans passage par la DB (lecture directe)
                    Song(
                        id            = file.absolutePath.hashCode().toLong(),
                        mediaStoreUri = Uri.fromFile(file).toString(),
                        filePath      = file.absolutePath,
                        title         = file.nameWithoutExtension,
                        artist        = "",
                        album         = "",
                        durationMs    = 0L,
                        format        = file.extension.lowercase(),
                        fileSizeBytes = file.length(),
                    )
                }
                ?.sortedBy { it.title }
                ?: emptyList()
        }

    private fun isAudioFile(name: String) =
        name.substringAfterLast('.', "").lowercase() in
                setOf("mp3", "flac", "aac", "ogg", "opus", "m4a", "wav", "mka") // = formats lisibles de MediaStoreScanner.SUPPORTED_EXTENSIONS, sans les conteneurs vidéo (mp4/3gp)

    private fun uriToPath(uri: Uri): String? {
        val docFile = DocumentFile.fromTreeUri(context, uri) ?: return null
        val seg = uri.lastPathSegment ?: return null
        return if (seg.startsWith("primary:")) {
            "/storage/emulated/0/${seg.removePrefix("primary:")}"
        } else {
            seg.replace(":", "/").let { "/storage/$it" }
        }
    }
}