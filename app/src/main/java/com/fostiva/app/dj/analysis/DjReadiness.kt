package com.fostiva.app.dj.analysis

import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Fostiva — DJ IA : règle UNIQUE de disponibilité (activation autorisée ou non).
 *
 * Le DJ IA choisit chaque morceau parmi les morceaux analysés en profondeur : avec trop peu de candidats, les suites sont de très
 * faible qualité. Il n'est donc activable que si :
 *   analysés ≥ min( 70 % de la bibliothèque , 4 000 morceaux )     — « 70 % OU 4 000 », le plus tôt des deux ;
 *   et l'index (graphe KNN) couvre au moins 90 % de ce seuil (il est reconstruit toutes les 25 analyses et à chaque franchissement).
 * Plancher pour les petites bibliothèques : min(30, bibliothèque) — une bibliothèque de 20 morceaux doit pouvoir être entièrement
 * analysée puis utilisée. Fonction pure (aucune dépendance Android) : testable en JVM.
 *
 * REVUE DE STABILITÉ — SOURCE UNIQUE DES COMPTEURS ([countsOf]) : l'écran Préférences › DJ IA, le worker d'analyse, l'index et
 * la notification doivent afficher les MÊMES chiffres. Avant, chacun comptait à sa façon (lignes de la table incluant les morceaux
 * supprimés ou manquants, dénominateur avec ou sans morceaux manquants…) et les nombres pouvaient diverger de la réalité. Règle :
 *   bibliothèque = morceaux ACTIFS (fichier présent) ;
 *   analysés     = actifs ayant une ligne ET un embedding exploitable (seuls ceux-là servent au DJ et à l'index) ;
 *   ignorés      = actifs ayant une ligne SANS embedding (fichier illisible, morceau mis à l'écart après plantage…) : traités, jamais
 *                  relancés en boucle, mais inutilisables ;
 *   en attente   = actifs sans aucune ligne.
 *   Invariant : analysés + ignorés + en attente = bibliothèque.
 */
object DjReadiness {

    class Status(
        val ready: Boolean,
        val analyzed: Int,
        val indexed: Int,
        val librarySize: Int,
        val requiredAnalyzed: Int,
        val requiredIndexed: Int,
    ) {
        val analyzedPercent: Int get() = if (librarySize > 0) (100L * analyzed / librarySize).toInt() else 0

        /** Message affiché à l'utilisateur quand l'activation est refusée (ou vide si prêt). */
        fun userMessage(): UiText = when {
            ready -> UiText.raw("")
            analyzed >= requiredAnalyzed -> UiText.res(R.string.dj_ready_almost, indexed, requiredIndexed)
            else -> UiText.res(R.string.dj_unavailable, analyzed, librarySize, analyzedPercent, requiredAnalyzed)
        }

        fun logLine(): String =
            "analysés=$analyzed/$librarySize ($analyzedPercent %) requis=$requiredAnalyzed | indexés=$indexed requis=$requiredIndexed | prêt=$ready"
    }

    /** Décompte cohérent de la bibliothèque (voir note de classe). Invariant : analyzed + skipped + pending = library. */
    class Counts(val library: Int, val analyzed: Int, val skipped: Int, val pending: Int) {
        /** Morceaux déjà traités (utilisables ou ignorés) = ceux que le worker ne retente pas. */
        val processed: Int get() = analyzed + skipped

        fun logLine(): String = "bibliothèque=$library = analysés(utilisables)=$analyzed + ignorés=$skipped + en attente=$pending"
    }

    /**
     * @param activeIds     identifiants des morceaux actifs (fichier présent) — la bibliothèque ;
     * @param processedIds  identifiants ayant une ligne dans dj_song_features (peut contenir des morceaux supprimés/manquants : ignorés ici) ;
     * @param usableIds     sous-ensemble de [processedIds] dont l'embedding est exploitable.
     */
    fun countsOf(activeIds: Set<Long>, processedIds: Collection<Long>, usableIds: Set<Long>): Counts {
        var analyzed = 0
        var skipped = 0
        for (id in processedIds) {
            if (id !in activeIds) continue
            if (id in usableIds) analyzed++ else skipped++
        }
        val library = activeIds.size
        return Counts(library, analyzed, skipped, (library - analyzed - skipped).coerceAtLeast(0))
    }

    /** Nombre de morceaux analysés requis pour une bibliothèque de [librarySize] morceaux. */
    fun requiredAnalyzed(librarySize: Int): Int {
        if (librarySize <= 0) return DjModelConstants.MIN_ANALYZED_ABSOLUTE_FOR_READY
        val byFraction = ceil(librarySize * DjModelConstants.MIN_ANALYZED_FRACTION_FOR_READY).toInt()
        val floor = min(DjModelConstants.MIN_ANALYZED_SONGS_FOR_READY, librarySize)
        return max(floor, min(byFraction, DjModelConstants.MIN_ANALYZED_ABSOLUTE_FOR_READY))
    }

    fun requiredIndexed(librarySize: Int): Int {
        val floor = min(DjModelConstants.MIN_INDEXED_SONGS_FOR_READY, max(librarySize, 0))
        return max(floor, (requiredAnalyzed(librarySize) * DjModelConstants.MIN_INDEXED_FRACTION_OF_REQUIRED).toInt())
    }

    fun evaluate(analyzed: Int, indexed: Int, librarySize: Int): Status {
        val ra = requiredAnalyzed(librarySize)
        val ri = requiredIndexed(librarySize)
        return Status(analyzed >= ra && indexed >= ri, analyzed, indexed, librarySize, ra, ri)
    }
}