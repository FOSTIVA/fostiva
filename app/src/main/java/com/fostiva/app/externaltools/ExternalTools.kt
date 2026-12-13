package com.fostiva.app.externaltools

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.fostiva.app.BuildConfig

/**
 * Fostiva — « OUTILS EXTERNES » : lien OPTIONNEL vers un site Web tiers indépendant.
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — fonction isolée pour pouvoir être retirée en un seul commit
 * ════════════════════════════════════════════════════════════════════
 * Ce que fait la fonction : ouvrir une adresse dans le NAVIGATEUR de l'utilisateur. Rien d'autre :
 *  - pas de WebView, pas de page intégrée, pas de script injecté, pas de formulaire rempli ;
 *  - aucune donnée envoyée au site : l'adresse est ouverte telle quelle, sans paramètre, sans référent, sans contenu du
 *    presse-papiers, sans identifiant (le script Gradle refuse d'ailleurs toute adresse contenant « ? » ou « # ») ;
 *  - rien n'est téléchargé, converti, hébergé, relayé ni importé par Fostiva.
 *
 * DRAPEAU DE COMPILATION (retrait en UNE ligne) : la fonction n'existe dans l'APK que si, dans `local.properties`
 * (non versionné) ou `gradle.properties`, on écrit :
 *     fostiva.externalTools=true
 *     fostiva.externalToolsUrl=https://…           (https obligatoire, sans « ? » ni « # »)
 * Sans ces lignes — c'est le cas par défaut — [IS_AVAILABLE] vaut false : la ligne de la page Préférences disparaît,
 * le code devient inatteignable (R8 le retire en release) et l'adresse n'est PAS présente dans l'APK ([URL] = "").
 *
 * POUR RETIRER LA FONCTION DÉFINITIVEMENT : supprimer le dossier `externaltools/`, `ExternalToolsSettingsPage.kt`,
 * `strings_external_tools.xml` (8 langues), la valeur `SettingsPage.EXTERNAL_TOOLS` et sa branche dans SettingsPageHost,
 * la section dans SettingsScreen, la clé `EXTERNAL_TOOLS_CONSENT_AT` de UserPreferences et le bloc du build.gradle.kts.
 */
object ExternalTools {

    /** La fonction est-elle compilée dans cet APK ? (constante : permet à R8 d'éliminer tout le code associé) */
    const val IS_AVAILABLE: Boolean = BuildConfig.EXTERNAL_TOOLS_ENABLED

    /** Adresse ouverte ; vide quand la fonction n'est pas compilée. */
    private const val URL: String = BuildConfig.EXTERNAL_TOOLS_URL

    /** Nom d'hôte affiché à l'utilisateur (ex. « exemple.com ») : il sait ainsi précisément ce qui va s'ouvrir. */
    val host: String get() = Uri.parse(URL).host.orEmpty()

    /** Ouvre le site dans le navigateur. Retourne false si la fonction est absente ou si aucun navigateur n'est disponible. */
    fun open(context: Context): Boolean {
        if (!IS_AVAILABLE || URL.isBlank()) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(URL)).addCategory(Intent.CATEGORY_BROWSABLE)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}