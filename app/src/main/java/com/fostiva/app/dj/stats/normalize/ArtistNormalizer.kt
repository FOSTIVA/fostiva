package com.fostiva.app.dj.stats.normalize

import com.fostiva.app.dj.data.dao.NormalizedArtistDao
import com.fostiva.app.dj.data.entity.NormalizedArtistEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Page Statistiques : regroupe les variantes d'un même artiste issues des
 * tags de fichiers ("The Weeknd" / "the weeknd" / "The Weeknd feat. X") sous une
 * clé canonique commune, SANS jamais modifier `songs.artist` ni le comportement du
 * moteur DJ IA (voir §24 de la relecture externe — priorisé avant le polish UI
 * puisqu'une mauvaise normalisation fausserait directement les cartes "artiste le
 * plus écouté").
 *
 * Stratégie (100% locale, aucun réseau) :
 *  1. Retirer "feat./ft./featuring/avec X" et plier (minuscules, sans accents,
 *     ponctuation normalisée) — voir [TextNormalizationUtils].
 *  2. Si cette clé pliée est déjà connue → réutiliser son groupe canonique.
 *  3. Sinon, comparer aux clés pliées déjà vues par similarité de Levenshtein
 *     (ratio ≥ [SIMILARITY_THRESHOLD]) — capture les fautes de frappe et micro-
 *     variantes typographiques SANS dictionnaire (contrairement aux genres, il
 *     n'existe pas de liste finie de traductions d'un nom d'artiste).
 *  4. Sinon, nouveau groupe : la variante devient sa propre référence canonique.
 *
 * CORRECTIF PERFORMANCE (voir discussion — "StatsViewModel.load — 177439ms" avec
 * une bibliothèque de 2847 morceaux) : [canonicalKeyFor] était appelée UNE FOIS
 * PAR MORCEAU DISTINCT joué sur la période, et faisait systématiquement un
 * aller-retour disque (`dao.find`), même pour une clé déjà résolue des dizaines
 * de fois plus tôt dans la MÊME session — et [buildArtistAggregates] dans
 * StatsRepository l'appelle pour chaque agrégat, plusieurs fois par chargement
 * (totaux, top artiste, contrastes...). Un cache mémoire (`ConcurrentHashMap`,
 * chargé une fois en une seule requête) élimine ce problème de type N+1 : le
 * coût d'un aller-retour disque n'est plus payé qu'UNE SEULE FOIS par variante
 * jamais vue, jamais recréé ensuite pour la durée de vie du processus.
 */
@Singleton
class ArtistNormalizer @Inject constructor(
    private val dao: NormalizedArtistDao,
) {
    private val mutex = Mutex()

    // Cache mémoire : foldedKey -> entité complète. Rempli en un seul aller-retour
    // disque au premier appel (voir ensureCacheLoaded()), puis mis à jour
    // localement à chaque nouvelle variante créée — plus jamais interrogé pour
    // une clé déjà vue.
    private val cache = ConcurrentHashMap<String, NormalizedArtistEntity>()
    @Volatile private var cacheLoaded = false

    companion object {
        /** Ratio de similarité (Levenshtein normalisé) au-delà duquel deux noms sont fusionnés. */
        private const val SIMILARITY_THRESHOLD = 0.88f

        /**
         * Sous cette longueur, la comparaison par similarité est désactivée : deux noms
         * courts (ex: "Air" / "Nas") peuvent être très proches en Levenshtein tout en
         * étant des artistes complètement différents. On exige alors une égalité stricte
         * de la clé pliée (déjà gérée à l'étape 2).
         */
        private const val MIN_LENGTH_FOR_FUZZY = 5
    }

    private suspend fun ensureCacheLoaded() {
        if (cacheLoaded) return
        mutex.withLock {
            if (cacheLoaded) return@withLock
            dao.getAll().forEach { cache[it.foldedKey] = it }
            cacheLoaded = true
        }
    }

    /**
     * Retourne la clé canonique de [rawArtistName] (chaîne stable, utilisable comme
     * clé de regroupement dans les requêtes de statistiques). Ne retourne jamais
     * une chaîne vide : un artiste vide/inconnu est normalisé en "Artiste inconnu".
     */
    suspend fun canonicalKeyFor(rawArtistName: String): String {
        val cleanedInput = TextNormalizationUtils.stripFeaturingSuffix(rawArtistName)
        val folded = TextNormalizationUtils.foldForCompare(cleanedInput)
        if (folded.isBlank()) return "artiste inconnu"

        ensureCacheLoaded()
        cache[folded]?.let { return it.canonicalKey }

        return mutex.withLock {
            // Revérifier sous verrou : un appel concurrent a pu déjà créer l'entrée.
            cache[folded]?.let { return@withLock it.canonicalKey }

            val match = if (folded.length >= MIN_LENGTH_FOR_FUZZY) {
                cache.values.maxByOrNull { TextNormalizationUtils.similarityRatio(folded, it.foldedKey) }
                    ?.takeIf { TextNormalizationUtils.similarityRatio(folded, it.foldedKey) >= SIMILARITY_THRESHOLD }
            } else null

            val canonicalKey = match?.canonicalKey ?: folded
            val displayName = match?.canonicalDisplayName ?: cleanedInput.trim().ifBlank { rawArtistName }

            val entity = NormalizedArtistEntity(
                foldedKey = folded,
                canonicalKey = canonicalKey,
                canonicalDisplayName = displayName,
            )
            dao.upsert(entity)
            cache[folded] = entity
            canonicalKey
        }
    }

    /** Nom d'affichage retenu pour une clé canonique déjà résolue (pour l'UI). */
    suspend fun displayNameFor(canonicalKey: String): String {
        ensureCacheLoaded()
        return cache.values.firstOrNull { it.canonicalKey == canonicalKey }?.canonicalDisplayName
            ?: canonicalKey
    }
}