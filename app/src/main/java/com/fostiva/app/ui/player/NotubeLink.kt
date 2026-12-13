package com.fostiva.app.ui.player

import android.content.Context
import com.fostiva.app.externaltools.ExternalTools

/**
 * Fostiva — Lien vers le service tiers de téléchargement (Notube : téléchargeur YouTube), depuis l'écran Lecture.
 *
 * DÉCISION DE L'ÉDITEUR : le lien est conservé, protégé par des conditions d'utilisation détaillées que l'utilisateur doit
 * accepter (case à cocher) avant la première ouverture ([NotubeDisclaimerDialog]). La preuve de l'accord est enregistrée SUR LE
 * TÉLÉPHONE uniquement (date/heure, version du texte, version de l'application : voir UserPreferences.setNotubeConsent) et
 * écrite dans le fichier de log (catégorie UI).
 *
 * CORRECTIF (outils externes) : ce bouton dépend désormais de Préférences › Outils externes.
 *  - Outils externes DÉSACTIVÉS (état par défaut) : le bouton reste visible, grisé, mais ne redirige PLUS vers le site ; un tap
 *    explique qu'il faut activer les outils externes et propose d'ouvrir cette page des Préférences (voir PlayerTopBar).
 *  - ACTIVÉS : le bouton, les conditions et leur enregistrement fonctionnent exactement comme avant.
 *  - Fonction non compilée dans l'APK ([ExternalTools.IS_AVAILABLE] = false) : le bouton n'est pas affiché.
 * L'adresse n'est donc plus écrite ici : il n'y en a qu'UNE, celle des outils externes (`local.properties`,
 * `fostiva.externalToolsUrl`), absente de l'APK tant que la fonction n'est pas compilée.
 *
 * ⚠ SI LE TEXTE DES CONDITIONS CHANGE SUR LE FOND (chaînes `notube_terms_*`) : incrémenter [TERMS_VERSION] — l'accord est
 * alors redemandé à tous les utilisateurs. Un simple changement de traduction ne l'exige pas.
 *
 * Fostiva n'ouvre RIEN dans l'app : elle délègue au NAVIGATEUR du téléphone (Intent ACTION_VIEW). Aucune requête réseau n'est
 * faite par Fostiva elle-même, et l'adresse ne contient aucun paramètre de suivi.
 */
object NotubeLink {

    /** Version du texte des conditions (voir la note ci-dessus). */
    const val TERMS_VERSION = 1

    /**
     * Ouvre le site des outils externes dans le navigateur. Retourne true si le navigateur a été lancé, false si aucun
     * navigateur n'est disponible (ou fonction non compilée) : l'appelant le logue et prévient l'utilisateur.
     */
    fun open(context: Context): Boolean = ExternalTools.open(context)
}