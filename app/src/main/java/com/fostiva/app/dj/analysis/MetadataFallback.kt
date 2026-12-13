package com.fostiva.app.dj.analysis

/**
 * Fostiva — DJ IA : valeurs neutres centralisées pour métadonnées/features manquantes.
 *
 * Principe (voir PLAN_DJ_AI_Fostiva.md §0.5) : un tag/feature manquant ne doit JAMAIS
 * faire planter l'analyse ni biaiser silencieusement le score — il doit se substituer
 * par une valeur qui n'influence PAS la décision (contribution neutre au score final).
 *
 * Tout le module dj/ doit passer par ces fonctions plutôt que par des "0f"/"null"
 * ad hoc dispersés dans le code — un seul endroit à ajuster si la stratégie change.
 */
object MetadataFallback {

    /** Similarité neutre à utiliser quand une des deux valeurs comparées est absente. */
    const val NEUTRAL_SIMILARITY = 0.5f

    /** Bonus/malus neutre (n'ajoute ni ne retire rien au score). */
    const val NEUTRAL_BONUS = 0f

    fun genreOrNull(genre: String?): String? = genre?.trim()?.takeIf { it.isNotEmpty() }

    fun yearOrNull(year: Int?): Int? = year?.takeIf { it in 1900..2100 }

    /**
     * Compare deux genres textuels (tags ID3), retourne 1f si identiques (insensible à
     * la casse/espaces), [NEUTRAL_SIMILARITY] si l'un des deux est absent, 0f sinon.
     */
    fun genreSimilarity(genreA: String?, genreB: String?): Float {
        val a = genreOrNull(genreA)?.lowercase()
        val b = genreOrNull(genreB)?.lowercase()
        if (a == null || b == null) return NEUTRAL_SIMILARITY
        return if (a == b) 1f else 0f
    }

    fun floatOrNeutral(value: Float?, neutral: Float = NEUTRAL_SIMILARITY): Float = value ?: neutral
}
