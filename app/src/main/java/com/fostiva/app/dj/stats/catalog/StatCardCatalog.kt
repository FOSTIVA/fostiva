package com.fostiva.app.dj.stats.catalog

/**
 * Fostiva — Page Statistiques : catalogue déclaratif des cartes (voir §35 de la
 * relecture externe, qui formalise ce que le cahier des charges §7 décrit déjà
 * sous forme de tableau Carte/Source/Wow/Partage).
 *
 * Chaque [StatCardDefinition] centralise les seuils de signification (voir §34 :
 * "absence de donnée ≠ donnée faible") — la RÉCUPÉRATION des données de chaque
 * carte reste codée individuellement dans StatsViewModel (pas de moteur
 * générique Data→Eligibility→Score→Narrative→Visual dans cette V1 : la valeur
 * d'une abstraction complète est faible tant qu'il n'y a qu'un jeu de cartes,
 * elle deviendra pertinente si le catalogue grossit significativement).
 */
enum class StatCardCategory(val displayLabel: String) {
    IDENTITE("Ton identité musicale"),
    HABITUDES("Tes habitudes"),
    RECORDS("Records"),
    DECOUVERTE("Découvertes"),
    CONTRASTES("Contrastes"),
    BIBLIOTHEQUE("Ta bibliothèque"),
}

object StatCardIds {
    const val COVERAGE_INTRO = "coverage_intro"
    const val TOTAL_LISTENING = "total_listening"
    const val TOP_ARTIST = "top_artist"
    const val TOP_SONG_PLAYS = "top_song_plays"
    const val TOP_SONG_MINUTES = "top_song_minutes"
    const val TOP_GENRE = "top_genre"
    const val DIVERSITY = "diversity"
    const val LISTENING_HABITS = "listening_habits"
    const val HOUR_HABITS = "hour_habits"
    const val MOST_REPLAYED = "most_replayed"
    const val LONGEST_SESSION = "longest_session"
    const val DISCOVERY_OF_THE_MOMENT = "discovery_of_the_moment"
    const val COMEBACK = "comeback"
    const val DORMANT_LIBRARY = "dormant_library"
    const val CONTRAST_ARTIST = "contrast_artist"
    const val CONTRAST_GENRE = "contrast_genre"
    const val FAVORITES_USAGE = "favorites_usage"

    /**
     * Identifiant d'une carte de rang : le rang 1 garde l'id historique (catalogue, scores, « déjà
     * vue »), les rangs suivants — générés à la volée par le feed infini du Dashboard — reçoivent
     * un id unique ("top_artist#3") pour ne jamais se confondre entre eux.
     */
    fun ranked(baseId: String, rank: Int): String = if (rank <= 1) baseId else "$baseId#$rank"
}

/**
 * @param minEvents nombre minimal de lectures (PLAYED_FULL+SKIPPED) requis dans la période considérée.
 * @param minDays nombre minimal de jours de couverture totale (depuis le premier événement) requis.
 * @param minUniqueItems nombre minimal d'éléments distincts requis (morceaux/artistes selon la carte).
 * @param freshnessHint utilisé par le scoring : plus une carte porte sur du récent, plus elle est "fraîche".
 */
data class StatCardDefinition(
    val id: String,
    val category: StatCardCategory,
    val wow: Int,
    val shareability: Int,
    val minEvents: Int = 0,
    val minDays: Int = 0,
    val minUniqueItems: Int = 0,
    val freshnessHint: Float = 0.6f,
    val storyEligible: Boolean = true,
    val dashboardEligible: Boolean = true,
)

object StatCardCatalog {

    val ALL: List<StatCardDefinition> = listOf(
        StatCardDefinition(
            id = StatCardIds.COVERAGE_INTRO, category = StatCardCategory.IDENTITE,
            wow = 2, shareability = 1, minEvents = 1, minDays = 0, freshnessHint = 1f,
        ),
        StatCardDefinition(
            id = StatCardIds.TOTAL_LISTENING, category = StatCardCategory.IDENTITE,
            wow = 4, shareability = 5, minEvents = 5, minDays = 1, freshnessHint = 0.8f,
        ),
        StatCardDefinition(
            id = StatCardIds.TOP_ARTIST, category = StatCardCategory.IDENTITE,
            // Seuils repris de la relecture externe §34.
            wow = 4, shareability = 5, minEvents = 10, minDays = 3, freshnessHint = 0.7f,
        ),
        StatCardDefinition(
            id = StatCardIds.TOP_SONG_PLAYS, category = StatCardCategory.IDENTITE,
            wow = 4, shareability = 5, minEvents = 8, minDays = 2, freshnessHint = 0.7f,
        ),
        StatCardDefinition(
            id = StatCardIds.TOP_SONG_MINUTES, category = StatCardCategory.IDENTITE,
            wow = 3, shareability = 4, minEvents = 8, minDays = 2, freshnessHint = 0.7f,
        ),
        StatCardDefinition(
            id = StatCardIds.TOP_GENRE, category = StatCardCategory.IDENTITE,
            wow = 3, shareability = 4, minEvents = 15, minDays = 5, minUniqueItems = 3, freshnessHint = 0.6f,
        ),
        StatCardDefinition(
            id = StatCardIds.DIVERSITY, category = StatCardCategory.HABITUDES,
            wow = 3, shareability = 3, minEvents = 30, minDays = 10, minUniqueItems = 10, freshnessHint = 0.5f,
        ),
        StatCardDefinition(
            id = StatCardIds.LISTENING_HABITS, category = StatCardCategory.HABITUDES,
            wow = 3, shareability = 3, minEvents = 20, minDays = 5, freshnessHint = 0.6f,
        ),
        StatCardDefinition(
            id = StatCardIds.HOUR_HABITS, category = StatCardCategory.HABITUDES,
            wow = 3, shareability = 3, minEvents = 20, minDays = 5, freshnessHint = 0.6f,
        ),
        StatCardDefinition(
            id = StatCardIds.MOST_REPLAYED, category = StatCardCategory.RECORDS,
            wow = 5, shareability = 5, minEvents = 5, minDays = 1, freshnessHint = 0.5f,
            dashboardEligible = true,
        ),
        StatCardDefinition(
            id = StatCardIds.LONGEST_SESSION, category = StatCardCategory.RECORDS,
            wow = 4, shareability = 4, minEvents = 0, minDays = 3, freshnessHint = 0.4f,
        ),
        StatCardDefinition(
            id = StatCardIds.DISCOVERY_OF_THE_MOMENT, category = StatCardCategory.DECOUVERTE,
            wow = 5, shareability = 4, minDays = 1, freshnessHint = 1f,
        ),
        StatCardDefinition(
            id = StatCardIds.COMEBACK, category = StatCardCategory.DECOUVERTE,
            wow = 5, shareability = 4, minDays = 30, freshnessHint = 0.9f,
        ),
        StatCardDefinition(
            id = StatCardIds.DORMANT_LIBRARY, category = StatCardCategory.BIBLIOTHEQUE,
            wow = 4, shareability = 2, minDays = 14, freshnessHint = 0.5f, storyEligible = false,
        ),
        StatCardDefinition(
            id = StatCardIds.CONTRAST_ARTIST, category = StatCardCategory.CONTRASTES,
            wow = 5, shareability = 4, minEvents = 20, minDays = 10, minUniqueItems = 5, freshnessHint = 0.6f,
        ),
        StatCardDefinition(
            id = StatCardIds.CONTRAST_GENRE, category = StatCardCategory.CONTRASTES,
            wow = 5, shareability = 4, minEvents = 20, minDays = 10, minUniqueItems = 3, freshnessHint = 0.6f,
        ),
        StatCardDefinition(
            id = StatCardIds.FAVORITES_USAGE, category = StatCardCategory.CONTRASTES,
            wow = 3, shareability = 3, minDays = 5, freshnessHint = 0.5f, storyEligible = false,
        ),
    )

    fun definitionFor(id: String): StatCardDefinition? = ALL.firstOrNull { it.id == id }

    /**
     * Éligibilité (voir §33/§34 relecture externe : "absence de donnée ≠ donnée
     * faible" — on préfère ne PAS montrer une carte plutôt que raconter un
     * classement basé sur 2 écoutes comme une vérité personnelle).
     */
    fun isEligible(
        id: String,
        eventsInScope: Int,
        daysOfCoverage: Int,
        uniqueItemsInScope: Int = Int.MAX_VALUE,
    ): Boolean {
        val def = definitionFor(id) ?: return false
        return eventsInScope >= def.minEvents &&
                daysOfCoverage >= def.minDays &&
                uniqueItemsInScope >= def.minUniqueItems
    }
}