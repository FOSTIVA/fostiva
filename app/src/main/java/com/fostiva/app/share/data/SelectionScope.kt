package com.fostiva.app.share.data

import com.fostiva.app.i18n.UiText

/**
 * Ce que l'émetteur veut partager : des titres précis (le titre en cours, une sélection, un artiste, un
 * album, un genre… venus des menus d'actions) ou une playlist entière.
 *
 * CHANGEMENT — l'ancien hub savait aussi choisir « toute la bibliothèque », un artiste, un album, un genre,
 * une lettre ou une sélection manuelle. Ces choix existent déjà dans les menus d'actions de chaque onglet
 * (qui fournissent directement les titres, donc [Ids]) : ils ont été retirés du partage pour l'alléger.
 * « Toute la bibliothèque » passe désormais par le bouton « tout sélectionner » de l'onglet Titres.
 */
sealed class SelectionScope {
    data class Ids(val ids: List<Long>, val label: UiText) : SelectionScope()
    data class Playlist(val id: Long, val name: String) : SelectionScope()
}