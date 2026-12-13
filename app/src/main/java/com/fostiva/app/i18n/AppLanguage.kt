package com.fostiva.app.i18n

import android.content.res.Resources
import java.util.Locale

/**
 * Fostiva — Langues d'affichage de l'application (source UNIQUE de la liste des langues).
 *
 * Seul le texte VISIBLE par l'utilisateur change de langue. Les logs, commentaires et échanges
 * entre classes restent en français.
 *
 * ➕ POUR AJOUTER UNE LANGUE (aucun autre code à toucher) :
 *   1) créer le dossier `res/values-xx/` avec les mêmes fichiers `strings_*.xml` que `res/values/` (anglais) ;
 *   2) ajouter UNE ligne dans cet enum (code, nom écrit dans sa propre langue, balise de locale).
 *   Le menu déroulant (premier démarrage + Préférences › Langue) se remplit tout seul.
 *
 * @param code       code de dossier de ressources (`values-<code>`), aussi la valeur persistée.
 * @param nativeName nom de la langue DANS cette langue (jamais traduit : on doit le reconnaître même
 *                   quand on ne lit pas la langue courante).
 * @param localeTag  balise BCP-47 appliquée à l'application. Arabe : `-u-nu-latn` impose les chiffres
 *                   latins (0-9) partout (durées, compteurs, tailles) pour rester cohérent avec le reste.
 * @param isRtl      écriture de droite à gauche (le sens de mise en page est appliqué automatiquement).
 */
enum class AppLanguage(
    val code: String,
    val nativeName: String,
    val localeTag: String,
    val isRtl: Boolean = false,
) {
    ENGLISH("en", "English", "en"),
    FRENCH("fr", "Français", "fr"),
    SPANISH("es", "Español", "es"),
    GERMAN("de", "Deutsch", "de"),
    GREEK("el", "Ελληνικά", "el"),
    ARABIC("ar", "العربية", "ar-u-nu-latn", isRtl = true),
    CHINESE("zh", "简体中文", "zh-CN"),
    RUSSIAN("ru", "Русский", "ru");

    val locale: Locale get() = Locale.forLanguageTag(localeTag)

    companion object {
        /** Langue de repli : celle du dossier `res/values/`. */
        val DEFAULT = ENGLISH

        fun fromCode(code: String?): AppLanguage? = entries.firstOrNull { it.code == code }

        /**
         * Langue du TÉLÉPHONE si l'application la gère, sinon null. Lit la configuration système
         * (et non `Locale.getDefault()`, que [LocaleManager] modifie pour appliquer le choix de l'utilisateur).
         */
        fun fromSystem(): AppLanguage? {
            val systemLocale = Resources.getSystem().configuration.locales.get(0) ?: return null
            return entries.firstOrNull { it.locale.language == systemLocale.language }
        }
    }
}