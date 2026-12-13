package com.fostiva.app.deletion

import android.content.Context
import android.net.Uri
import android.os.Build
import com.fostiva.app.R
import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.data.model.Song
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.data.repository.SongRepository
import com.fostiva.app.di.ApplicationScope
import com.fostiva.app.i18n.UiText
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Gestionnaire de suppression de fichiers audio.
 *
 * NOUVEAU FICHIER. Point d'entrée unique pour une chanson OU une sélection (menus ⋮, via LocalSongDeleter) :
 *
 *  1. [request] : refuse sous Android 11 ; sinon, page de confirmation Fostiva ([pending]) sauf si l'utilisateur
 *     l'a désactivée dans Préférences › Bibliothèque ;
 *  2. [confirm] : UNE seule demande d'autorisation système pour tout le lot (MediaStore.createDeleteRequest) —
 *     Android l'affiche toujours, même sans notre confirmation ; c'est lui qui supprime les fichiers ;
 *  3. contrôle : on vérifie fichier par fichier ce qui a réellement disparu ;
 *  4. lecture : le morceau en cours supprimé est remplacé par le suivant (ou la lecture s'arrête), et tous les
 *     morceaux supprimés quittent la file ([FostivaMediaService.purgeSongs]) ;
 *  5. base : les chansons réellement supprimées sont retirées (playlists et analyses suivent en cascade).
 *
 * Même modèle que SongMetadataManager (états exposés en StateFlow, autorisation pilotée par un hôte Compose).
 */
@Singleton
class SongDeletionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val songRepository: SongRepository,
    private val userPreferences: UserPreferences,
    private val log: DeleteLog,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    /** Demande en attente de la confirmation Fostiva. */
    data class DeleteRequest(val songs: List<Song>)

    /** Demande d'autorisation système (une seule à la fois). */
    data class GrantRequest(val id: Long, val uris: List<Uri>, val reason: String = "")

    /** Avancement : [finished] = bilan affiché ; [failures] = fichiers qui n'ont pas pu être supprimés. */
    data class Progress(
        val total: Int,
        val phase: String,
        val finished: Boolean = false,
        val deleted: Int = 0,
        val failures: List<UiText> = emptyList(),
    )

    private companion object {
        const val TAG_REQ = "Demande"
        const val TAG_CONFIRM = "Confirmation"
        const val TAG_GRANT = "Autorisation"
        const val TAG_FILES = "Fichiers"
        const val TAG_PLAY = "Lecture"
        const val TAG_DB = "Base"
        const val TAG_RESULT = "Bilan"
    }

    private val opMutex = Mutex()
    private val grantSeq = AtomicLong(0)

    private val _pending = MutableStateFlow<DeleteRequest?>(null)
    val pending: StateFlow<DeleteRequest?> = _pending.asStateFlow()

    private val _blocker = MutableStateFlow<UiText?>(null)
    val blocker: StateFlow<UiText?> = _blocker.asStateFlow()

    private val _grant = MutableStateFlow<GrantRequest?>(null)
    val grantRequest: StateFlow<GrantRequest?> = _grant.asStateFlow()
    private var grantDeferred: CompletableDeferred<Boolean>? = null

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private val _events = MutableSharedFlow<UiText>(extraBufferCapacity = 16)
    val events: SharedFlow<UiText> = _events.asSharedFlow()

    init {
        log.section("Suppression — gestionnaire démarré (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, " +
                "suppression ${if (isSupported()) "supportée" else "NON supportée (Android 11 minimum)"})")
    }

    private fun isSupported() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    // ═══════════════════════════════════════════════════════════════════
    // API publique
    // ═══════════════════════════════════════════════════════════════════

    /** Point d'entrée des menus ⋮ : une chanson ou une sélection. */
    fun request(songs: List<Song>) {
        val unique = songs.distinctBy { it.id }
        log.section("Suppression demandée — ${unique.size} chanson(s)")
        unique.take(12).forEach { log.i(TAG_REQ, "• #${it.id} « ${it.displayTitle} » — ${it.displayArtist} (${it.filePath})") }
        if (unique.size > 12) log.i(TAG_REQ, "… et ${unique.size - 12} autre(s)")
        if (unique.isEmpty()) {
            log.w(TAG_REQ, "liste vide — rien à faire")
            return
        }
        if (!isSupported()) {
            log.w(TAG_REQ, "REFUSÉ : Android ${Build.VERSION.SDK_INT} < 30 — suppression non supportée")
            _blocker.value = UiText.res(R.string.delete_blocker_android11)
            return
        }
        appScope.launch {
            val confirm = userPreferences.confirmBeforeDelete.first()
            if (confirm) {
                log.i(TAG_CONFIRM, "confirmation Fostiva activée → page de confirmation affichée")
                _pending.value = DeleteRequest(unique)
            } else {
                log.i(TAG_CONFIRM, "confirmation Fostiva désactivée (préférences) → on passe directement à l'autorisation système")
                execute(unique)
            }
        }
    }

    /** « Supprimer » sur la page de confirmation Fostiva. */
    fun confirm() {
        val req = _pending.value ?: return
        _pending.value = null
        log.i(TAG_CONFIRM, "confirmé par l'utilisateur — ${req.songs.size} chanson(s)")
        appScope.launch { execute(req.songs) }
    }

    /** « Annuler » (ou geste de fermeture) sur la page de confirmation Fostiva. */
    fun cancel() {
        val req = _pending.value ?: return
        _pending.value = null
        log.i(TAG_CONFIRM, "annulé par l'utilisateur — ${req.songs.size} chanson(s) conservée(s)")
    }

    fun dismissBlocker() { _blocker.value = null }

    fun dismissProgress() { _progress.value = null }

    /** Réponse au dialogue système d'autorisation (relayée par l'hôte Compose). */
    fun onGrantResult(granted: Boolean) {
        val req = _grant.value ?: return
        log.i(TAG_GRANT, "réponse de l'utilisateur à la demande #${req.id} : ${if (granted) "ACCORDÉE" else "REFUSÉE"} (${req.uris.size} fichier(s))")
        _grant.value = null
        grantDeferred?.complete(granted)
        grantDeferred = null
    }

    /** L'ouverture du dialogue système a échoué : équivaut à un refus. */
    fun onGrantError(t: Throwable) {
        log.e(TAG_GRANT, "impossible d'ouvrir le dialogue système", t)
        onGrantResult(false)
    }

    // ═══════════════════════════════════════════════════════════════════
    // Exécution
    // ═══════════════════════════════════════════════════════════════════

    private suspend fun execute(songs: List<Song>) = opMutex.withLock {
        val total = songs.size
        try {
            // Fichiers déjà absents (chansons « manquantes ») : rien à demander à Android, seule la base est nettoyée.
            val alreadyGone = songs.filter { it.isMissing }
            val live = songs.filter { !it.isMissing }
            val (viaMediaStore, viaFile) = live.partition { Uri.parse(it.mediaStoreUri).scheme == "content" }
            log.i(TAG_FILES, "répartition : ${viaMediaStore.size} via MediaStore, ${viaFile.size} fichier(s) direct(s), ${alreadyGone.size} déjà absent(s)")

            // 1. Autorisation système (un seul dialogue pour tout le lot)
            if (viaMediaStore.isNotEmpty()) {
                val granted = requestGrant(viaMediaStore.map { Uri.parse(it.mediaStoreUri) }, "suppression de ${viaMediaStore.size} fichier(s) audio")
                if (!granted) {
                    log.w(TAG_GRANT, "refusée → aucune suppression, bibliothèque intacte")
                    _events.tryEmit(UiText.res(R.string.delete_event_cancelled))
                    return@withLock
                }
            }

            _progress.value = Progress(total, "Suppression en cours…")

            // 2. Contrôle de ce qui a réellement disparu (Android a supprimé les fichiers à l'acceptation)
            val deleted = ArrayList<Song>(alreadyGone)
            val failures = ArrayList<UiText>()
            withContext(Dispatchers.IO) {
                // Le détail de chaque échec est écrit ICI, au moment où il est constaté : [failures] contient des
                // UiText (texte d'interface, résolu plus tard par l'écran) et ne peut pas servir de message de log.
                viaMediaStore.forEach { s ->
                    if (!mediaExists(Uri.parse(s.mediaStoreUri))) deleted += s
                    else {
                        failures += UiText.res(R.string.delete_failure_still_exists, s.displayTitle)
                        log.w(TAG_FILES, "échec #${s.id} « ${s.displayTitle} » : toujours présent dans MediaStore après la demande système (${s.filePath})")
                    }
                }
                viaFile.forEach { s ->
                    val f = File(s.filePath)
                    when {
                        !f.exists() -> deleted += s
                        runCatching { f.delete() }.getOrDefault(false) -> deleted += s
                        else -> {
                            failures += UiText.res(R.string.delete_failure_refused, s.displayTitle)
                            log.w(TAG_FILES, "échec #${s.id} « ${s.displayTitle} » : suppression directe refusée par le système (${s.filePath})")
                        }
                    }
                }
            }
            log.i(TAG_FILES, "contrôle : ${deleted.size} supprimé(s) (dont ${alreadyGone.size} déjà absent(s)), ${failures.size} échec(s)")

            // 3. Lecture : morceau en cours remplacé par le suivant, file nettoyée
            val ids = deleted.map { it.id }.toSet()
            if (ids.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    val service = FostivaMediaService.instance
                    if (service == null) log.i(TAG_PLAY, "service de lecture inactif — rien à retirer de la file")
                    else {
                        service.purgeSongs(ids)
                        log.i(TAG_PLAY, "file de lecture nettoyée (${ids.size} morceau(x) retiré(s))")
                    }
                }
            }

            // 4. Base : retrait des chansons réellement supprimées
            if (ids.isNotEmpty()) {
                val rows = songRepository.deleteSongs(ids)
                log.i(TAG_DB, "$rows ligne(s) supprimée(s) de la bibliothèque — playlists et analyses nettoyées en cascade")
            }

            // 5. Bilan
            log.i(TAG_RESULT, "terminé : ${deleted.size} supprimée(s), ${failures.size} échec(s) sur $total demandée(s)")
            if (failures.isEmpty()) {
                _progress.value = null
                _events.tryEmit(if (deleted.size == 1) UiText.res(R.string.delete_event_one) else UiText.plural(R.plurals.delete_event_many, deleted.size))
            } else {
                _progress.value = Progress(total, "Terminé", finished = true, deleted = deleted.size, failures = failures)
            }
        } catch (t: Throwable) {
            log.e(TAG_RESULT, "échec inattendu de la suppression", t)
            _progress.value = Progress(total, "Terminé", finished = true, failures = listOf(UiText.res(R.string.delete_failure_unexpected, t.message ?: t::class.java.simpleName)))
        }
    }

    private suspend fun requestGrant(uris: List<Uri>, reason: String): Boolean {
        _grant.first { it == null } // une seule demande à la fois
        val d = CompletableDeferred<Boolean>()
        grantDeferred = d
        val req = GrantRequest(grantSeq.incrementAndGet(), uris, reason)
        log.i(TAG_GRANT, "demande #${req.id} : ${uris.size} fichier(s) — $reason")
        _grant.value = req
        return d.await()
    }

    /** true si l'entrée MediaStore existe encore (le fichier n'a donc pas été supprimé). */
    private fun mediaExists(uri: Uri): Boolean = try {
        context.contentResolver.query(uri, arrayOf(android.provider.BaseColumns._ID), null, null, null)?.use { it.count > 0 } ?: false
    } catch (e: Exception) {
        log.w(TAG_FILES, "contrôle impossible pour $uri (${e.message}) — considéré comme conservé")
        true
    }
}