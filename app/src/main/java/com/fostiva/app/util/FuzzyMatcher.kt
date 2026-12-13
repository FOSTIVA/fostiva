package com.fostiva.app.util

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Fostiva — Recherche floue (Fuzzy Search)
 *
 * PROBLÈME CORRIGÉ :
 *   L'ancienne recherche utilisait `LIKE '%query%'` en SQL : correspondance
 *   exacte de sous-chaîne uniquement. "jai" ne trouvait jamais "j'ai" (apostrophe),
 *   aucune tolérance aux fautes de frappe, aucun tri par pertinence.
 *
 * SOLUTION :
 *   1. Normalisation agressive (minuscules, sans accents, sans ponctuation/espaces)
 *      → "J'ai encore mal" devient "jaiencoremal". Une recherche "jai" matche
 *      directement en sous-chaîne, peu importe apostrophes/espaces/accents.
 *   2. Si aucune correspondance de sous-chaîne : repli sur une distance de
 *      Jaro-Winkler mot-à-mot (tolère les fautes de frappe : "beetles" ~ "beatles").
 *   3. Score final combiné, utilisé pour trier les résultats par pertinence
 *      (au lieu d'un tri alphabétique comme avant).
 *
 * Fonctions pures — aucune dépendance Android, testables unitairement.
 *
 * ════════════════════════════════════════════════════════════════════
 * CHANGEMENTS (voir discussion — recherche par sous-page + rapidité)
 * ════════════════════════════════════════════════════════════════════
 * - [normalizeLoose] / [normalizeTight] : mêmes résultats qu'avant, mais en UNE seule
 *   passe sur les caractères (plus de `Regex` recompilée à chaque appel, plus de
 *   `joinToString`/`replace(Regex)` intermédiaires) et sans passer par `Normalizer`
 *   quand le texte est déjà de l'ASCII pur. Ces deux fonctions sont appelées pour
 *   chaque champ de chaque morceau à la construction de l'index ([AudioLibraryIndex]) :
 *   les accélérer rend la reconstruction de l'index (scan, favoris…) quasi instantanée.
 * - Le reste de l'API (score, scoreSong, jaroWinkler, buildSearchLine…) est INCHANGÉ.
 */
object FuzzyMatcher {

    /** Score en dessous duquel un résultat est considéré non pertinent. */
    const val MIN_SCORE = 0.30f

    // ── API publique ─────────────────────────────────────────────────

    /**
     * Score de pertinence entre [query] et un champ texte [target] ∈ [0,1].
     * 1.0 = correspondance parfaite (préfixe exact), 0.0 = aucun rapport.
     */
    fun score(query: String, target: String): Float {
        if (query.isBlank() || target.isBlank()) return 0f

        val tightQuery  = normalizeTight(query)
        val tightTarget = normalizeTight(target)
        if (tightQuery.isEmpty()) return 0f

        // ── 1. Correspondance exacte de préfixe (le plus pertinent) ────
        if (tightTarget.startsWith(tightQuery)) return 1.0f

        // ── 2. Correspondance de sous-chaîne (ignorant accents/ponctuation) ─
        if (tightTarget.contains(tightQuery)) {
            // Bonus si le match commence à une frontière de mot dans la forme "loose"
            val looseTarget = normalizeLoose(target)
            val looseQuery  = normalizeLoose(query)
            val wordBoundary = looseTarget.split(" ").any { it.startsWith(looseQuery) }
            return if (wordBoundary) 0.90f else 0.75f
        }

        // ── 3. Repli : Jaro-Winkler mot-à-mot (tolérance fautes de frappe) ──
        val looseQuery  = normalizeLoose(query)
        val looseTarget = normalizeLoose(target)
        val targetWords = looseTarget.split(" ").filter { it.isNotBlank() }
        if (targetWords.isEmpty()) return 0f

        val bestWordScore = targetWords.maxOf { jaroWinkler(looseQuery, it) }
        val wholeScore    = jaroWinkler(looseQuery, looseTarget)
        val fuzzy = max(bestWordScore, wholeScore * 0.9f)

        // Le repli fautes-de-frappe est plafonné : ne doit jamais dépasser
        // un vrai match de sous-chaîne.
        return (fuzzy * 0.65f).coerceIn(0f, 0.65f)
    }

    /**
     * Score combiné pour une chanson : titre pondéré le plus fort,
     * puis artiste, puis album, puis genre — le meilleur des quatre est retenu.
     */
    fun scoreSong(query: String, title: String, artist: String, album: String, genre: String = ""): Float {
        val sTitle  = score(query, title)  * 1.00f
        val sArtist = score(query, artist) * 0.85f
        val sAlbum  = score(query, album)  * 0.70f
        val sGenre  = if (genre.isBlank()) 0f else score(query, genre) * 0.55f
        return maxOf(sTitle, sArtist, sAlbum, sGenre)
    }

    // ── Recherche rapide "une seule ligne" (voir discussion — recherche lente) ──
    //
    // PROBLÈME CORRIGÉ : `score()`/`scoreSong()` ci-dessus normalisent (accents,
    // ponctuation) le champ CIBLE à chaque appel — sur une bibliothèque de
    // plusieurs milliers de morceaux, ça revient à refaire ce travail pour
    // CHAQUE morceau à CHAQUE frappe clavier (après debounce), alors que le
    // texte des morceaux ne change jamais entre deux recherches.
    //
    // SOLUTION : construire UNE SEULE fois par morceau une ligne normalisée
    // combinant tous les champs recherchables (titre + artiste + album + genre),
    // mise en cache côté appelant (voir AudioLibraryIndex) — la recherche
    // elle-même devient alors un simple `contains()` sur du texte déjà prêt,
    // sans aucune re-normalisation.

    /** Ligne unique normalisée (minuscules, sans accents, ponctuation → espace) combinant tous les champs. */
    fun buildSearchLine(vararg fields: String): String =
        normalizeLoose(fields.filter { it.isNotBlank() }.joinToString(" "))

    /**
     * Recherche rapide dans une ligne déjà normalisée. [normalizedQuery] doit déjà
     * être passé par [normalizeLoose] (une seule fois par frappe, pas par morceau).
     */
    fun matchesSearchLine(normalizedQuery: String, searchLine: String): Boolean =
        normalizedQuery.isBlank() || searchLine.contains(normalizedQuery)

    // ── Normalisation ────────────────────────────────────────────────

    /** Bornes du bloc Unicode « Combining Diacritical Marks » (accents séparés après NFD). */
    private const val COMBINING_FIRST = '\u0300'
    private const val COMBINING_LAST  = '\u036F'

    /** minuscules + sans accents + sans AUCUN caractère non alphanumérique. */
    fun normalizeTight(s: String): String {
        if (s.isEmpty()) return s
        val src = decompose(s).lowercase()
        val sb = StringBuilder(src.length)
        for (ch in src) {
            if (ch in COMBINING_FIRST..COMBINING_LAST) continue
            if (ch.isLetterOrDigit()) sb.append(ch)
        }
        return sb.toString()
    }

    /** minuscules + sans accents + ponctuation → espace, espaces multiples réduits, sans espace en bordure. */
    fun normalizeLoose(s: String): String {
        if (s.isEmpty()) return s
        // `lowercase()` sur la chaîne entière (et non par caractère) : il gère le sigma final grec (ς),
        // comme l'ancienne version — une requête tapée avec « ς » retrouve donc bien le titre.
        val src = decompose(s).lowercase()
        val sb = StringBuilder(src.length)
        var pendingSpace = false
        for (ch in src) {
            if (ch in COMBINING_FIRST..COMBINING_LAST) continue
            if (ch.isLetterOrDigit()) {
                if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                pendingSpace = false
                sb.append(ch)
            } else {
                pendingSpace = true
            }
        }
        return sb.toString()
    }

    /** NFD (accents séparés) — sauté pour l'ASCII pur, cas le plus courant, où il ne change rien. */
    private fun decompose(s: String): String {
        for (ch in s) if (ch.code >= 128) return Normalizer.normalize(s, Normalizer.Form.NFD)
        return s
    }

    // ── Distance de Jaro-Winkler ─────────────────────────────────────

    /**
     * Similarité de Jaro-Winkler ∈ [0,1]. Bien adaptée aux noms propres et
     * fautes de frappe courtes (transpositions, lettres manquantes/en trop).
     */
    fun jaroWinkler(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f

        val jaro = jaroSimilarity(a, b)
        if (jaro < 0.7f) return jaro // pas la peine de bonifier un score déjà faible

        // Bonus de préfixe commun (jusqu'à 4 caractères), pondération standard 0.1
        var prefixLen = 0
        val maxPrefix = min(4, min(a.length, b.length))
        while (prefixLen < maxPrefix && a[prefixLen] == b[prefixLen]) prefixLen++

        return jaro + prefixLen * 0.1f * (1f - jaro)
    }

    private fun jaroSimilarity(a: String, b: String): Float {
        val matchDistance = max(a.length, b.length) / 2 - 1
        val aMatches = BooleanArray(a.length)
        val bMatches = BooleanArray(b.length)

        var matches = 0
        for (i in a.indices) {
            val start = max(0, i - matchDistance)
            val end   = min(i + matchDistance + 1, b.length)
            if (start >= end) continue
            for (j in start until end) {
                if (bMatches[j] || a[i] != b[j]) continue
                aMatches[i] = true
                bMatches[j] = true
                matches++
                break
            }
        }
        if (matches == 0) return 0f

        var transpositions = 0
        var k = 0
        for (i in a.indices) {
            if (!aMatches[i]) continue
            while (!bMatches[k]) k++
            if (a[i] != b[k]) transpositions++
            k++
        }

        val m = matches.toFloat()
        return (m / a.length + m / b.length + (m - transpositions / 2f) / m) / 3f
    }
}