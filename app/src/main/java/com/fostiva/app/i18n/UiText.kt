package com.fostiva.app.i18n

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Fostiva — Texte d'interface décrit SANS contexte, résolu au dernier moment.
 *
 * Les ViewModels, états d'UI, exceptions et services n'ont pas à connaître la langue : ils émettent un
 * [UiText] (identifiant de ressource + arguments), et c'est l'écran (ou la notification) qui le résout
 * avec son contexte localisé. Avantages : un seul endroit pour les textes (les fichiers `strings_*.xml`),
 * aucun texte français ou anglais écrit en dur dans la logique, et le texte suit un changement de langue.
 *
 * Exemples :
 *   UiText.res(R.string.toast_added_to_playlist, playlistName)
 *   UiText.plural(R.plurals.count_tracks, n)         // le nombre est aussi passé comme argument
 *   UiText.raw(song.title)                           // texte DÉJÀ prêt (titre de piste, nom de fichier…)
 *
 * Les arguments peuvent eux-mêmes être des [UiText] : ils sont résolus récursivement.
 */
sealed interface UiText {

    /** Texte déjà final (donnée utilisateur : titre, artiste, nom de dossier…). Jamais traduit. */
    data class Raw(val value: String) : UiText

    /** Chaîne de ressource `<string>` avec ses arguments (`%1$s`, `%2$d`…). */
    data class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText

    /** Ressource `<plurals>` : [count] choisit la forme (une, plusieurs…) et sert aussi d'argument `%1$d`. */
    data class Plural(@PluralsRes val id: Int, val count: Int, val args: List<Any> = emptyList()) : UiText

    /** Assemblage de plusieurs textes avec un séparateur (ex. bilans « a · b · c »). */
    data class Joined(val parts: List<UiText>, val separator: String = " · ") : UiText

    /** Résout le texte avec un contexte (celui de l'Activity, de l'Application ou du Service : tous sont localisés). */
    fun asString(context: Context): String = when (this) {
        is Raw -> value
        is Joined -> parts.joinToString(separator) { it.asString(context) }
        is Res -> context.getString(id, *resolveArgs(context, args))
        is Plural -> context.resources.getQuantityString(id, count, *resolveArgs(context, listOf<Any>(count) + args))
    }

    /** Version Compose : se recompose si le contexte (donc la langue) change. */
    @Composable
    fun asString(): String = asString(LocalContext.current)

    companion object {
        fun raw(value: String): UiText = Raw(value)

        fun res(@StringRes id: Int, vararg args: Any): UiText = Res(id, args.toList())

        fun plural(@PluralsRes id: Int, count: Int, vararg extraArgs: Any): UiText = Plural(id, count, extraArgs.toList())

        private fun resolveArgs(context: Context, args: List<Any>): Array<Any> =
            args.map { if (it is UiText) it.asString(context) else it }.toTypedArray()
    }
}

/**
 * Chaîne au pluriel côté Compose, sans API expérimentale : `quantityString(R.plurals.count_tracks, n, n)`.
 * Le nombre doit être repassé en argument si le texte contient `%1$d`.
 */
@Composable
fun quantityString(@PluralsRes id: Int, count: Int, vararg args: Any): String =
    LocalContext.current.resources.getQuantityString(id, count, *args)