package com.fostiva.app.i18n

import android.content.Context
import android.content.res.Configuration
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Fostiva — Gestion de la langue d'affichage.
 *
 * ── Principe ─────────────────────────────────────────────────────────────────────────────────────
 * La langue choisie est persistée dans un petit fichier SharedPreferences (`fostiva_locale`) et NON dans
 * le DataStore des préférences : elle doit être lisible de façon SYNCHRONE dans `attachBaseContext`,
 * c'est-à-dire avant Hilt, avant tout coroutine et avant le premier écran.
 *
 * Chaque point d'entrée (Application, Activity, Service) enveloppe son contexte avec [wrap] ; toutes les
 * ressources (`stringResource`, `getString`, notifications, widget, Android Auto) sortent alors dans la
 * langue choisie, indépendamment de la langue du téléphone.
 *
 * ⚠️ ATTENTION — le contexte de l'APPLICATION est figé dans la langue qui était active au démarrage du
 * processus. Après un changement de langue en direct, ne jamais lire de texte avec `applicationContext` :
 * utiliser un [UiText] résolu par l'écran (Activity recréée), ou `wrap(contexte)` qui relit la langue courante.
 *
 * ── Avant le choix (premier démarrage) ───────────────────────────────────────────────────────────
 * [isLanguageChosen] vaut false et l'application s'affiche en anglais (ressources `res/values/`) : c'est
 * l'écran de choix de langue, rédigé en anglais, qui s'affiche AVANT toute demande d'autorisation.
 *
 * ── Journalisation ───────────────────────────────────────────────────────────────────────────────
 * Cet objet vit avant l'injection de dépendances, il ne peut donc pas recevoir le DjLogger. Les messages
 * sont mis en file d'attente puis vidés dans le fichier de logs commun (catégorie SETTINGS) dès que
 * FostivaApp appelle [attachLogSink]. Rien n'est perdu, même ce qui est loggé dans attachBaseContext.
 */
object LocaleManager {

    private const val PREFS = "fostiva_locale"
    private const val KEY_CODE = "language_code"
    private const val TAG = "Langue"

    enum class Level { INFO, WARN }

    private data class PendingLog(val level: Level, val message: String)

    private val pending = ConcurrentLinkedQueue<PendingLog>()
    @Volatile private var sink: ((Level, String) -> Unit)? = null

    /** Appelé (thread appelant) après chaque vrai changement de langue : FostivaApp y recrée les canaux de notification. */
    @Volatile var onLanguageChanged: ((AppLanguage) -> Unit)? = null

    // ── Lecture ──────────────────────────────────────────────────────────────

    /** Langue enregistrée par l'utilisateur, ou null s'il n'a encore rien choisi (premier démarrage). */
    fun storedLanguage(context: Context): AppLanguage? =
        AppLanguage.fromCode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CODE, null))

    fun isLanguageChosen(context: Context): Boolean = storedLanguage(context) != null

    /** Langue réellement appliquée : le choix de l'utilisateur, sinon l'anglais (écran de choix initial). */
    fun effectiveLanguage(context: Context): AppLanguage = storedLanguage(context) ?: AppLanguage.DEFAULT

    /** Langue présélectionnée dans le menu du premier démarrage : celle du téléphone si gérée, sinon l'anglais. */
    fun suggestedLanguage(): AppLanguage = AppLanguage.fromSystem() ?: AppLanguage.DEFAULT

    // ── Application ──────────────────────────────────────────────────────────

    /**
     * Enveloppe un contexte pour qu'il utilise la langue de Fostiva. À appeler dans `attachBaseContext` de
     * l'Application, des Activities et des Services. Met aussi à jour `Locale.getDefault()` afin que les
     * formats de nombres et de dates (String.format, DateFormat…) suivent la langue de l'application.
     */
    fun wrap(base: Context): Context {
        val language = effectiveLanguage(base)
        val locale = language.locale
        Locale.setDefault(locale)
        val configuration = Configuration(base.resources.configuration)
        configuration.setLocale(locale)
        configuration.setLayoutDirection(locale)
        return base.createConfigurationContext(configuration)
    }

    /**
     * Enregistre la langue choisie. L'écriture est SYNCHRONE (`commit`) : l'activité est recréée
     * immédiatement après et doit relire la bonne valeur. L'appelant doit ensuite recréer l'activité
     * (`Activity.recreate()`) pour que l'interface se reconstruise dans la nouvelle langue.
     *
     * @return true si la langue a réellement changé (ou était encore non choisie).
     */
    fun setLanguage(context: Context, language: AppLanguage): Boolean {
        val previous = storedLanguage(context)
        val ok = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CODE, language.code).commit()
        if (!ok) {
            warn("ÉCHEC de l'enregistrement de la langue « ${language.code} » (SharedPreferences.commit a renvoyé false).")
            return false
        }
        info(
            "Langue enregistrée : ${previous?.code ?: "aucune (premier choix)"} → ${language.code} (${language.nativeName})" +
                    " · langue du téléphone : ${AppLanguage.fromSystem()?.code ?: "non gérée"}" +
                    " · sens d'écriture : ${if (language.isRtl) "droite → gauche" else "gauche → droite"}",
        )
        val changed = previous != language
        if (changed) onLanguageChanged?.invoke(language)
        return changed
    }

    // ── Journal ──────────────────────────────────────────────────────────────

    /** Branche le fichier de logs commun et y verse tout ce qui a été mis en attente avant l'injection. */
    fun attachLogSink(newSink: (Level, String) -> Unit) {
        sink = newSink
        while (true) {
            val line = pending.poll() ?: break
            newSink(line.level, line.message)
        }
    }

    fun info(message: String) = emit(Level.INFO, "[$TAG] $message")

    fun warn(message: String) = emit(Level.WARN, "[$TAG] $message")

    private fun emit(level: Level, message: String) {
        val current = sink
        if (current != null) current(level, message) else pending.add(PendingLog(level, message))
    }
}