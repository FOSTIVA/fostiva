package com.fostiva.app.dj.stats.normalize

import java.text.Normalizer

/**
 * Fostiva — Page Statistiques : utilitaires de normalisation de texte, partagés par
 * [ArtistNormalizer] et [GenreNormalizer].
 *
 * Objectif : regrouper des variantes évidentes d'un même artiste/genre issues des
 * tags de fichiers (casse différente, accents, espacement, ponctuation) SANS
 * prétendre traduire ou comprendre le sens du texte — voir GenreNormalizer pour la
 * partie "intelligente" (dictionnaire + clustering flou) qui va plus loin que ce
 * fichier.
 */
internal object TextNormalizationUtils {

    /** Retire les marques diacritiques (é→e, ü→u, ñ→n, …). */
    fun stripDiacritics(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{Mn}+"), "")
    }

    /**
     * Clé de comparaison "pliée" : minuscules, sans accents, espaces multiples
     * réduits, ponctuation courante retirée. Deux chaînes avec la même clé pliée
     * sont considérées comme la MÊME entité sans même passer par le clustering flou
     * (ex: "Hip-Hop" / "hip hop" / "HIPHOP" → même clé).
     */
    fun foldForCompare(input: String): String {
        val lower = stripDiacritics(input).lowercase()
        val noPunctuation = lower.replace(Regex("[\\-_./,;:'\"()\\[\\]]+"), " ")
        return noPunctuation.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Retire les suffixes "feat./ft./featuring/avec/with X" d'un nom d'artiste
     * avant normalisation, pour que "The Weeknd" et "The Weeknd feat. Ariana
     * Grande" pointent vers le même artiste canonique.
     */
    fun stripFeaturingSuffix(input: String): String {
        val regex = Regex(
            "\\s*[\\(\\[]?\\b(feat\\.?|ft\\.?|featuring|avec|with)\\b.*",
            RegexOption.IGNORE_CASE,
        )
        return regex.replace(input, "").trim()
    }

    /** Ensemble de tokens (mots) d'une chaîne déjà pliée — pour la similarité de Jaccard. */
    fun tokenize(folded: String): Set<String> =
        folded.split(" ").filter { it.isNotBlank() }.toSet()

    /** Similarité de Jaccard entre deux ensembles de tokens (0f..1f). */
    fun jaccardSimilarity(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() && b.isEmpty()) return 1f
        val intersection = a.intersect(b).size
        val union = a.union(b).size
        if (union == 0) return 0f
        return intersection.toFloat() / union.toFloat()
    }

    /**
     * Distance de Levenshtein classique (DP), suffisante pour des chaînes courtes
     * (noms d'artistes/genres, quelques dizaines de caractères max).
     */
    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)

        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,      // insertion
                    prev[j] + 1,          // suppression
                    prev[j - 1] + cost,   // substitution
                )
            }
            System.arraycopy(curr, 0, prev, 0, curr.size)
        }
        return prev[b.length]
    }

    /**
     * Ratio de similarité normalisé issu de Levenshtein (0f = totalement différent,
     * 1f = identique). Utilisé comme seuil de clustering flou.
     */
    fun similarityRatio(a: String, b: String): Float {
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 1f
        val distance = levenshtein(a, b)
        return 1f - (distance.toFloat() / maxLen.toFloat())
    }
}