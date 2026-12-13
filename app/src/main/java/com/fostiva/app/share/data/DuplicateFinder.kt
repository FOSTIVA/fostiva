package com.fostiva.app.share.data

import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.protocol.ManifestEntry
import kotlinx.coroutines.ensureActive
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Résultat du dédoublonnage : fichiers identiques (SHA-256) et « même titre sous un autre fichier ».
 *
 * [localIds] : pour chaque entrée déjà présente (identique OU même titre), l'identifiant du titre LOCAL
 * correspondant. Le partage de musique ne s'en sert pas ; l'import de playlist (portabilité) en a besoin pour
 * que la playlist pointe vers la version déjà présente au lieu de recopier le fichier. Valeur par défaut vide :
 * les appelants existants ne changent pas.
 */
class DuplicateResult(val exact: Set<Int>, val similar: Set<Int>, val localIds: Map<Int, Long> = emptyMap())

/**
 * Déduplication côté récepteur, contre TOUTE la bibliothèque locale (base de données, tous dossiers — pas seulement
 * le dossier de réception). Deux niveaux :
 *  1. IDENTIQUE : un titre local de même taille dont le SHA-256 complet est le même (le fichier est déjà là, octet pour octet).
 *  2. MÊME TITRE : même titre + même artiste + durée quasi identique, mais fichier différent (autre encodage / étiquettes
 *     réécrites). Les logs ont montré ce cas : « Sitting Down Here » existait déjà en local, même taille, hash différent.
 * Le niveau 2 est proposé à l'utilisateur (case à cocher) au lieu d'être imposé.
 */
@Singleton
class DuplicateFinder @Inject constructor(
    private val dao: ShareSongDao,
    private val hashStore: SongHashStore,
    private val log: ShareLog,
) {
    suspend fun find(entries: List<ManifestEntry>, onProgress: (Int, Int) -> Unit): DuplicateResult {
        val index = LocalSongIndex(dao.getSongKeys())
        log.i("DEDUPE", "${index.size} titre(s) locaux (toute la bibliothèque, tous dossiers) comparés à ${entries.size} entrée(s)")
        val exact = HashSet<Int>()
        val similar = HashSet<Int>()
        val localIds = HashMap<Int, Long>()
        var loggedNew = 0
        entries.forEachIndexed { i, entry ->
            coroutineContext.ensureActive()
            val candidates = dao.findBySize(entry.sizeBytes)
            var exactId: Long? = null
            for (candidate in candidates) {
                val hash = runCatching { hashStore.ensureHash(candidate) }
                    .onFailure { log.w("DEDUPE", "hash impossible id=${candidate.id}: ${it.message}") }
                    .getOrNull()
                if (hash != null && hash == entry.sha256) { exactId = candidate.id; break }
            }
            if (exactId != null) {
                exact.add(entry.index)
                localIds[entry.index] = exactId
                log.i("DEDUPE", "idx=${entry.index} '${entry.title}' → IDENTIQUE (fichier local id=$exactId, même SHA-256)")
            } else {
                val same = index.find(entry.title, entry.artist, entry.durationMs)
                if (same != null) {
                    similar.add(entry.index)
                    localIds[entry.index] = same.id
                    log.i(
                        "DEDUPE",
                        "idx=${entry.index} '${entry.title}' → MÊME TITRE, AUTRE FICHIER (local id=${same.id}, durée ${same.durationMs}ms vs ${entry.durationMs}ms, " +
                                "taille ${same.sizeBytes}o vs ${entry.sizeBytes}o, candidats de même taille=${candidates.size})",
                    )
                } else if (loggedNew < 40) {
                    loggedNew++
                    log.i("DEDUPE", "idx=${entry.index} '${entry.title}' → NOUVEAU (candidats de même taille=${candidates.size}, aucune version du même titre)")
                }
            }
            onProgress(i + 1, entries.size)
        }
        log.i("DEDUPE", "bilan: identiques=${exact.size} même-titre-autre-fichier=${similar.size} nouveaux=${entries.size - exact.size - similar.size} sur ${entries.size}")
        return DuplicateResult(exact, similar, localIds)
    }
}