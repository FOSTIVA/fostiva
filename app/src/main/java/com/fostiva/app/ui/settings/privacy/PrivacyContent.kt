package com.fostiva.app.ui.settings.privacy

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.ui.graphics.vector.ImageVector
import com.fostiva.app.R
import com.fostiva.app.util.LegalIdentity as Id

/**
 * Fostiva — Préférences › Confidentialité : CONTENU (données uniquement, aucun composable ici).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — c'est LE fichier à ouvrir pour AJOUTER ou MODIFIER une information de la politique
 * ════════════════════════════════════════════════════════════════════
 * Architecture (tout est séparé pour qu'une évolution soit rapide et sans risque) :
 *  - textes traduits        → res/values/strings_privacy.xml (8 langues, fichier dédié) ;
 *  - valeurs « internationales » (nom, SIRET, adresse, e-mail, durées, version…) → util/LegalIdentity.kt ;
 *  - structure et ordre     → CE FICHIER ;
 *  - affichage              → PrivacyRenderer.kt et ui/settings/PrivacySettingsPage.kt (à ne pas toucher pour du contenu).
 *
 * POUR AJOUTER UNE INFORMATION (ex. un nouveau service tiers) :
 *  1. écrire sa chaîne dans strings_privacy.xml, dans CHAQUE langue (les anciennes restent valables) ;
 *  2. ajouter UNE ligne au bon endroit de [PrivacyContent.blocks] (ex. `item(R.string.privacy_t_i_xxx_t, R.string.privacy_t_i_xxx_d)`) ;
 *  3. si le fond change : incrémenter [Id.POLICY_VERSION] et [Id.POLICY_DATE_ISO], puis ajouter une entrée EN TÊTE de [changes].
 * POUR AJOUTER UNE RUBRIQUE : une entrée dans [PrivacyTopic] (+ son titre et son résumé dans les chaînes) et son `when` dans [PrivacyContent.blocks].
 * POUR AJOUTER UN ARTICLE à la politique complète : une entrée dans [articles] (la numérotation est automatique).
 *
 * ⚠ AVANT LA PREMIÈRE PUBLICATION, relire ce contenu face à l'application réelle (checklist du plan §14/§18.4) :
 *  - le lien Notube (ui/player/NotubeLink.kt) est CONSERVÉ (décision de l'éditeur) et décrit ici (rubriques Réseau, Données,
 *    Tiers et articles de la politique) ; ses conditions d'utilisation détaillées sont dans ui/player/NotubeDisclaimerDialog.kt ;
 *  - AUCUN moyen de monétisation (don, paiement, sponsoring, publicité) : décision de l'éditeur. Il n'existe donc plus de rubrique
 *    « Soutien » ; ne pas en recréer sans décision explicite et sans mettre à jour le plan ;
 *  - rubrique « Permissions » : à confronter au manifeste FUSIONNÉ de l'APK final (bibliothèques comprises) ;
 *  - affirmation « aucune connexion vers Internet » : à confirmer par l'audit réseau du plan (PCAPdroid) ;
 *  - durées de conservation : propositions du plan §19, à valider (voir util/LegalIdentity.kt).
 */

/** Valeur insérée dans un texte traduit (%1$s, %2$d…) : toujours dans l'ordre des variables de la chaîne. */
sealed interface PrivacyArg {
    data class Text(val value: String) : PrivacyArg
    data class Number(val value: Int) : PrivacyArg
    /** Durée en mois, accordée par le pluriel de la langue (plurals privacy_unit_months). */
    data class Months(val value: Int) : PrivacyArg
    /** Durée en années, accordée par le pluriel de la langue (plurals privacy_unit_years). */
    data class Years(val value: Int) : PrivacyArg
}

/** Une chaîne traduite et ses valeurs. */
data class PrivacyLine(@StringRes val res: Int, val args: List<PrivacyArg> = emptyList())

/** Ce qu'un bouton de la page peut déclencher (hors de l'application : mail ou navigateur). */
sealed interface PrivacyAction {
    data class Email(val address: String) : PrivacyAction
    data class Url(val url: String) : PrivacyAction
}

/** Briques d'une page de rubrique (le rendu est dans PrivacyRenderer.kt). */
sealed interface PrivacyBlock {
    data class Heading(val line: PrivacyLine) : PrivacyBlock
    /** Titre numéroté d'un article de la politique complète. */
    data class ArticleHeading(val number: Int, @StringRes val title: Int) : PrivacyBlock
    data class Paragraph(val line: PrivacyLine) : PrivacyBlock
    data class Bullets(val lines: List<PrivacyLine>) : PrivacyBlock
    data class Numbered(val lines: List<PrivacyLine>) : PrivacyBlock
    /** Encadré mis en avant (information importante). */
    data class Note(val line: PrivacyLine) : PrivacyBlock
    /** Une fiche « titre + explication » (permissions, données stockées, services tiers). */
    data class Item(val title: PrivacyLine, val body: PrivacyLine) : PrivacyBlock
    /** Une ligne de l'historique des changements. */
    data class Change(val version: String, val dateIso: String, val line: PrivacyLine) : PrivacyBlock
    /** Une ligne cliquable (écrire un e-mail, ouvrir le site de l'autorité). */
    data class Action(val label: PrivacyLine, val action: PrivacyAction, val icon: ImageVector) : PrivacyBlock
}

/** Groupes de la page d'accueil, dans l'ordre d'affichage. */
enum class PrivacyGroup(@StringRes val title: Int) {
    ESSENTIALS(R.string.privacy_group_essentials),
    DATA(R.string.privacy_group_data),
    THIRD(R.string.privacy_group_third),
    MORE(R.string.privacy_group_more),
}

/** Rubriques (une page chacune), dans l'ordre d'affichage de leur groupe. L'identifiant sert au journal et à la restauration d'écran. */
enum class PrivacyTopic(
    val id: String,
    @StringRes val title: Int,
    @StringRes val summary: Int,
    val icon: ImageVector,
    val group: PrivacyGroup,
) {
    COMMITMENTS("engagements", R.string.privacy_topic_commitments, R.string.privacy_topic_commitments_summary, Icons.Rounded.Shield, PrivacyGroup.ESSENTIALS),
    NETWORK("reseau", R.string.privacy_topic_network, R.string.privacy_topic_network_summary, Icons.Rounded.Wifi, PrivacyGroup.ESSENTIALS),
    DATA("donnees", R.string.privacy_topic_data, R.string.privacy_topic_data_summary, Icons.Rounded.PhoneAndroid, PrivacyGroup.DATA),
    DJ("dj-ia", R.string.privacy_topic_dj, R.string.privacy_topic_dj_summary, Icons.Rounded.AutoAwesome, PrivacyGroup.DATA),
    PERMISSIONS("permissions", R.string.privacy_topic_perms, R.string.privacy_topic_perms_summary, Icons.Rounded.Key, PrivacyGroup.DATA),
    THIRD_PARTIES("tiers", R.string.privacy_topic_third, R.string.privacy_topic_third_summary, Icons.Rounded.Public, PrivacyGroup.THIRD),
    VERIFY("verifier", R.string.privacy_topic_verify, R.string.privacy_topic_verify_summary, Icons.Rounded.Verified, PrivacyGroup.MORE),
    POLICY("politique", R.string.privacy_topic_policy, R.string.privacy_topic_policy_summary, Icons.Rounded.Description, PrivacyGroup.MORE),
    CHANGES("historique", R.string.privacy_topic_changes, R.string.privacy_topic_changes_summary, Icons.Rounded.History, PrivacyGroup.MORE),
    CONTACT("contact", R.string.privacy_topic_contact, R.string.privacy_topic_contact_summary, Icons.Rounded.Mail, PrivacyGroup.MORE);

    companion object {
        fun fromId(id: String?): PrivacyTopic? = values().firstOrNull { it.id == id }
    }
}

object PrivacyContent {

    /** Les 5 points de l'en-tête de l'accueil. */
    val heroPoints: List<Int> = listOf(
        R.string.privacy_point_1, R.string.privacy_point_2, R.string.privacy_point_3,
        R.string.privacy_point_4, R.string.privacy_point_5,
    )

    /** Contenu d'une rubrique. */
    fun blocks(topic: PrivacyTopic): List<PrivacyBlock> = when (topic) {

        PrivacyTopic.COMMITMENTS -> listOf(
            p(R.string.privacy_c_intro),
            bullets(
                R.string.privacy_c_b1, R.string.privacy_c_b2, R.string.privacy_c_b3,
                R.string.privacy_c_b4, R.string.privacy_c_b5, R.string.privacy_c_b6,
            ),
            note(R.string.privacy_c_note),
        )

        PrivacyTopic.NETWORK -> listOf(
            h(R.string.privacy_n_h_internet),
            p(R.string.privacy_n_p_internet),
            h(R.string.privacy_n_h_speakers),
            p(R.string.privacy_n_p_speakers),
            // DÉCISION DE L'ÉDITEUR (trace) : le flux envoyé aux enceintes est servi par cast/LocalHttpServer sans authentification,
            // avec une adresse du type « idMorceau-hash-horodatage » (cast/CastBridge.registerStream) : DEVINABLE, donc accessible à tout
            // appareil du même réseau local pendant la lecture. L'éditeur choisit de le CONSERVER tel quel et de le DIRE clairement
            // dans la politique (cette note). Si un jour le jeton devient aléatoire/secret (SecureRandom), ajuster cette note.
            note(R.string.privacy_n_note_speakers),
            h(R.string.privacy_n_h_share),
            p(R.string.privacy_n_p_share),
            bullets(R.string.privacy_n_s_b1, R.string.privacy_n_s_b2, R.string.privacy_n_s_b3),
            h(R.string.privacy_n_h_qr),
            p(R.string.privacy_n_p_qr),
            h(R.string.privacy_n_h_location),
            p(R.string.privacy_n_p_location),
            h(R.string.privacy_n_h_other),
            p(R.string.privacy_n_p_other),
            // Liens vers l'extérieur (navigateur) : bannière de mise à jour, page Crédits et licences, bouton de téléchargement.
            h(R.string.privacy_n_h_links),
            p(R.string.privacy_n_p_links),
        )

        PrivacyTopic.DATA -> listOf(
            p(R.string.privacy_d_intro),
            h(R.string.privacy_d_h_stored),
            item(R.string.privacy_d_i_library_t, R.string.privacy_d_i_library_d),
            item(R.string.privacy_d_i_lists_t, R.string.privacy_d_i_lists_d),
            item(R.string.privacy_d_i_history_t, R.string.privacy_d_i_history_d),
            item(R.string.privacy_d_i_dj_t, R.string.privacy_d_i_dj_d),
            item(R.string.privacy_d_i_prefs_t, R.string.privacy_d_i_prefs_d),
            item(R.string.privacy_d_i_logs_t, R.string.privacy_d_i_logs_d),
            item(R.string.privacy_d_i_update_t, R.string.privacy_d_i_update_d),
            h(R.string.privacy_d_h_erase),
            p(R.string.privacy_d_p_erase),
            p(R.string.privacy_d_p_reset),
            h(R.string.privacy_d_h_backup),
            p(R.string.privacy_d_p_backup),
        )

        PrivacyTopic.DJ -> listOf(
            p(R.string.privacy_dj_p1),
            p(R.string.privacy_dj_p2),
            p(R.string.privacy_dj_p3),
        )

        PrivacyTopic.PERMISSIONS -> listOf(
            p(R.string.privacy_p_intro),
            item(R.string.privacy_p_audio_t, R.string.privacy_p_audio_d),
            item(R.string.privacy_p_notif_t, R.string.privacy_p_notif_d),
            item(R.string.privacy_p_bg_t, R.string.privacy_p_bg_d),
            item(R.string.privacy_p_net_t, R.string.privacy_p_net_d),
            item(R.string.privacy_p_nearby_t, R.string.privacy_p_nearby_d),
            item(R.string.privacy_p_bt_t, R.string.privacy_p_bt_d),
            item(R.string.privacy_p_nfc_t, R.string.privacy_p_nfc_d),
        )

        PrivacyTopic.THIRD_PARTIES -> listOf(
            h(R.string.privacy_t_h_in),
            p(R.string.privacy_t_p_in),
            h(R.string.privacy_t_h_out),
            p(R.string.privacy_t_p_out),
            item(R.string.privacy_t_i_github_t, R.string.privacy_t_i_github_d),
            item(R.string.privacy_t_i_email_t, R.string.privacy_t_i_email_d, text(Id.EMAIL_PROVIDER)),
            item(R.string.privacy_t_i_notube_t, R.string.privacy_t_i_notube_d),
        )

        PrivacyTopic.VERIFY -> listOf(
            p(R.string.privacy_v_intro),
            PrivacyBlock.Numbered(
                listOf(
                    line(R.string.privacy_v_1), line(R.string.privacy_v_2), line(R.string.privacy_v_3),
                    line(R.string.privacy_v_4), line(R.string.privacy_v_5, text(Id.SOURCE_URL)), line(R.string.privacy_v_6),
                )
            ),
        )

        PrivacyTopic.POLICY -> buildList {
            add(p(R.string.privacy_pol_intro))
            articles.forEachIndexed { index, article ->
                add(PrivacyBlock.ArticleHeading(index + 1, article.title))
                addAll(article.blocks)
            }
        }

        PrivacyTopic.CHANGES -> buildList {
            add(p(R.string.privacy_ch_intro))
            changes.forEach { add(PrivacyBlock.Change(it.version, it.dateIso, line(it.summary))) }
        }

        PrivacyTopic.CONTACT -> listOf(
            p(R.string.privacy_ct_who, text(Id.LEGAL_NAME), text(Id.LEGAL_STATUS), text(Id.SIRET)),
            p(R.string.privacy_ct_address, text(Id.ADDRESS)),
            PrivacyBlock.Action(line(R.string.privacy_ct_email, text(Id.CONTACT_EMAIL)), PrivacyAction.Email(Id.CONTACT_EMAIL), Icons.Rounded.Mail),
            PrivacyBlock.Action(line(R.string.privacy_ct_authority, text(Id.AUTHORITY_NAME)), PrivacyAction.Url(Id.AUTHORITY_URL), Icons.Rounded.Public),
        )
    }

    // ── Politique complète : un article = un titre + des blocs. Numérotation automatique (l'ordre de la liste). ─────────────

    private class Article(@StringRes val title: Int, val blocks: List<PrivacyBlock>)

    private val articles: List<Article> = listOf(
        Article(R.string.privacy_a1_t, listOf(
            p(R.string.privacy_a1_p, text(Id.LEGAL_NAME), text(Id.LEGAL_STATUS), text(Id.TRADE_NAME), text(Id.SIRET), text(Id.ADDRESS), text(Id.CONTACT_EMAIL)),
        )),
        Article(R.string.privacy_a2_t, listOf(p(R.string.privacy_a2_p))),
        Article(R.string.privacy_a3_t, listOf(p(R.string.privacy_a3_p))),
        Article(R.string.privacy_a4_t, listOf(p(R.string.privacy_a4_p))),
        Article(R.string.privacy_a7_t, listOf(p(R.string.privacy_a7_p, PrivacyArg.Months(Id.RETENTION_CONTACT_MONTHS)))),
        // AJOUT — rapport de support (Préférences › Aide et diagnostic) et liens vers l'extérieur.
        Article(R.string.privacy_a_diag_t, listOf(p(R.string.privacy_a_diag_p, PrivacyArg.Months(Id.RETENTION_CONTACT_MONTHS)))),
        Article(R.string.privacy_a_links_t, listOf(p(R.string.privacy_a_links_p))),
        Article(R.string.privacy_a8_t, listOf(p(R.string.privacy_a8_p, text(Id.SITE_HOST)))),
        Article(R.string.privacy_a10_t, listOf(
            p(R.string.privacy_a10_p, text(Id.EMAIL_PROVIDER)),
        )),
        Article(R.string.privacy_a11_t, listOf(p(R.string.privacy_a11_p))),
        Article(R.string.privacy_a12_t, listOf(p(R.string.privacy_a12_p, text(Id.AUTHORITY_NAME)))),
        Article(R.string.privacy_a13_t, listOf(
            p(R.string.privacy_a13_p, text(Id.CONTACT_EMAIL), text(Id.AUTHORITY_NAME), text(Id.AUTHORITY_URL)),
        )),
        Article(R.string.privacy_a14_t, listOf(p(R.string.privacy_a14_p))),
        Article(R.string.privacy_a15_t, listOf(p(R.string.privacy_a15_p))),
    )

    // ── Historique : la plus RÉCENTE version EN PREMIER. Chaque entrée garde sa propre date (jamais [Id.POLICY_DATE_ISO]). ───

    private class ChangeEntry(val version: String, val dateIso: String, @StringRes val summary: Int)

    private val changes: List<ChangeEntry> = listOf(
        // Date de la première version : à remplacer par la date de PUBLICATION réelle avant la mise en ligne.
        ChangeEntry("1.0", "2026-11-25", R.string.privacy_ch_1_0),
    )

    // ── Petits constructeurs pour garder les listes ci-dessus lisibles ──────────────────────────────────────────────────────

    private fun text(value: String) = PrivacyArg.Text(value)
    private fun line(@StringRes res: Int, vararg args: PrivacyArg) = PrivacyLine(res, args.toList())
    private fun h(@StringRes res: Int) = PrivacyBlock.Heading(line(res))
    private fun p(@StringRes res: Int, vararg args: PrivacyArg) = PrivacyBlock.Paragraph(line(res, *args))
    private fun note(@StringRes res: Int, vararg args: PrivacyArg) = PrivacyBlock.Note(line(res, *args))
    private fun bullets(vararg res: Int) = PrivacyBlock.Bullets(res.map { line(it) })
    private fun item(@StringRes title: Int, @StringRes body: Int, vararg bodyArgs: PrivacyArg) =
        PrivacyBlock.Item(line(title), line(body, *bodyArgs))
}