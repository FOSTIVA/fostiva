package com.fostiva.app.util

/**
 * Fostiva — IDENTITÉ ET INFORMATIONS LÉGALES : SOURCE UNIQUE.
 *
 * ⚠ C'EST LE SEUL FICHIER À MODIFIER pour renseigner (ou changer) l'éditeur, le contact, le SIRET, l'adresse,
 * le prestataire cité, les durées de conservation et la version de la politique de confidentialité.
 * La page Préférences › Confidentialité (ui/settings/privacy) lit ces valeurs et les insère dans les textes
 * traduits : AUCUNE traduction à modifier quand une valeur change (ce sont des valeurs « internationales »).
 *
 * Tant qu'une valeur n'est pas connue, elle vaut [UNDEFINED] : c'est ce texte qui s'affiche dans l'application.
 * AVANT LA PREMIÈRE PUBLICATION : remplacer toutes les valeurs [UNDEFINED] (voir la liste ci-dessous).
 */
object LegalIdentity {

    /** Texte affiché tant qu'une information n'est pas renseignée. */
    const val UNDEFINED = "Valeur_non_définie"

    // ── Éditeur (responsable du traitement) ─────────────────────────────────────────────────────────
    /** Nom commercial affiché partout (À propos, politique). */
    const val TRADE_NAME = "Fostiva"
    /** Nom et prénom de l'éditeur (obligatoire pour un entrepreneur individuel). */
    const val LEGAL_NAME = UNDEFINED
    /** Statut juridique (ex. entrepreneur individuel / micro-entreprise). */
    const val LEGAL_STATUS = UNDEFINED
    const val SIRET = UNDEFINED
    /** Adresse postale (ou de domiciliation) de l'éditeur. */
    const val ADDRESS = UNDEFINED
    /** Adresse e-mail de contact PUBLIQUE (utilisée aussi par Préférences › À propos). À remplacer par l'adresse définitive (plan §0.21). */
    const val CONTACT_EMAIL = "contact@fostiva.com"

    // ── Site de téléchargement et code source ───────────────────────────────────────────────────────
    /** Domaine du site (GitHub Pages, décidé au plan §0.21). */
    const val SITE_HOST = "fostiva.com"
    /** Adresse du dépôt public du code source (licence GPL v3). */
    const val SOURCE_URL = UNDEFINED

    // ── Prestataires cités dans la politique ────────────────────────────────────────────────────────
    // (Plus de cercle de soutien ni de prestataire de paiement : Fostiva n'a AUCUN moyen de monétisation — décision de l'éditeur.)
    /** Fournisseur de la messagerie de contact. */
    const val EMAIL_PROVIDER = UNDEFINED

    // ── Autorité de contrôle ────────────────────────────────────────────────────────────────────────
    const val AUTHORITY_NAME = "CNIL"
    const val AUTHORITY_URL = "https://www.cnil.fr"

    // ── Durées de conservation (propositions du plan §19 à valider avant la publication) ───────────
    const val RETENTION_CONTACT_MONTHS = 12

    // ── Licences, crédits et liens (page Préférences › Crédits et licences, écran de démarrage, bannière de mise à jour) ──
    /** Licence du CODE de Fostiva (les modèles d'IA, le logo et les bibliothèques ont chacun leur propre licence). */
    const val CODE_LICENSE = "GPL v3"
    /** Personne créditée sur l'écran de démarrage (badge « Credits : Nicolas HOSTE »). */
    const val DEVELOPER_CREDIT = "Nicolas HOSTE"
    /** Auteure du logo principal (créditée dans Crédits et licences : « Logo : Marianne » — prénom seul, à sa demande). */
    const val LOGO_AUTHOR = "Marianne"
    /**
     * Page de téléchargement ouverte par la bannière de mise à jour (le site sera développé pour s'accorder avec l'APK).
     * ⚠ Adresse PROPOSÉE : à créer sur le site avant la publication.
     */
    const val DOWNLOAD_URL = "https://$SITE_HOST/download"

    // ── Politique de confidentialité ────────────────────────────────────────────────────────────────
    /** Version du texte : à incrémenter À CHAQUE modification de fond (et ajouter une ligne à l'historique dans PrivacyContent). */
    const val POLICY_VERSION = "1.0"
    /** Date de dernière mise à jour, AAAA-MM-JJ (affichée dans la langue de l'utilisateur). */
    const val POLICY_DATE_ISO = "2026-11-25"
}