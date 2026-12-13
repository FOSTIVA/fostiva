package com.fostiva.app.metadata

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import com.fostiva.app.R
import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.audio.QueueManager
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.i18n.UiText
import com.fostiva.app.util.ArtworkExtractor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Orchestrateur de la modification des métadonnées (tags, pochette, nom, dossier).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER
 * ════════════════════════════════════════════════════════════════════
 * RÈGLE D'OR : base Fostiva == fichier réel, à chaque instant. Pour chaque piste, dans l'ordre :
 *   1. tags/pochette écrits dans le fichier ([SongTagWriter]) → la base reprend ce qui a été RELU ;
 *   2. renommage / déplacement par MediaStore (même id, donc favoris, playlists, historique, analyses
 *      Shuffle et DJ IA — toutes liées à song_id — restent attachés à la piste) → la base reçoit le nouveau
 *      chemin tout de suite après.
 * Si une étape échoue, les étapes précédentes sont déjà reflétées en base : jamais de divergence.
 *
 * AUTORISATION (compatible Play Store, aucune permission « tous les fichiers ») : Android demande une
 * confirmation système unique pour tout le lot ([MediaStore.createWriteRequest], Android 11+). Elle est
 * demandée AVANT de toucher au premier fichier ; si elle est refusée, rien n'est modifié.
 *
 * MORCEAU EN COURS : la piste qui joue et la suivante ([protectedIds]) ne sont ni réécrites, ni
 * renommées, ni déplacées : leur demande attend dans [PendingEditStore] et est appliquée automatiquement
 * dès qu'elles ne sont plus protégées (changement de morceau, arrêt de la lecture, prochain lancement).
 *
 * Toutes les étapes sont journalisées dans le fichier de logs commun (catégorie TAGS).
 */
@Singleton
class SongMetadataManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val songRepository: SongRepository,
    private val tagWriter: SongTagWriter,
    private val artworkExtractor: ArtworkExtractor,
    private val queueManager: QueueManager,
    private val log: TagsLog,
    @ApplicationScope private val appScope: CoroutineScope,
) {

    /** Demande d'autorisation d'écriture à présenter à l'utilisateur (dialogue système). */
    data class GrantRequest(val id: Long, val uris: List<Uri>, val reason: String)

    /** État d'avancement affiché par l'interface. [finished] = bilan final, à fermer par l'utilisateur. */
    data class Progress(
        val total: Int,
        val done: Int,
        val current: String,
        val finished: Boolean = false,
        val ok: Int = 0,
        val failures: List<UiText> = emptyList(),
        val deferred: List<String> = emptyList(),
    )

    private sealed interface Applied {
        data class Done(val song: Song) : Applied
        data class Partial(val song: Song, val reason: String, val userReason: UiText = UiText.raw(reason)) : Applied
        data class Failed(val reason: String, val userReason: UiText = UiText.raw(reason)) : Applied
    }

    private sealed interface MoveOutcome {
        data object Unchanged : MoveOutcome
        data class Moved(val path: String, val sizeBytes: Long, val modifiedMs: Long, val name: String, val relPath: String) : MoveOutcome
        data class Failed(val reason: String, val userReason: UiText = UiText.raw(reason)) : MoveOutcome
    }

    private companion object {
        const val TAG = "Gestionnaire"
        const val ART_MAX_SIDE = 1400
        const val ART_DIR = "pending_art"
    }

    private val opMutex = Mutex()
    private val pendingStore = PendingEditStore(context, log)
    private val grantSeq = AtomicLong(0)

    private val _grant = MutableStateFlow<GrantRequest?>(null)
    val grantRequest: StateFlow<GrantRequest?> = _grant.asStateFlow()
    private var grantDeferred: CompletableDeferred<Boolean>? = null
    private val declinedIds = HashSet<Long>()

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private val _events = MutableSharedFlow<UiText>(extraBufferCapacity = 16)
    val events: SharedFlow<UiText> = _events.asSharedFlow()

    init {
        log.section("Métadonnées — gestionnaire démarré (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, " +
                "édition ${if (TagSupport.isDeviceSupported()) "supportée" else "NON supportée"}, ${pendingStore.pendingSongCount()} piste(s) en attente)")
        // Reprise des modifications différées dès que les pistes ne sont plus protégées par la lecture.
        appScope.launch {
            FostivaMediaService.playbackState
                .map { protectedIds() }
                .distinctUntilChanged()
                .collect { prot ->
                    if (pendingStore.isNotEmpty()) {
                        log.i("File d'attente", "protection de lecture = $prot → tentative de reprise")
                        drainPending()
                    }
                }
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // API publique
    // ═══════════════════════════════════════════════════════════════════

    /** Lance une édition (asynchrone). Le suivi passe par [progress], [events] et [grantRequest]. */
    fun launch(request: EditRequest) {
        appScope.launch { execute(request) }
    }

    fun dismissProgress() {
        _progress.value = null
    }

    /** Réponse au dialogue système d'autorisation (appelée par [grantRequest]'s host). */
    fun onGrantResult(granted: Boolean) {
        val req = _grant.value ?: return
        log.i("Autorisation", "réponse de l'utilisateur à la demande #${req.id} : ${if (granted) "ACCORDÉE" else "REFUSÉE"} (${req.uris.size} fichier(s))")
        _grant.value = null
        grantDeferred?.complete(granted)
        grantDeferred = null
    }

    /** L'ouverture du dialogue système a échoué (ex. aucune activité) : équivaut à un refus. */
    fun onGrantError(t: Throwable) {
        log.e("Autorisation", "impossible d'ouvrir le dialogue système", t)
        onGrantResult(false)
    }

    /**
     * Prépare l'image choisie dans la galerie : décodée, réduite (1400 px max) et enregistrée en JPEG dans
     * filesDir/pending_art — un fichier à nous, qui survit à l'attente d'une modification différée.
     */
    suspend fun importArtwork(source: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                log.w("Pochette", "image illisible : $source")
                return@withContext null
            }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > ART_MAX_SIDE * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = context.contentResolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return@withContext null
            val scale = ART_MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
            val dir = File(context.filesDir, ART_DIR).apply { mkdirs() }
            val out = File(dir, "art_${System.currentTimeMillis()}.jpg")
            out.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            log.i("Pochette", "image importée : ${bounds.outWidth}×${bounds.outHeight} → ${out.name} (${out.length()} octets)")
            out.absolutePath
        } catch (t: Throwable) {
            log.e("Pochette", "import de l'image impossible", t)
            null
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // Exécution d'une demande
    // ═══════════════════════════════════════════════════════════════════

    private suspend fun execute(req: EditRequest) {
        opMutex.withLock {
            log.section("ÉDITION de ${req.songIds.size} piste(s)")
            log.i(TAG, "demande : ${req.describe()}")
            val t0 = SystemClock.elapsedRealtime()

            val songs = req.songIds.mapNotNull { songRepository.findById(it) }
            val missing = req.songIds.size - songs.size
            if (missing > 0) log.w(TAG, "$missing piste(s) introuvable(s) en base — ignorée(s)")
            if (songs.isEmpty()) {
                _progress.value = Progress(0, 0, "", finished = true, failures = listOf(UiText.res(R.string.meta_fail_no_valid_track)))
                return@withLock
            }

            val prot = protectedIds()
            val (deferred, immediate) = songs.partition { it.id in prot }
            log.i(TAG, "protégées par la lecture (différées) : ${deferred.map { it.id }} — immédiates : ${immediate.size}")

            // ── Autorisation système pour TOUT le lot, avant de toucher au moindre fichier ──
            val needGrant = songs.filter { !canWrite(Uri.parse(it.mediaStoreUri)) }
            if (needGrant.isNotEmpty()) {
                log.i("Autorisation", "${needGrant.size}/${songs.size} fichier(s) sans accès en écriture → demande système")
                val granted = requestGrant(needGrant.map { Uri.parse(it.mediaStoreUri) }, "modifier ${songs.size} piste(s)")
                if (!granted) {
                    log.w("Autorisation", "refusée — AUCUN fichier modifié")
                    _progress.value = Progress(songs.size, 0, "", finished = true,
                        failures = listOf(UiText.res(R.string.meta_fail_permission_denied)))
                    return@withLock
                }
            } else {
                log.i("Autorisation", "accès en écriture déjà disponible pour les ${songs.size} fichier(s)")
            }

            // ── Pistes immédiates ──
            val updated = ArrayList<Song>()
            // [failures] = textes d'interface (UiText, résolus par l'écran) ; [failureLogs] = même information,
            // en texte technique lisible pour le fichier de logs.
            val failures = ArrayList<UiText>()
            val failureLogs = ArrayList<String>()
            var ok = 0
            immediate.forEachIndexed { i, s ->
                _progress.value = Progress(immediate.size, i, s.displayTitle)
                when (val r = applyOne(s, req)) {
                    is Applied.Done -> { ok++; updated += r.song }
                    is Applied.Partial -> {
                        ok++; updated += r.song
                        failures += UiText.res(R.string.meta_failure_item, s.displayTitle, r.userReason)
                        failureLogs += "#${s.id} « ${s.displayTitle} » — avertissement : ${r.reason}"
                    }
                    is Applied.Failed -> {
                        failures += UiText.res(R.string.meta_failure_item, s.displayTitle, r.userReason)
                        failureLogs += "#${s.id} « ${s.displayTitle} » — échec : ${r.reason}"
                    }
                }
            }
            if (updated.isNotEmpty()) refreshQueue(updated)

            // ── Pistes protégées : file d'attente persistante ──
            if (deferred.isNotEmpty()) {
                pendingStore.add(req.copy(songIds = deferred.map { it.id }))
                log.i(TAG, "${deferred.size} piste(s) différée(s) jusqu'à la fin de leur lecture : ${deferred.map { "'${it.displayTitle.take(30)}'(${it.id})" }}")
            }

            val summary = Progress(
                total = songs.size, done = songs.size, current = "", finished = true, ok = ok,
                failures = failures,
                deferred = deferred.map { it.displayTitle },
            )
            log.i(TAG, "BILAN : $ok réussie(s), ${failures.size} échec(s)/avertissement(s), ${deferred.size} différée(s) — ${SystemClock.elapsedRealtime() - t0} ms")
            failureLogs.forEach { log.w(TAG, "bilan — $it") }

            if (failures.isEmpty() && deferred.isEmpty()) {
                _progress.value = null
                _events.tryEmit(if (ok == 1) UiText.res(R.string.meta_event_saved) else UiText.plural(R.plurals.meta_event_many, ok))
            } else {
                _progress.value = summary
            }
            cleanupArtwork(req.artworkFile)
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // Une piste
    // ═══════════════════════════════════════════════════════════════════

    private suspend fun applyOne(listed: Song, req: EditRequest): Applied = withContext(Dispatchers.IO) {
        val id = listed.id
        var song = songRepository.findById(id) ?: return@withContext Applied.Failed("introuvable en base", UiText.res(R.string.meta_fail_not_in_library))
        val uri = Uri.parse(song.mediaStoreUri)
        val ext = TagSupport.extensionOf(song)
        log.section("Piste #$id « ${song.displayTitle} »")
        log.i(TAG, "#$id avant : chemin='${song.filePath}' format=$ext titre='${song.title}' artiste='${song.artist}' " +
                "artisteAlbum='${song.albumArtist}' album='${song.album}' genre='${song.genre}' année=${song.year} " +
                "piste=${song.trackNumber} disque=${song.discNumber} taille=${song.fileSizeBytes}")

        // ── 1. Tags + pochette ──
        if (req.hasTagWork) {
            if (ext !in TagSupport.EDITABLE_EXTENSIONS) {
                return@withContext Applied.Failed("format « $ext » non modifiable", UiText.res(R.string.meta_fail_format, ext))
            }
            val artFile = req.artworkFile?.let { File(it) }
            if (req.artwork == ArtworkAction.REPLACE && (artFile == null || !artFile.exists())) {
                return@withContext Applied.Failed("image de pochette introuvable", UiText.res(R.string.meta_fail_artwork_missing))
            }
            when (val w = tagWriter.write(uri, ext, id, req.patch, req.artwork, artFile)) {
                is SongTagWriter.Result.Failed -> {
                    log.w(TAG, "#$id ÉCHEC tags : ${w.reason} (fichier d'origine ${if (w.originalTouched) "POSSIBLEMENT ALTÉRÉ" else "intact"})")
                    return@withContext Applied.Failed(w.reason, w.userReason)
                }
                is SongTagWriter.Result.Ok -> {
                    val rb = w.readback
                    val p = req.patch
                    song = song.copy(
                        title = if (p.title != null) rb.title.ifBlank { song.title } else song.title,
                        artist = if (p.artist != null) rb.artist else song.artist,
                        albumArtist = if (p.albumArtist != null) rb.albumArtist else song.albumArtist,
                        album = if (p.album != null) rb.album else song.album,
                        genre = if (p.genre != null) rb.genre else song.genre,
                        year = if (p.year != null) rb.year else song.year,
                        trackNumber = if (p.trackNumber != null) rb.trackNumber else song.trackNumber,
                        discNumber = if (p.discNumber != null) rb.discNumber else song.discNumber,
                        fileSizeBytes = w.newSizeBytes,
                        lastModifiedAt = System.currentTimeMillis(),
                    )
                    if (req.artwork != ArtworkAction.KEEP) {
                        artworkExtractor.evictCache(id)
                        val newArt = if (req.artwork == ArtworkAction.REMOVE) null else artworkExtractor.extractAndCache(song)
                        song = song.copy(artworkPath = newArt)
                        log.i(TAG, "#$id pochette ${req.artwork} → cache='${newArt ?: "aucune"}'")
                    }
                    songRepository.updateSong(song)
                    log.i(TAG, "#$id base mise à jour d'après la RELECTURE du fichier (${w.millis} ms) : titre='${song.title}' " +
                            "artiste='${song.artist}' album='${song.album}' genre='${song.genre}' année=${song.year} piste=${song.trackNumber}")
                }
            }
        }

        // ── 2. Renommage / déplacement ──
        val wantName = req.renameTo?.takeIf { it.isNotBlank() }?.let { "$it.$ext" }
        val wantRel: String? = when (req.move.mode) {
            MoveMode.NONE -> null
            MoveMode.FIXED -> TagSupport.buildRelativePath(req.move.baseDir, req.move.subPath)
            MoveMode.ARTIST_ALBUM -> {
                val artist = TagSupport.sanitizeFolder(song.albumArtist.ifBlank { song.artist }).ifBlank { "Artiste inconnu" }
                val album = TagSupport.sanitizeFolder(song.album).ifBlank { "Album inconnu" }
                "Music/$artist/$album/"
            }
        }
        if (wantName != null || wantRel != null) {
            when (val m = moveViaMediaStore(uri, wantName, wantRel)) {
                MoveOutcome.Unchanged -> log.i(TAG, "#$id nom et dossier déjà conformes — rien à déplacer")
                is MoveOutcome.Failed -> {
                    log.w(TAG, "#$id ÉCHEC renommage/déplacement : ${m.reason}")
                    return@withContext if (req.hasTagWork) Applied.Partial(song, "tags enregistrés, mais ${m.reason}", UiText.res(R.string.meta_fail_tags_but, m.userReason))
                    else Applied.Failed(m.reason, m.userReason)
                }
                is MoveOutcome.Moved -> {
                    val oldPath = song.filePath
                    song = song.copy(
                        filePath = m.path,
                        fileSizeBytes = if (m.sizeBytes > 0) m.sizeBytes else song.fileSizeBytes,
                        lastModifiedAt = maxOf(m.modifiedMs, System.currentTimeMillis()),
                    )
                    try {
                        songRepository.updateSong(song)
                    } catch (t: Throwable) {
                        log.e(TAG, "#$id fichier déplacé MAIS mise à jour du chemin en base impossible ('$oldPath' → '${m.path}')", t)
                        return@withContext Applied.Partial(song, "fichier déplacé mais base non mise à jour (${t.message})", UiText.res(R.string.meta_fail_moved_db))
                    }
                    log.i(TAG, "#$id déplacé/renommé : '$oldPath' → '${m.path}' (nom='${m.name}', dossier='${m.relPath}') — base mise à jour")
                }
            }
        }

        log.i(TAG, "#$id TERMINÉ — chemin='${song.filePath}'")
        Applied.Done(song)
    }

    /** Renomme et/ou déplace via MediaStore (même id de média). Voir la limite des dossiers : [TagSupport.moveBaseDirs]. */
    private fun moveViaMediaStore(uri: Uri, newName: String?, newRel: String?): MoveOutcome {
        val cr = context.contentResolver
        return try {
            var curName = ""
            var curRel = ""
            cr.query(uri, arrayOf(MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.RELATIVE_PATH), null, null, null)?.use {
                if (it.moveToFirst()) { curName = it.getString(0).orEmpty(); curRel = it.getString(1).orEmpty() }
            }
            val targetName = newName ?: curName
            val targetRel = newRel ?: curRel
            if (targetName == curName && targetRel == curRel) return MoveOutcome.Unchanged

            val finalName = uniqueName(uri, targetRel, targetName)
            if (finalName != targetName) log.w("Déplacement", "« $targetName » existe déjà dans '$targetRel' → « $finalName »")
            val values = ContentValues()
            if (finalName != curName) values.put(MediaStore.Audio.Media.DISPLAY_NAME, finalName)
            if (targetRel != curRel) values.put(MediaStore.Audio.Media.RELATIVE_PATH, targetRel)
            log.i("Déplacement", "MediaStore.update : '$curRel$curName' → '$targetRel$finalName'")
            val rows = cr.update(uri, values, null, null)
            if (rows <= 0) return MoveOutcome.Failed("MediaStore a refusé la modification (0 ligne mise à jour)", UiText.res(R.string.meta_fail_move_refused))

            var path = ""; var size = 0L; var modified = 0L; var name = finalName; var rel = targetRel
            cr.query(
                uri,
                arrayOf(MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.RELATIVE_PATH),
                null, null, null,
            )?.use {
                if (it.moveToFirst()) {
                    path = it.getString(0).orEmpty(); size = it.getLong(1); modified = it.getLong(2) * 1000L
                    name = it.getString(3) ?: name; rel = it.getString(4) ?: rel
                }
            }
            if (path.isBlank()) return MoveOutcome.Failed("nouveau chemin illisible après la modification", UiText.res(R.string.meta_fail_path_unreadable))
            MoveOutcome.Moved(path, size, modified, name, rel)
        } catch (e: IllegalArgumentException) {
            MoveOutcome.Failed("dossier refusé par Android (${e.message}) — dossiers autorisés : ${TagSupport.moveBaseDirs.joinToString(", ")}", UiText.res(R.string.meta_fail_folder_refused, TagSupport.moveBaseDirs.joinToString(", ")))
        } catch (e: SecurityException) {
            MoveOutcome.Failed("accès refusé (${e.message})", UiText.res(R.string.meta_fail_access_denied))
        } catch (e: Exception) {
            log.e("Déplacement", "exception MediaStore", e)
            MoveOutcome.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Évite un conflit de nom : « Titre.mp3 » → « Titre (2).mp3 » si le dossier de destination le contient déjà. */
    private fun uniqueName(uri: Uri, rel: String, name: String): String {
        val selfId = runCatching { ContentUris.parseId(uri) }.getOrDefault(-1L)
        fun exists(n: String): Boolean =
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.RELATIVE_PATH} = ? AND ${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media._ID} != ?",
                arrayOf(rel, n, selfId.toString()), null,
            )?.use { it.count > 0 } ?: false
        if (!exists(name)) return name
        val base = name.substringBeforeLast('.', name)
        val dot = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var n = 2
        while (exists("$base ($n)$dot") && n < 999) n++
        return "$base ($n)$dot"
    }

    // ═══════════════════════════════════════════════════════════════════
    // Protection de la lecture + reprise des modifications différées
    // ═══════════════════════════════════════════════════════════════════

    /** Piste en cours + piste suivante : jamais touchées pendant qu'elles jouent / sont préchargées. */
    private fun protectedIds(): Set<Long> {
        if (FostivaMediaService.playbackState.value is PlaybackState.Idle) return emptySet()
        val ids = HashSet<Long>()
        queueManager.currentSong?.let { ids.add(it.id) }
        queueManager.peekNext()?.let { ids.add(it.id) }
        return ids
    }

    private suspend fun drainPending() {
        opMutex.withLock {
            if (!pendingStore.isNotEmpty() || !TagSupport.isDeviceSupported()) return@withLock
            val prot = protectedIds()
            val needGrant = LinkedHashMap<Long, Uri>()
            var applied = 0

            for (req in pendingStore.all()) {
                val ready = req.songIds.filter { it !in prot }
                if (ready.isEmpty()) continue
                log.section("REPRISE de ${ready.size} modification(s) différée(s) (protégées encore : ${req.songIds.size - ready.size})")
                val done = HashSet<Long>()
                val updated = ArrayList<Song>()
                for (id in ready) {
                    val song = songRepository.findById(id)
                    if (song == null) {
                        log.w("File d'attente", "#$id n'existe plus en base — demande abandonnée"); done += id; continue
                    }
                    val uri = Uri.parse(song.mediaStoreUri)
                    if (!canWrite(uri)) {
                        if (id !in declinedIds) needGrant[id] = uri
                        log.w("File d'attente", "#$id : accès en écriture manquant → demande d'autorisation à l'utilisateur")
                        continue
                    }
                    when (val r = applyOne(song, req)) {
                        is Applied.Done -> { updated += r.song; done += id; applied++
                            _events.tryEmit(UiText.res(R.string.meta_event_applied, r.song.displayTitle)) }
                        is Applied.Partial -> { updated += r.song; done += id; applied++
                            _events.tryEmit(UiText.res(R.string.meta_failure_item, r.song.displayTitle, r.userReason)) }
                        is Applied.Failed -> { done += id
                            _events.tryEmit(UiText.res(R.string.meta_event_deferred_failed, song.displayTitle, r.userReason)) }
                    }
                }
                if (updated.isNotEmpty()) refreshQueue(updated)
                pendingStore.removeIds(req, done)
                cleanupArtwork(req.artworkFile)
            }
            log.i("File d'attente", "reprise terminée : $applied appliquée(s), ${needGrant.size} en attente d'autorisation")
            if (needGrant.isNotEmpty() && _grant.value == null) postGrantAsync(needGrant)
        }
    }

    /** Demande non bloquante (reprise en arrière-plan) : à la réponse positive, on retente la reprise. */
    private fun postGrantAsync(wanted: Map<Long, Uri>) {
        val d = CompletableDeferred<Boolean>()
        grantDeferred = d
        _grant.value = GrantRequest(grantSeq.incrementAndGet(), wanted.values.toList(), "appliquer ${wanted.size} modification(s) en attente")
        log.i("Autorisation", "demande #${_grant.value?.id} publiée pour ${wanted.size} fichier(s) en attente")
        appScope.launch {
            if (d.await()) drainPending() else {
                declinedIds += wanted.keys
                log.w("Autorisation", "refusée pour les modifications en attente — elles restent en file jusqu'au prochain lancement")
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // Utilitaires
    // ═══════════════════════════════════════════════════════════════════

    private suspend fun requestGrant(uris: List<Uri>, reason: String): Boolean {
        _grant.first { it == null } // une seule demande à la fois
        val d = CompletableDeferred<Boolean>()
        grantDeferred = d
        val req = GrantRequest(grantSeq.incrementAndGet(), uris, reason)
        log.i("Autorisation", "demande #${req.id} : ${uris.size} fichier(s) — $reason")
        _grant.value = req
        return d.await()
    }

    /** true si l'app peut déjà écrire dans ce média (fichier créé par Fostiva ou autorisation précédemment accordée). */
    private fun canWrite(uri: Uri): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "rw")?.use { true } ?: false
    } catch (e: Exception) {
        false
    }

    /** Les objets Song de la file de lecture sont des copies : on les remplace par les versions à jour. */
    private fun refreshQueue(updated: List<Song>) {
        val n = queueManager.refreshSongs(updated.associateBy { it.id })
        log.i("File de lecture", "$n entrée(s) rafraîchie(s) pour ${updated.size} piste(s) modifiée(s)")
    }

    private fun cleanupArtwork(path: String?) {
        if (path == null || pendingStore.referencesArtwork(path)) return
        runCatching { File(path).delete() }
    }
}