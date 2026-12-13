package com.fostiva.app.dj.stats.normalize

/**
 * Fostiva — Page Statistiques : dictionnaire SEED (semences) d'alias de genres
 * multilingues → clé canonique.
 *
 * IMPORTANT — ce dictionnaire est volontairement PARTIEL. Il ne couvre que les
 * grandes familles de genres et leurs traductions les plus courantes dans les
 * tags ID3/Vorbis observés en pratique (FR/EN/DE/ES/PT/IT). Il ne prétend PAS
 * couvrir l'intégralité des micro-genres existants — c'est le rôle du clustering
 * flou de [GenreNormalizer] (similarité de tokens/Levenshtein) de rapprocher les
 * variantes non répertoriées ici (fautes de frappe, séparateurs différents,
 * abréviations). Un genre non reconnu ET non similaire à un genre déjà vu reste
 * SEUL dans son propre groupe — on ne force jamais un rapprochement hasardeux.
 *
 * Toutes les clés de ce dictionnaire sont déjà passées par
 * [TextNormalizationUtils.foldForCompare] (minuscules, sans accents) — voir
 * [GenreNormalizer.buildDictionaryIndex].
 */
internal object GenreDictionary {

    /**
     * Alias -> clé canonique (nom d'affichage final, en français, choisi comme
     * référence stable — voir GenreNormalizer pour comment il est affiché).
     */
    val ALIASES: Map<String, String> = buildRawAliasMap().mapKeys {
        TextNormalizationUtils.foldForCompare(it.key)
    }

    private fun buildRawAliasMap(): Map<String, String> {
        val map = LinkedHashMap<String, String>()

        fun group(canonical: String, vararg aliases: String) {
            map[canonical] = canonical
            for (alias in aliases) map[alias] = canonical
        }

        group(
            "Hip-Hop / Rap",
            "hip hop", "hiphop", "hip-hop", "rap", "rap francais", "trap",
            "hip hop rap", "urban", "grime",
        )
        group(
            "Rock",
            "rock", "rock alternatif", "alternative rock", "hard rock",
            "classic rock", "rock and roll", "rock n roll", "punk rock",
            "indie rock", "prog rock", "rockmusik",
        )
        group(
            "Pop",
            "pop", "pop music", "popmusik", "musica pop", "musique pop",
            "k pop", "kpop", "j pop", "jpop", "synth pop", "synthpop",
        )
        group(
            "Électronique",
            "electronic", "electronica", "electro", "electronique",
            "elektronische musik", "elektronisch", "musica electronica",
            "edm", "house", "techno", "trance", "dubstep", "drum and bass",
            "dnb", "idm",
        )
        group(
            "R&B / Soul",
            "rnb", "r b", "r&b", "rhythm and blues", "soul", "neo soul",
            "musica soul",
        )
        group(
            "Jazz",
            "jazz", "musique jazz", "jazzmusik", "musica jazz",
        )
        group(
            "Classique",
            "classical", "classique", "musique classique", "klassik",
            "klassische musik", "musica classica", "clasica",
        )
        group(
            "Reggae",
            "reggae", "musique reggae", "reggaeton", "dancehall", "ska",
        )
        group(
            "Métal",
            "metal", "metal music", "metalmusik", "heavy metal",
            "death metal", "black metal", "musica metal",
        )
        group(
            "Country",
            "country", "country music", "musique country", "countrymusik",
        )
        group(
            "Folk",
            "folk", "folk music", "musique folklorique", "volksmusik",
            "musica folk",
        )
        group(
            "Latino",
            "latin", "latino", "musica latina", "musique latine",
            "salsa", "bachata", "cumbia",
        )
        group(
            "Blues",
            "blues", "musique blues", "bluesmusik", "musica blues",
        )
        group(
            "Punk",
            "punk", "punk music", "musique punk", "punkmusik",
        )
        group(
            "Indie",
            "indie", "independent", "musique independante",
            "indie pop", "indie folk",
        )
        group(
            "Musique du monde / Africaine",
            "world music", "musique du monde", "weltmusik",
            "african music", "musique africaine", "afrikanische musik",
            "musica africana", "afrobeat", "afrobeats", "afropop",
        )
        group(
            "Bande originale / Instrumental",
            "soundtrack", "bande originale", "film score", "filmmusik",
            "musica de pelicula", "instrumental", "musique instrumentale",
        )
        group(
            "Chanson française",
            "chanson francaise", "chanson", "variete francaise",
        )
        group(
            "Gospel",
            "gospel", "musique gospel", "gospelmusik", "christian",
            "musique chretienne",
        )
        group(
            "Ambient / Chill",
            "ambient", "chill", "chillout", "lounge", "downtempo",
        )
        group(
            "Funk / Disco",
            "funk", "disco", "musique disco", "discomusik",
        )

        return map
    }
}