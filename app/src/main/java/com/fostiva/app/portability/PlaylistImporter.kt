package com.fostiva.app.portability

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.fostiva.app.R
import com.fostiva.app.data.dao.SongDao
import com.fostiva.app.data.entity.SongEntity
import com.fostiva.app.data.repository.FavoritesPlaylistManager
import com.fostiva.app.i18n.UiText
import com.fostiva.app.portability.PlaylistPackFormat.PackTrack
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.data.DuplicateFinder
import com.fostiva.app.share.data.LocalSongIndex
import com.fostiva.app.share.data.ReceivedFileWriter
import com.fostiva.app.share.data.ReceivedItem
import com.fostiva.app.share.data.ReceivedLibraryIntegrator
import com.fostiva.app.share.data.ShareSongDao
import com.fostiva.app.share.data.SongFileAccess
import com.fostiva.app.share.data.SongMatcher
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.protocol.ManifestEntry
import com.fostiva.app.share.protocol.TrackCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Import d'une playlist depuis : un fichier M3U/M3U8, PLS ou XSPF ([PlaylistTextCodec]) ; un pack ZIP
 * Fostiva ([PlaylistPackFormat]) ; ou un DOSSIER du téléphone ([importFolder]).
 *
 * PRINCIPE : Fostiva est 100 % hors-ligne, la personne qui reçoit une playlist n'a peut-être pas les morceaux.
 * L'import ne casse donc jamais rien :
 *  - un fichier de liste (M3U8, PLS, XSPF) ne peut que RETROUVER des morceaux déjà présents sur l'appareil (par
 *    chemin, nom de fichier, ou titre + artiste + durée) ; les introuvables sont listés dans le rapport, la playlist est créée avec les
 *    autres, et rien n'est créé si aucun n'est retrouvé ;
 *  - un pack ZIP fournit en plus les fichiers : les morceaux déjà présents (même SHA-256, ou même titre + artiste
 *    + durée) ne sont PAS copiés, la playlist pointe vers la version locale ; les autres sont extraits dans
 *    Music/Fostiva/Reçus, vérifiés (SHA-256), indexés, et leurs analyses IA importées.
 *
 *  - un dossier devient une playlist : chaque fichier audio est relié au titre de la bibliothèque (par chemin réel,
 *    sinon par ses étiquettes ID3/Vorbis lues dans le fichier), trié par disque / n° de piste / titre.
 *
 * NOM « FAVORIS » : si la playlist importée porte un nom qui désigne les favoris (« Favoris », « Favoris (2) », « favoris[coeur] »… voir
 * [FavoritesNameMatcher]), l'utilisateur est interrogé ([ImportPrompts.askFavorites]) : ajouter ses titres aux favoris OU créer une nouvelle playlist.
 * PLAYLIST EXISTANTE (n'importe quel nom) : si une playlist locale de même nom existe ([PlaylistNameMatcher]), l'utilisateur choisit de la mettre
 * à jour (ajouter les titres manquants / remplacer son contenu) ou d'en créer une nouvelle ([ImportPrompts.askExistingPlaylist]) — c'est ainsi
 * qu'on met à jour sa playlist locale depuis une source externe.
 * Voir [finish], point unique de fin des trois chemins d'import.
 *
 * Réutilise le module de partage : [DuplicateFinder] (dédoublonnage), [ReceivedFileWriter] (écriture MediaStore),
 * [ReceivedLibraryIntegrator] (scan + analyses IA), [SongMatcher] / [LocalSongIndex] (comparaison « à l'oreille »).
 * Aucun nom d'entrée de l'archive n'est jamais utilisé comme chemin disque (pas de « zip slip » possible) :
 * les fichiers sont créés par MediaStore avec un nom assaini.
 */
@Singleton
class PlaylistImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val songDao: SongDao,
    private val writer: PlaylistWriter,
    private val favorites: FavoritesPlaylistManager,
    private val shareDao: ShareSongDao,
    private val duplicateFinder: DuplicateFinder,
    private val fileWriter: ReceivedFileWriter,
    private val integrator: ReceivedLibraryIntegrator,
    private val log: PlaylistPortLog,
) {
    enum class Source { LIST, PACK, FOLDER }

    /**
     * Bilan d'un import. [playlistId] = -1 si aucune playlist n'a été créée (aucun morceau utilisable).
     * [missing] : entrées de liste / fichiers de dossier introuvables sur l'appareil. [failed] : titres du pack non récupérés (avec la raison).
     */
    class Report(
        val source: Source,
        val playlistName: String,
        val playlistId: Long,
        val totalInSource: Int,
        val inPlaylist: Int,
        val alreadyOnDevice: Int,
        val copied: Int,
        val missing: List<UiText>,
        val failed: List<UiText>,
        /** Non nul : les titres ont été ajoutés aux FAVORIS (au lieu de créer une playlist) ; [playlistId] / [playlistName] = « ❤ Favoris ». */
        val favorites: FavoritesOutcome? = null,
        /** Non nul : les titres ont été ajoutés / ont remplacé le contenu d'une playlist EXISTANTE (au lieu d'en créer une). */
        val update: UpdateOutcome? = null,
    )

    /** Bilan d'une mise à jour de playlist existante : [replaced] = contenu remplacé (sinon : titres manquants ajoutés). */
    class UpdateOutcome(val replaced: Boolean, val added: Int, val alreadyThere: Int, val removed: Int, val total: Int)

    /** Bilan d'un import vers les favoris : titres devenus favoris / déjà favoris. */
    class FavoritesOutcome(val newlyFavorite: Int, val alreadyFavorite: Int)

    private class Extracted(val track: PackTrack, val path: String?, val sha256: String, val features: String?, val dj: String?)

    // ── Point d'entrée ────────────────────────────────────────────────────────

    /**
     * @param prompts questions posées à l'utilisateur en cours d'import (favoris, playlist déjà existante — voir [ImportPrompts]).
     *        Par défaut : aucune question, une playlist est toujours créée (comportement historique).
     */
    suspend fun import(
        uri: Uri,
        onProgress: (PortProgress) -> Unit,
        prompts: ImportPrompts = ImportPrompts.NONE,
    ): Report = withContext(Dispatchers.IO) {
        log.begin("Import de playlist")
        val fileName = displayName(uri)
        val isZip = looksLikeZip(uri)
        log.i("IMPORT", "fichier='$fileName' uri=$uri type=${if (isZip) "ZIP (pack)" else "liste texte"}")
        if (isZip) importPack(uri, fileName, onProgress, prompts) else importList(uri, fileName, onProgress, prompts)
    }

    // ── Liste texte (M3U / M3U8 / PLS / XSPF) ─────────────────────────────────

    private suspend fun importList(uri: Uri, fileName: String?, onProgress: (PortProgress) -> Unit, prompts: ImportPrompts): Report {
        log.section("Import d'une liste")
        onProgress(PortProgress(UiText.res(R.string.port_progress_reading_playlist), 0, 0))
        val bytes = openStream(uri).use { readLimited(it, MAX_M3U_BYTES) }
        val (kind, parsed) = PlaylistTextCodec.parse(M3uCodec.decode(bytes))
        log.i("LIST", "format détecté=$kind, ${bytes.size} octet(s) lus : ${parsed.items.size} entrée(s), ${parsed.ignoredLines} ignorée(s) (URL ou chemin illisible), nom déclaré=${parsed.name}")
        if (parsed.items.isEmpty()) {
            throw ShareException(UiText.res(R.string.port_err_no_recognized), "$kind sans entrée exploitable")
        }
        val name = (parsed.name ?: fileName?.let { M3uCodec.stem(it) }).orEmpty().trim().ifEmpty { DEFAULT_NAME }

        val index = LocalIndex(songDao.getAllSongs().filter { !it.isMissing })
        log.i("LIST", "bibliothèque locale : ${index.size} titre(s) comparables")

        val ids = LinkedHashSet<Long>()
        val missing = ArrayList<UiText>()
        parsed.items.forEachIndexed { i, item ->
            currentCoroutineContext().ensureActive()
            onProgress(PortProgress(UiText.res(R.string.port_progress_searching_device), i, parsed.items.size))
            val match = index.find(item)
            if (match == null) {
                missing += UiText.raw(item.label.ifBlank { M3uCodec.baseName(item.path) })
                log.w("MATCH", "#$i introuvable : '${item.label}' chemin='${item.path}' durée=${item.durationSecs}s")
            } else {
                val added = ids.add(match.song.id)
                log.i("MATCH", "#$i '${item.label}' → id=${match.song.id} par ${match.how}${if (added) "" else " (déjà dans la liste, ignoré)"}")
            }
        }
        log.i("LIST", "bilan : ${ids.size} retrouvé(s), ${missing.size} introuvable(s) sur ${parsed.items.size}")

        if (ids.isEmpty()) {
            log.w("LIST", "aucun morceau retrouvé : aucune playlist créée")
            return Report(Source.LIST, name, -1, parsed.items.size, 0, 0, 0, missing, emptyList())
        }
        return finish(Source.LIST, name, ids.toList(), parsed.items.size, ids.size, 0, missing, emptyList(), prompts)
    }

    // ── Fin commune des trois chemins : playlist OU favoris ──────────────────

    /**
     * Point unique de fin d'import. Ordre des décisions :
     *  1. le nom désigne les favoris ([FavoritesNameMatcher]) → question « ajouter aux favoris ? » ;
     *  2. sinon, une playlist locale de même nom existe ([PlaylistWriter.findExisting], n'importe quel nom) → question « mettre à jour la
     *     playlist existante (ajouter les titres manquants / remplacer son contenu) ou en créer une nouvelle ? » ;
     *  3. sinon (ou si l'utilisateur choisit « créer ») → nouvelle playlist, nom rendu unique.
     * Une annulation de l'utilisateur pendant une question interrompt tout l'import (CancellationException relancée).
     * Une panne de la reconnaissance elle-même ne doit JAMAIS faire échouer l'import : elle est journalisée puis ignorée.
     */
    private suspend fun finish(
        source: Source,
        name: String,
        ids: List<Long>,
        total: Int,
        alreadyOnDevice: Int,
        copied: Int,
        missing: List<UiText>,
        failed: List<UiText>,
        prompts: ImportPrompts,
    ): Report {
        val isFavorites = try {
            FavoritesNameMatcher.isFavoritesName(name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.e("FAVORIS", "reconnaissance du nom « $name » impossible : playlist créée normalement", e)
            false
        }
        if (isFavorites) {
            log.i("FAVORIS", "nom « $name » reconnu comme « Favoris » (forme normalisée='${FavoritesNameMatcher.normalize(name)}') : ${ids.size} titre(s) — question posée à l'utilisateur")
            val addToFavorites = prompts.askFavorites(name)
            log.i("FAVORIS", "réponse de l'utilisateur : ${if (addToFavorites) "ajouter aux favoris" else "créer une nouvelle playlist"}")
            if (addToFavorites) {
                val r = favorites.addSongsToFavorites(ids)
                log.i("FAVORIS", "ajouté aux favoris : ${r.newlyFavorite} nouveau(x), ${r.alreadyFavorite} déjà favori(s), sur ${ids.size} titre(s) — aucune playlist créée (playlistId favoris=${r.playlistId})")
                return Report(
                    source, FavoritesPlaylistManager.FAVORITES_PLAYLIST_NAME, r.playlistId, total, ids.size, alreadyOnDevice, copied, missing, failed,
                    favorites = FavoritesOutcome(r.newlyFavorite, r.alreadyFavorite),
                )
            }
        } else {
            val existing = try {
                writer.findExisting(name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                log.e("EXISTANTE", "recherche d'une playlist existante pour « $name » impossible : playlist créée normalement", e)
                null
            }
            if (existing != null) {
                val existingIds = writer.songIdsOf(existing.id).toHashSet()
                val newSongs = ids.distinct().count { it !in existingIds }
                log.i("EXISTANTE", "« $name » correspond à la playlist locale « ${existing.name} » (id=${existing.id}, ${existingIds.size} titre(s)) : ${ids.distinct().size} titre(s) importés dont $newSongs nouveau(x) — question posée à l'utilisateur")
                val choice = prompts.askExistingPlaylist(
                    ExistingPlaylistInfo(name, existing.name, existingIds.size, ids.distinct().size, newSongs),
                )
                log.i("EXISTANTE", "réponse de l'utilisateur : $choice")
                if (choice != ExistingChoice.CREATE_NEW) {
                    val r = writer.updateExisting(existing.id, ids, replace = choice == ExistingChoice.REPLACE)
                    return Report(
                        source, existing.name, existing.id, total, ids.size, alreadyOnDevice, copied, missing, failed,
                        update = UpdateOutcome(choice == ExistingChoice.REPLACE, r.added, r.alreadyThere, r.removed, r.total),
                    )
                }
            }
        }
        val (playlistId, finalName) = writer.create(name, ids)
        return Report(source, finalName, playlistId, total, ids.size, alreadyOnDevice, copied, missing, failed)
    }

    // ── Pack ZIP ──────────────────────────────────────────────────────────────

    private suspend fun importPack(uri: Uri, fileName: String?, onProgress: (PortProgress) -> Unit, prompts: ImportPrompts): Report {
        log.section("Lecture du manifeste")
        onProgress(PortProgress(UiText.res(R.string.port_progress_reading_pack), 0, 0))
        val manifestText = readManifestText(uri)
            ?: throw ShareException(
                UiText.res(R.string.port_err_not_a_pack),
                "'${PlaylistPackFormat.MANIFEST_NAME}' introuvable dans les $MAX_ENTRIES_SCANNED premières entrées",
            )
        val manifest = PlaylistPackFormat.parseManifest(manifestText)
        val name = manifest.name.trim().ifEmpty { fileName?.let { M3uCodec.stem(it) }.orEmpty().trim() }.ifEmpty { DEFAULT_NAME }
        val entries: List<ManifestEntry> = manifest.tracks.map { it.entry }
        log.i("PACK", "manifeste : '$name' ${entries.size} titre(s), ${entries.sumOf { it.sizeBytes }} octet(s), exporté epoch=${manifest.exportedAt}")

        // Titres déjà présents : on ne les copie pas, la playlist pointera vers la version locale.
        log.section("Dédoublonnage")
        val dup = duplicateFinder.find(entries) { done, total ->
            onProgress(PortProgress(UiText.res(R.string.port_progress_checking_present), done, total))
        }
        val toCopy = manifest.tracks.filter { it.entry.index !in dup.exact && it.entry.index !in dup.similar }
        log.i("PACK", "déjà présents : ${dup.exact.size} identique(s) + ${dup.similar.size} même titre ; à copier : ${toCopy.size}")

        val failed = LinkedHashMap<Int, UiText>()
        val extracted = ArrayList<Extracted>()

        if (toCopy.isNotEmpty()) {
            val needed = toCopy.sumOf { it.entry.sizeBytes }
            if (!ShareConfig.isSupported()) {
                // Android 8-9 : ReceivedFileWriter (MediaStore RELATIVE_PATH) indisponible. Les titres déjà présents restent importés.
                val reason = "copie impossible avant Android 10"
                toCopy.forEach { failed[it.entry.index] = UiText.res(R.string.port_fail_item, label(it.entry), UiText.res(R.string.port_fail_copy_android10)) }
                log.w("PACK", "$reason : ${toCopy.size} titre(s) non copiés")
            } else {
                val free = freeBytes()
                log.i("PACK", "espace nécessaire=$needed o, libre=$free o")
                if (free >= 0 && needed + ShareConfig.FREE_SPACE_MARGIN_BYTES > free) {
                    throw ShareException(
                        UiText.res(R.string.port_err_no_space, mb(needed), mb(free)),
                        "needed=$needed free=$free margin=${ShareConfig.FREE_SPACE_MARGIN_BYTES}",
                    )
                }
                log.section("Extraction")
                extractTracks(uri, toCopy, extracted, failed, onProgress)
            }
        }

        // Indexation + analyses IA des fichiers copiés (un seul scan de la bibliothèque, comme le partage).
        val resolvedCopied = HashMap<Int, Long>()
        if (extracted.isNotEmpty()) {
            log.section("Intégration à la bibliothèque")
            val items = extracted.mapNotNull { x ->
                x.path?.let {
                    ReceivedItem(it, x.sha256, TrackCodec.Header(x.track.entry.index, x.track.entry.sizeBytes, x.features, x.dj))
                }
            }
            if (items.size < extracted.size) log.w("PACK", "${extracted.size - items.size} fichier(s) sans chemin MediaStore : indexation par le scan uniquement")
            val result = integrator.integrate(items) { step -> onProgress(PortProgress(step, 0, 0)) }
            log.i("PACK", "intégration : ajoutés=${result.added} analyses=${result.featuresImported} dj=${result.djImported} introuvables=${result.notFound}")

            val keys = LocalSongIndex(shareDao.getSongKeys())
            extracted.forEach { x ->
                val e = x.track.entry
                val id = x.path?.let { shareDao.idByPath(it) } ?: keys.find(e.title, e.artist, e.durationMs)?.id
                if (id != null) {
                    resolvedCopied[e.index] = id
                } else {
                    failed[e.index] = UiText.res(R.string.port_fail_item, label(e), UiText.res(R.string.port_fail_not_in_library))
                    log.w("PACK", "titre copié non retrouvé en base : '${e.title}' chemin=${x.path}")
                }
            }
        }

        // Entrées annoncées dans le manifeste mais absentes de l'archive.
        toCopy.forEach { t ->
            val idx = t.entry.index
            if (idx !in resolvedCopied && idx !in failed && extracted.none { it.track.entry.index == idx }) {
                failed[idx] = UiText.res(R.string.port_fail_item, label(t.entry), UiText.res(R.string.port_fail_not_in_archive))
                log.w("PACK", "entrée absente de l'archive : ${t.file}")
            }
        }

        // Playlist dans l'ordre d'origine : version locale si déjà présent, sinon fichier copié.
        val ordered = LinkedHashSet<Long>()
        manifest.tracks.forEach { t ->
            val id = dup.localIds[t.entry.index] ?: resolvedCopied[t.entry.index]
            if (id != null) ordered.add(id)
        }
        log.i("PACK", "bilan : ${ordered.size} dans la playlist, ${dup.exact.size + dup.similar.size} déjà présents, ${resolvedCopied.size} copiés, ${failed.size} en échec")

        if (ordered.isEmpty()) {
            log.w("PACK", "aucun titre utilisable : aucune playlist créée")
            return Report(Source.PACK, name, -1, entries.size, 0, 0, 0, emptyList(), failed.values.toList())
        }
        return finish(
            Source.PACK, name, ordered.toList(), entries.size,
            dup.exact.size + dup.similar.size, resolvedCopied.size, emptyList(), failed.values.toList(), prompts,
        )
    }

    /** Deuxième passage sur l'archive : écrit chaque titre manquant dans MediaStore en vérifiant son SHA-256. */
    private suspend fun extractTracks(
        uri: Uri,
        toCopy: List<PackTrack>,
        extracted: MutableList<Extracted>,
        failed: MutableMap<Int, UiText>,
        onProgress: (PortProgress) -> Unit,
    ) {
        val byFile = toCopy.associateBy { it.file }
        val byAnalysis = toCopy.associateBy { it.analysisFile }
        val analyses = HashMap<Int, Pair<String?, String?>>()
        var processed = 0

        ZipInputStream(BufferedInputStream(openStream(uri), 64 * 1024)).use { zin ->
            var entry = zin.nextEntry
            while (entry != null) {
                currentCoroutineContext().ensureActive()
                val owner = byAnalysis[entry.name]
                val track = byFile[entry.name]
                when {
                    owner != null -> {
                        try {
                            val json = JSONObject(decodeUtf8(readLimited(zin, PlaylistPackFormat.MAX_ANALYSIS_BYTES)))
                            analyses[owner.entry.index] = json.optString("f").ifEmpty { null } to json.optString("j").ifEmpty { null }
                        } catch (e: Exception) {
                            log.w("EXTRACT", "analyses illisibles (${entry.name}) : ${e.message} — le titre sera ré-analysé localement")
                        }
                    }
                    track != null -> {
                        val e = track.entry
                        onProgress(PortProgress(UiText.res(R.string.port_progress_copying), processed, toCopy.size))
                        extractOne(zin, track, analyses[e.index], extracted, failed)
                        processed++
                    }
                }
                entry = zin.nextEntry
            }
        }
        onProgress(PortProgress(UiText.res(R.string.port_progress_copying), toCopy.size, toCopy.size))
        log.i("EXTRACT", "terminé : ${extracted.size} copié(s), ${failed.size} en échec sur ${toCopy.size} demandé(s)")
    }

    private suspend fun extractOne(
        zin: ZipInputStream,
        track: PackTrack,
        analysis: Pair<String?, String?>?,
        extracted: MutableList<Extracted>,
        failed: MutableMap<Int, UiText>,
    ) {
        val e = track.entry
        val tag = label(e)
        val baseName = listOf(e.artist, e.title).filter { it.isNotBlank() }.joinToString(" - ").ifBlank { "titre" }

        val pending = try {
            fileWriter.open(baseName, e.ext)
        } catch (ex: Exception) {
            failed[e.index] = UiText.res(R.string.port_fail_item, tag, UiText.res(R.string.port_fail_cannot_create))
            log.e("EXTRACT", "création impossible pour '$tag'", ex)
            // Le flux de l'entrée courante sera simplement sauté par nextEntry().
            return
        }

        var committed = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var bytes = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = zin.read(buffer)
                if (n < 0) break
                pending.out.write(buffer, 0, n)
                digest.update(buffer, 0, n)
                bytes += n
            }
            val hash = SongFileAccess.toHex(digest.digest())
            if (hash != e.sha256) {
                failed[e.index] = UiText.res(R.string.port_fail_item, tag, UiText.res(R.string.port_fail_corrupt))
                log.w("EXTRACT", "SHA-256 différent pour '$tag' : attendu=${e.sha256} obtenu=$hash ($bytes o lus, ${e.sizeBytes} o annoncés)")
            } else {
                val path = fileWriter.commit(pending)
                committed = true
                extracted += Extracted(track, path, hash, analysis?.first, analysis?.second)
                log.i("EXTRACT", "'$tag' copié ($bytes o) → $path, analyses=${analysis != null}")
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            failed[e.index] = UiText.res(R.string.port_fail_item, tag, UiText.raw(ex.message ?: ex.javaClass.simpleName))
            log.e("EXTRACT", "échec de copie de '$tag'", ex)
        } finally {
            if (!committed) fileWriter.abort(pending)
        }
    }

    // ── Dossier ───────────────────────────────────────────────────────────────

    private class FolderFile(val path: String, val name: String, val uri: Uri)

    /**
     * Crée une playlist à partir d'un dossier (sélecteur Android « choisir un dossier »), sous-dossiers inclus.
     * Chaque fichier audio est relié à un titre de la bibliothèque : (1) par son chemin réel — déduit de
     * l'identifiant de document SAF (`primary:Music/Rock` → `/storage/emulated/0/Music/Rock`), les étiquettes sont
     * alors celles déjà lues par Fostiva ; (2) sinon par ses propres étiquettes titre/artiste/durée lues dans le
     * fichier (MediaMetadataRetriever : ID3, Vorbis, MP4…) comparées à la bibliothèque. Un fichier qui n'est pas
     * dans la bibliothèque ne peut pas être lu par Fostiva : il est listé dans le rapport (dossier exclu, scan à relancer).
     */
    suspend fun importFolder(
        treeUri: Uri,
        onProgress: (PortProgress) -> Unit,
        prompts: ImportPrompts = ImportPrompts.NONE,
    ): Report = withContext(Dispatchers.IO) {
        log.begin("Playlist depuis un dossier")
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val folderName = rootId.substringAfter(':', "").trimEnd('/').substringAfterLast('/').ifBlank { DEFAULT_FOLDER_NAME }
        log.i("FOLDER", "dossier='$folderName' tree=$treeUri docId=$rootId chemin=${pathFor(rootId)}")

        onProgress(PortProgress(UiText.res(R.string.port_progress_exploring), 0, 0))
        val files = ArrayList<FolderFile>()
        walk(treeUri, rootId, 0, files, onProgress)
        log.i("FOLDER", "${files.size} fichier(s) audio trouvé(s)${if (files.size >= MAX_FOLDER_FILES) " (limite de $MAX_FOLDER_FILES atteinte)" else ""}")
        if (files.isEmpty()) throw ShareException(UiText.res(R.string.port_err_no_audio_in_folder), "0 fichier audio sous $rootId")

        val songs = songDao.getAllSongs().filter { !it.isMissing }
        val byPath = songs.associateBy { it.filePath.replace('\\', '/').lowercase() }
        val index = LocalIndex(songs)
        log.i("FOLDER", "bibliothèque locale : ${index.size} titre(s) comparables")

        val matched = ArrayList<Pair<FolderFile, SongEntity>>()
        val missing = ArrayList<UiText>()
        var tagReads = 0
        files.forEachIndexed { i, f ->
            currentCoroutineContext().ensureActive()
            onProgress(PortProgress(UiText.res(R.string.port_progress_recognizing), i, files.size))
            val byFile = byPath[f.path.lowercase()]
            if (byFile != null) {
                matched += f to byFile
                return@forEachIndexed
            }
            var found: SongEntity? = null
            if (tagReads < MAX_TAG_READS) {
                tagReads++
                val tags = readTags(f)
                if (tags != null) {
                    val m = index.find(tags)
                    if (m != null) {
                        found = m.song
                        log.i("FOLDER", "'${f.name}' reconnu par ses étiquettes (« ${tags.label} ») → id=${m.song.id} par ${m.how}")
                    }
                }
            }
            if (found != null) {
                matched += f to found
            } else {
                missing += UiText.res(R.string.port_missing_not_in_library, f.name)
                log.w("FOLDER", "'${f.path}' non reconnu (chemin inconnu, étiquettes sans correspondance)")
            }
        }
        log.i("FOLDER", "bilan : ${matched.size} reconnu(s), ${missing.size} absent(s), $tagReads lecture(s) d'étiquettes")

        if (matched.isEmpty()) {
            log.w("FOLDER", "aucun fichier relié à la bibliothèque : aucune playlist créée")
            return@withContext Report(Source.FOLDER, folderName, -1, files.size, 0, 0, 0, missing, emptyList())
        }
        // Ordre naturel d'un album : par dossier, puis disque, n° de piste (0 = inconnu → en fin), titre.
        val ordered = matched
            .sortedWith(
                compareBy<Pair<FolderFile, SongEntity>>({ it.first.path.substringBeforeLast('/').lowercase() })
                    .thenBy { it.second.discNumber }
                    .thenBy { if (it.second.trackNumber > 0) it.second.trackNumber else Int.MAX_VALUE }
                    .thenBy { it.second.title.lowercase() },
            )
            .map { it.second.id }
            .distinct()
        finish(Source.FOLDER, folderName, ordered, files.size, ordered.size, 0, missing, emptyList(), prompts)
    }

    /** Parcourt le dossier (profondeur et nombre de fichiers bornés) via les requêtes DocumentsContract. */
    private suspend fun walk(tree: Uri, docId: String, depth: Int, out: MutableList<FolderFile>, onProgress: (PortProgress) -> Unit) {
        if (depth > MAX_FOLDER_DEPTH || out.size >= MAX_FOLDER_FILES) return
        currentCoroutineContext().ensureActive()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val subDirs = ArrayList<String>()
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        context.contentResolver.query(children, columns, null, null, null)?.use { c ->
            while (c.moveToNext() && out.size < MAX_FOLDER_FILES) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2).orEmpty()
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    subDirs += id
                } else if (mime.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS) {
                    out += FolderFile(pathFor(id), name, DocumentsContract.buildDocumentUriUsingTree(tree, id))
                }
            }
        }
        onProgress(PortProgress(UiText.res(R.string.port_progress_exploring_count, out.size), 0, 0))
        subDirs.sorted().forEach { walk(tree, it, depth + 1, out, onProgress) }
    }

    /** `primary:Music/A` → `/storage/emulated/0/Music/A` ; `1A2B-3C4D:Music` → `/storage/1A2B-3C4D/Music` ; `raw:/x` → `/x`. */
    private fun pathFor(docId: String): String {
        val volume = docId.substringBefore(':')
        val relative = docId.substringAfter(':', "")
        val root = when {
            volume.equals("raw", ignoreCase = true) -> return relative
            volume.equals("primary", ignoreCase = true) -> Environment.getExternalStorageDirectory().path
            else -> "/storage/$volume"
        }
        return if (relative.isEmpty()) root else "$root/$relative"
    }

    /** Étiquettes lues dans le fichier lui-même (null si illisible). */
    private fun readTags(file: FolderFile): M3uCodec.Item? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, file.uri)
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
                .ifEmpty { M3uCodec.stem(file.name) }
            val artist = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)).orEmpty().trim()
            val secs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?.let { (it / 1000).toInt() }?.takeIf { it > 0 } ?: M3uCodec.UNKNOWN_DURATION
            M3uCodec.Item(file.path, title, artist, "", secs, listOf(artist, title).filter { it.isNotBlank() }.joinToString(" - "))
        } finally {
            retriever.release()
        }
    }.getOrNull()

    // ── Lecture du fichier source ─────────────────────────────────────────────

    private fun openStream(uri: Uri): InputStream =
        context.contentResolver.openInputStream(uri)
            ?: throw ShareException(UiText.res(R.string.port_err_cannot_open), "openInputStream a renvoyé null pour $uri")

    /** Signature ZIP « PK\u0003\u0004 » (une archive vide ou un M3U ne la portent pas). */
    private fun looksLikeZip(uri: Uri): Boolean = openStream(uri).use { input ->
        val head = ByteArray(4)
        input.read(head) == 4 &&
                head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte()
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** Premier passage : le manifeste est la première entrée d'un pack Fostiva ; on n'en parcourt que quelques-unes. */
    private fun readManifestText(uri: Uri): String? {
        ZipInputStream(BufferedInputStream(openStream(uri))).use { zin ->
            var scanned = 0
            var entry = zin.nextEntry
            while (entry != null && scanned < MAX_ENTRIES_SCANNED) {
                if (entry.name == PlaylistPackFormat.MANIFEST_NAME) {
                    return decodeUtf8(readLimited(zin, PlaylistPackFormat.MAX_MANIFEST_BYTES))
                }
                scanned++
                entry = zin.nextEntry
            }
        }
        return null
    }

    private fun readLimited(input: InputStream, max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > max) throw ShareException(UiText.res(R.string.port_err_too_big), "plus de $max octets lus")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun decodeUtf8(bytes: ByteArray): String = String(bytes, Charsets.UTF_8)

    private fun freeBytes(): Long =
        runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(-1L)

    private fun mb(bytes: Long): String = "%.0f".format(bytes / 1_048_576.0)

    private fun label(e: ManifestEntry): String =
        listOf(e.artist, e.title).filter { it.isNotBlank() }.joinToString(" - ").ifBlank { "Titre sans nom" }

    // ── Retrouver un morceau local à partir d'une entrée M3U ──────────────────

    /**
     * Index en mémoire de la bibliothèque locale, du critère le plus fiable au moins fiable :
     * chemin exact → fin de chemin / nom de fichier → titre + artiste → libellé « Artiste - Titre » → titre seul.
     * Quand la durée est connue elle doit coïncider ([SongMatcher.sameDuration]) ; sinon on n'accepte
     * qu'un candidat UNIQUE (jamais de choix au hasard entre deux morceaux homonymes).
     */
    private class LocalIndex(songs: List<SongEntity>) {
        class Match(val song: SongEntity, val how: String)

        val size: Int = songs.size

        private val byPath: Map<String, SongEntity> = songs.associateBy { it.filePath.replace('\\', '/').lowercase() }
        private val byName: Map<String, List<SongEntity>> = songs.groupBy { M3uCodec.baseName(it.filePath).lowercase() }
        private val byKey: Map<String, List<SongEntity>> =
            songs.mapNotNull { s -> SongMatcher.key(s.title, s.artist)?.let { it to s } }.groupBy({ it.first }, { it.second })
        private val byLabel: Map<String, List<SongEntity>> =
            songs.map { SongMatcher.normalize("${it.artist} ${it.title}") to it }.groupBy({ it.first }, { it.second })
        private val byTitle: Map<String, List<SongEntity>> =
            songs.mapNotNull { s -> SongMatcher.normalize(s.title).takeIf { it.isNotEmpty() }?.let { it to s } }
                .groupBy({ it.first }, { it.second })

        fun find(item: M3uCodec.Item): Match? {
            val path = item.path.replace('\\', '/')
            byPath[path.lowercase()]?.let { return Match(it, "chemin exact") }

            val sameName = byName[M3uCodec.baseName(path).lowercase()].orEmpty()
            if (sameName.isNotEmpty()) {
                val relative = path.trimStart('/').lowercase()
                sameName.firstOrNull { it.filePath.replace('\\', '/').lowercase().endsWith("/$relative") }
                    ?.let { return Match(it, "fin de chemin") }
                val byDuration = sameName.filter { durationOk(item, it) }
                if (byDuration.size == 1) return Match(byDuration[0], "nom de fichier + durée")
                if (item.durationSecs <= 0 && sameName.size == 1) return Match(sameName[0], "nom de fichier")
            }

            SongMatcher.key(item.title, item.artist)
                ?.let { pick(byKey[it], item) }
                ?.let { return Match(it, "titre + artiste") }

            if (item.label.isNotBlank()) {
                pick(byLabel[SongMatcher.normalize(item.label)], item)?.let { return Match(it, "libellé") }
            }

            if (item.artist.isBlank()) {
                val title = SongMatcher.normalize(item.title)
                if (title.isNotEmpty()) pick(byTitle[title], item)?.let { return Match(it, "titre seul") }
            }
            return null
        }

        private fun durationOk(item: M3uCodec.Item, song: SongEntity): Boolean =
            item.durationSecs > 0 && SongMatcher.sameDuration(item.durationSecs * 1000L, song.durationMs)

        private fun pick(candidates: List<SongEntity>?, item: M3uCodec.Item): SongEntity? {
            if (candidates.isNullOrEmpty()) return null
            return if (item.durationSecs > 0) candidates.firstOrNull { durationOk(item, it) } else candidates.singleOrNull()
        }
    }

    private companion object {
        const val DEFAULT_NAME = "Playlist importée"
        const val DEFAULT_FOLDER_NAME = "Dossier importé"
        const val MAX_FOLDER_DEPTH = 8
        const val MAX_FOLDER_FILES = 20_000
        const val MAX_TAG_READS = 500
        val AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "alac", "aiff")
        const val MAX_M3U_BYTES = 8L * 1024 * 1024
        const val MAX_ENTRIES_SCANNED = 50
    }
}