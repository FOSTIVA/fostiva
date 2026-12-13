package com.fostiva.app.dj.stats.normalize

import com.fostiva.app.dj.data.dao.NormalizedGenreDao
import com.fostiva.app.dj.data.entity.NormalizedGenreEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Page Statistiques : regroupe les genres issus des tags de fichiers sous
 * une clé canonique commune. Contrairement à [ArtistNormalizer] (clustering flou
 * pur), les genres bénéficient en plus d'un dictionnaire seed multilingue
 * ([GenreDictionary]) car deux traductions du même genre ("African Music" /
 * "Afrikanische Musik") sont trop différentes en Levenshtein pour être
 * rapprochées par similarité de caractères — il faut les connaître explicitement.
 *
 * Stratégie, dans l'ordre :
 *  1. Clé pliée exacte déjà en cache → réutiliser.
 *  2. Clé pliée présente dans [GenreDictionary] → rejoindre ce groupe (couvre les
 *     traductions FR/EN/DE/ES/PT/IT des familles de genres les plus courantes).
 *  3. Sinon, similarité de tokens (Jaccard) + Levenshtein contre les genres déjà
 *     rencontrés → capture les variantes non répertoriées (fautes de frappe,
 *     séparateurs différents : "Neo-Soul" / "Neo Soul").
 *  4. Sinon, nouveau groupe autonome — on ne force JAMAIS un rapprochement à
 *     faible confiance : mieux vaut deux genres non fusionnés qu'un genre erroné.
 *
 * Le dictionnaire est un point de départ volontairement incomplet (voir
 * [GenreDictionary]) : le clustering flou prend le relais pour tout ce qu'il ne
 * couvre pas, ce qui évite d'avoir à répertorier "absolument tous les genres".
 *
 * CORRECTIF PERFORMANCE (voir ArtistNormalizer — même correctif, même cause :
 * un aller-retour disque par appel, multiplié par le nombre de morceaux distincts
 * ET par le nombre d'appels par chargement, expliquait "StatsViewModel.load —
 * 177439ms"). Cache mémoire chargé une seule fois, plus jamais interrogé pour une
 * clé déjà vue.
 */
@Singleton
class GenreNormalizer @Inject constructor(
    private val dao: NormalizedGenreDao,
) {
    private val mutex = Mutex()
    private val cache = ConcurrentHashMap<String, NormalizedGenreEntity>()
    @Volatile private var cacheLoaded = false

    companion object {
        private const val LEVENSHTEIN_THRESHOLD = 0.85f
        private const val JACCARD_THRESHOLD = 0.6f
        private const val MIN_LENGTH_FOR_FUZZY = 4
    }

    private suspend fun ensureCacheLoaded() {
        if (cacheLoaded) return
        mutex.withLock {
            if (cacheLoaded) return@withLock
            dao.getAll().forEach { cache[it.foldedKey] = it }
            cacheLoaded = true
        }
    }

    suspend fun canonicalKeyFor(rawGenre: String): String {
        val folded = TextNormalizationUtils.foldForCompare(rawGenre)
        if (folded.isBlank()) return "genre inconnu"

        ensureCacheLoaded()
        cache[folded]?.let { return it.canonicalKey }

        GenreDictionary.ALIASES[folded]?.let { canonical ->
            return mutex.withLock {
                cache[folded]?.let { return@withLock it.canonicalKey }
                val canonicalKey = TextNormalizationUtils.foldForCompare(canonical)
                val entity = NormalizedGenreEntity(
                    foldedKey = folded,
                    canonicalKey = canonicalKey,
                    canonicalDisplayName = canonical,
                )
                dao.upsert(entity)
                cache[folded] = entity
                canonicalKey
            }
        }

        return mutex.withLock {
            cache[folded]?.let { return@withLock it.canonicalKey }

            val foldedTokens = TextNormalizationUtils.tokenize(folded)
            val match = if (folded.length >= MIN_LENGTH_FOR_FUZZY) {
                cache.values.firstOrNull { candidate ->
                    val levenshteinOk = TextNormalizationUtils.similarityRatio(folded, candidate.foldedKey) >= LEVENSHTEIN_THRESHOLD
                    val jaccardOk = TextNormalizationUtils.jaccardSimilarity(
                        foldedTokens, TextNormalizationUtils.tokenize(candidate.foldedKey),
                    ) >= JACCARD_THRESHOLD
                    levenshteinOk || jaccardOk
                }
            } else null

            val canonicalKey = match?.canonicalKey ?: folded
            val displayName = match?.canonicalDisplayName ?: rawGenre.trim().ifBlank { "Genre inconnu" }

            val entity = NormalizedGenreEntity(
                foldedKey = folded,
                canonicalKey = canonicalKey,
                canonicalDisplayName = displayName,
            )
            dao.upsert(entity)
            cache[folded] = entity
            canonicalKey
        }
    }

    suspend fun displayNameFor(canonicalKey: String): String {
        ensureCacheLoaded()
        return cache.values.firstOrNull { it.canonicalKey == canonicalKey }?.canonicalDisplayName
            ?: canonicalKey
    }
}