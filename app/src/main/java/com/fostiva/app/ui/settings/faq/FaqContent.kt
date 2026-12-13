package com.fostiva.app.ui.settings.faq

import android.content.res.Resources
import androidx.annotation.StringRes
import com.fostiva.app.R
import com.fostiva.app.util.FuzzyMatcher

/**
 * Fostiva — Préférences › FAQ : CONTENU (données uniquement, aucun composable ici).
 *
 * ════════════════════════════════════════════════════════════════════
 * C'EST LE FICHIER À OUVRIR POUR AJOUTER, RETIRER OU RÉORDONNER DES QUESTIONS
 * ════════════════════════════════════════════════════════════════════
 * Architecture (même principe que la Confidentialité : PrivacyContent / PrivacyRenderer) :
 *  - textes traduits  → res/values/strings_faq.xml (un fichier par langue, MÊMES clés partout) ;
*  - liste et ordre   → CE FICHIER ([FaqContent.entries]) ;
*  - affichage        → ui/settings/FaqSettingsPage.kt (recherche, repli / dépli) — à ne pas toucher pour du contenu.
*
* ── POUR AJOUTER UNE QUESTION (3 étapes, rien d'autre) ─────────────────────────────────────────
*  1. Choisir un identifiant court, en minuscules et chiffres/underscores, UNIQUE (ex. `sleep_timer`).
*  2. Dans CHAQUE fichier res/values/strings_faq.xml (values, values-fr, -es, -de, -el, -ar, -zh, -ru), ajouter deux chaînes
*     de même clé partout :
*         <string name="faq_sleep_timer_q">La question ?</string>
*         <string name="faq_sleep_timer_a">La réponse.</string>
*  3. Ajouter UNE ligne à [FaqContent.entries] :
*         faq("sleep_timer", priority = 110, R.string.faq_sleep_timer_q, R.string.faq_sleep_timer_a),
*
* ── PRIORITÉ ───────────────────────────────────────────────────────────────────────────────────
*  Le plus PETIT nombre est affiché en PREMIER. À égalité, l'ordre de déclaration dans la liste est conservé.
*  Les priorités d'origine vont de 10 en 10 (10, 20, 30…) : pour insérer une question entre deux autres, prendre un
*  nombre intermédiaire (ex. 25 entre 20 et 30) sans toucher aux autres. Un thème qui doit passer devant tout : 1.
*
* ── POUR AJOUTER UNE LANGUE ────────────────────────────────────────────────────────────────────
*  Créer res/values-xx/strings_faq.xml avec EXACTEMENT les mêmes clés que res/values/strings_faq.xml. Rien à changer ici.
*  Une clé absente dans une langue retombe automatiquement sur l'anglais (res/values/) : jamais de crash ni de texte vide.
*
* ── RÈGLES D'ÉCRITURE (pour toute personne ou IA qui génère des questions) ─────────────────────
*  • Question : une phrase courte, comme l'utilisateur la poserait. Réponse : 2 à 4 phrases, simples, sans jargon.
*  • Ton : chaleureux, pour tous les âges, tutoiement (ou équivalent informel) quand la langue le permet.
*  • Nommer les réglages EXACTEMENT comme dans l'application, dans la langue concernée (reprendre les libellés de
*    strings_settings.xml / strings_cast.xml / strings_share.xml / strings_playlists.xml de cette langue). Chemin avec « › ».
*  • Ne rien affirmer qui ne soit pas vérifié dans l'application. Ne pas écrire de chiffres susceptibles de changer.
*  • XML : apostrophe typographique ’ (ou \'), « & » → &amp;, retour à la ligne → \n. Ne pas traduire : Fostiva, F-Mix, M3U8,
*    XSPF, PLS, NFC, Wi-Fi, Sonos, DLNA, DJ (sauf si la langue a déjà un mot établi dans l'application).
*  • La recherche de la page fonctionne sur la question ET la réponse, sans tenir compte des accents ni des majuscules :
*    mettre les mots que les gens taperaient (ex. « batterie », « Sonos », « dossier ») dans la question ou la réponse.
*/

/** Une entrée du catalogue : identifiant, priorité et références aux deux textes traduits. */
data class FaqEntry(
    val id: String,
    val priority: Int,
    @StringRes val question: Int,
    @StringRes val answer: Int,
)

/** Une entrée résolue dans la langue courante, prête à afficher et à rechercher. */
data class FaqItem(
    val id: String,
    val priority: Int,
    val question: String,
    val answer: String,
    /** Question + réponse normalisées (minuscules, sans accents ni ponctuation), construites UNE fois par langue. */
    val searchLine: String,
)

object FaqContent {

    private fun faq(id: String, priority: Int, @StringRes question: Int, @StringRes answer: Int) =
        FaqEntry(id, priority, question, answer)

    /**
     * ➕ LE CATALOGUE. Ordre d'affichage = priorité croissante (voir l'en-tête du fichier).
     * Les identifiants servent aussi au journal (« question dépliée : offline »).
     */
    val entries: List<FaqEntry> = listOf(
        faq("offline",            priority = 10,  R.string.faq_offline_q,            R.string.faq_offline_a),
        faq("library_missing",    priority = 20,  R.string.faq_library_missing_q,    R.string.faq_library_missing_a),
        faq("exclude_folders",    priority = 30,  R.string.faq_exclude_folders_q,    R.string.faq_exclude_folders_a),
        faq("dj",                 priority = 40,  R.string.faq_dj_q,                 R.string.faq_dj_a),
        faq("transitions",        priority = 50,  R.string.faq_transitions_q,        R.string.faq_transitions_a),
        faq("equalizer",          priority = 60,  R.string.faq_equalizer_q,          R.string.faq_equalizer_a),
        faq("background_stop",    priority = 70,  R.string.faq_background_stop_q,    R.string.faq_background_stop_a),
        faq("playlists_transfer", priority = 80,  R.string.faq_playlists_transfer_q, R.string.faq_playlists_transfer_a),
        faq("cast",               priority = 90,  R.string.faq_cast_q,               R.string.faq_cast_a),
        faq("share",              priority = 100, R.string.faq_share_q,              R.string.faq_share_a),
    )

    /** Identifiants déclarés plusieurs fois (erreur de contenu) : seule la première occurrence est affichée. */
    val duplicateIds: List<String> = entries.groupBy { it.id }.filterValues { it.size > 1 }.keys.toList()

    /**
     * Résout les textes dans la langue de [resources] et trie par priorité croissante (tri STABLE : à priorité égale,
     * l'ordre de déclaration est conservé). Les doublons d'identifiant sont écartés (une clé en double ferait planter la liste).
     */
    fun resolve(resources: Resources): List<FaqItem> =
        entries
            .distinctBy { it.id }
            .sortedBy { it.priority }
            .map { entry ->
                val question = resources.getString(entry.question)
                val answer = resources.getString(entry.answer)
                FaqItem(
                    id = entry.id,
                    priority = entry.priority,
                    question = question,
                    answer = answer,
                    searchLine = FuzzyMatcher.buildSearchLine(question, answer),
                )
            }

    /**
     * Filtre [items] avec la saisie [query] : TOUS les mots saisis doivent apparaître (dans la question ou la réponse), dans
     * n'importe quel ordre. Réutilise la normalisation de [FuzzyMatcher] (accents, majuscules, ponctuation ignorés — valable
     * aussi pour le grec, le russe, l'arabe et le chinois). Saisie vide = tout est affiché.
     */
    fun filter(items: List<FaqItem>, query: String): List<FaqItem> {
        val words = FuzzyMatcher.normalizeLoose(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return items
        return items.filter { item -> words.all { word -> FuzzyMatcher.matchesSearchLine(word, item.searchLine) } }
    }
}