package com.fostiva.app.portability

/**
 * Fostiva — Reconnaît un nom de playlist qui désigne les FAVORIS (« Favoris », « Favoris (2) », « favoris[coeur] », « ❤ Favoris »,
 * « Favorites », « Favoriten »…) à l'import d'une playlist.
 *
 * Pourquoi : importer une playlist nommée comme les favoris créait une deuxième playlist « Favoris (2) » à côté de « ❤ Favoris ».
 * L'import propose maintenant d'ajouter ses titres aux favoris (voir PlaylistImporter.finish).
 *
 * Normalisation (fonction pure, SANS regex — voir [PlaylistNameMatcher]) : on retire les groupes entre parenthèses / crochets /
 * accolades (« (2) », « [coeur] »), les accents, puis tout ce qui n'est pas une lettre (espaces, chiffres, symboles, émojis) et on passe
 * en minuscules. Le résultat est comparé à [KNOWN]. Les formes sont centralisées ICI : ajouter une langue = ajouter son mot dans [KNOWN].
 */
object FavoritesNameMatcher {

    /** Formes normalisées reconnues (sans accents, lettres minuscules seulement) — langues de l'application : en, fr, de, es, ru, zh, ar, el. */
    private val KNOWN: Set<String> = setOf(
        // français
        "favoris", "mesfavoris",
        // anglais
        "favorites", "favourites", "myfavorites", "myfavourites",
        // allemand
        "favoriten", "meinefavoriten",
        // espagnol
        "favoritos", "misfavoritos",
        // russe
        "избранное", "избранные",
        // chinois
        "收藏", "我的收藏", "收藏夹",
        // arabe
        "المفضلة", "المفضله",
        // grec (sans accents)
        "αγαπημενα",
    )

    /** Forme comparable d'un nom (voir description de la classe). */
    fun normalize(name: String): String = PlaylistNameMatcher.fold(PlaylistNameMatcher.stripGroups(name), keepDigits = false)

    /** true si [name] désigne les favoris. */
    fun isFavoritesName(name: String): Boolean = normalize(name) in KNOWN
}