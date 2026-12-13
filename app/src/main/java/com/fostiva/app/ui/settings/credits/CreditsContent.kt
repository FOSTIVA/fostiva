package com.fostiva.app.ui.settings.credits

import androidx.annotation.StringRes
import com.fostiva.app.R
import com.fostiva.app.util.LegalIdentity

/**
 * Fostiva — CONTENU de la page Préférences › Crédits et licences (aucun affichage ici : voir [CreditsSettingsPage]).
 *
 * NOUVEAU FICHIER — conçu pour qu'AJOUTER un crédit soit une opération d'une ligne, au fil de l'évolution de l'APK :
 *
 *  ➕ nouvelle PERSONNE (ex. un traducteur)      → ajouter un [CreditBlock.Person] dans la section [CreditsContent.creation] ;
 *  ➕ nouvelle BIBLIOTHÈQUE                       → ajouter un [Library] dans [CreditsContent.libraries] (nom + licence : valeurs
 *                                                   internationales, aucune traduction) ;
 *  ➕ nouveau BLOC (modèle, police, icônes…)      → ajouter un [CreditBlock.Card] dans la section voulue, avec ses chaînes
 *                                                   (une par langue) ; liens et listes facultatifs ;
 *  ➕ nouvelle SECTION                            → ajouter un [CreditSection] à [CreditsContent.sections].
 *
 * Les noms propres (personnes, modèles, bibliothèques, licences) sont des valeurs « internationales » écrites ici ; les
 * phrases explicatives sont des chaînes traduites (res/values/strings_legal.xml).
 *
 * BLOC MTG-UPF (licence CC BY-NC-SA 4.0) : la formulation d'attribution du MTG est reprise TELLE QUELLE (anglais, dans toutes les
 * langues : R.string.credits_mtg_attribution, non traduisible) avec ses deux adresses cliquables ; viennent ensuite, traduites,
 * le lien de la licence, la mention de conversion, la mention « hors GPL v3 », « usage non commercial uniquement » et
 * « aucun parrainage du MTG ». Toute modification du bloc [mtgBlock] doit être répercutée dans assets/models/NOTICE.txt.
 */

/** Lien affiché sous un bloc (ouvre le navigateur ; l'ouverture est journalisée). */
internal data class CreditLink(@StringRes val label: Int, val url: String)

/** Bibliothèque ou composant libre : nom et licence (valeurs internationales, non traduites). */
internal data class Library(val name: String, val license: String)

/**
 * Ligne de texte d'une fiche. [args] sont insérés dans la chaîne ; si [linkArgs] est vrai, chacun est une ADRESSE affichée
 * telle quelle et cliquable (ouverture dans le navigateur, journalisée).
 */
internal data class CreditLine(
    @StringRes val res: Int,
    val args: List<String> = emptyList(),
    val linkArgs: Boolean = false,
)

internal sealed class CreditBlock {
    /** Ligne « rôle — nom » (ex. Logo — Marianne). */
    data class Person(@StringRes val role: Int, val name: String) : CreditBlock()

    /**
     * Fiche : titre, texte, licence éventuelle (pastille), liste éventuelle (noms propres, références) et liens éventuels.
     * [bodyArgs] : valeurs insérées dans le texte (ex. le nom de la licence du code).
     */
    data class Card(
        @StringRes val title: Int,
        @StringRes val body: Int,
        val bodyArgs: List<String> = emptyList(),
        val license: String? = null,
        val bullets: List<String> = emptyList(),
        val links: List<CreditLink> = emptyList(),
        /** Phrase d'attribution imposée (affichée en premier, sous le titre). */
        val attribution: CreditLine? = null,
        /** Mentions complémentaires (une ligne chacune, avec puce), affichées avant [body]. */
        val lines: List<CreditLine> = emptyList(),
    ) : CreditBlock()

    /** Liste « nom — licence ». */
    data class Libraries(val items: List<Library>) : CreditBlock()
}

internal data class CreditSection(
    @StringRes val title: Int,
    @StringRes val intro: Int?,
    val blocks: List<CreditBlock>,
)

internal object CreditsContent {

    // ── L'application : licence du code + personnes ─────────────────────────────────────────────────────────────────
    private val creation = CreditSection(
        title = R.string.credits_section_app,
        intro = null,
        blocks = listOf(
            CreditBlock.Card(
                title = R.string.credits_code_title,
                body = R.string.credits_code_body,
                bodyArgs = listOf(LegalIdentity.CODE_LICENSE),
                license = LegalIdentity.CODE_LICENSE,
                links = listOf(CreditLink(R.string.credits_link_gpl, "https://www.gnu.org/licenses/gpl-3.0.en.html")),
            ),
            CreditBlock.Person(R.string.credits_role_development, LegalIdentity.DEVELOPER_CREDIT),
            CreditBlock.Person(R.string.credits_role_logo, LegalIdentity.LOGO_AUTHOR),
        ),
    )

    // ── Modèles d'intelligence artificielle (MTG-UPF / Essentia) ───────────────────────────────────────────────────
    /** Adresses citées par le MTG dans sa formulation d'attribution (et dans assets/models/NOTICE.txt). */
    private const val ESSENTIA_URL = "https://essentia.upf.edu/index.html"
    private const val MTG_URL = "https://www.upf.edu/web/mtg/home"
    private const val CC_BY_NC_SA_URL = "https://creativecommons.org/licenses/by-nc-sa/4.0/"

    /**
     * Bloc MTG-UPF — exigences de la CC BY-NC-SA 4.0 : crédit (formulation du MTG), lien vers la licence, indication des
     * modifications (conversion), aucun parrainage ; les modèles ne sont pas couverts par la GPL v3 du code.
     * Garder identique à assets/models/NOTICE.txt.
     */
    private val mtgBlock = CreditBlock.Card(
        title = R.string.credits_mtg_title,
        body = R.string.credits_mtg_body,                     // « Modèles utilisés : » (introduit la liste ci-dessous)
        license = "CC BY-NC-SA 4.0",
        attribution = CreditLine(R.string.credits_mtg_attribution, listOf(ESSENTIA_URL, MTG_URL), linkArgs = true),
        lines = listOf(
            CreditLine(R.string.credits_mtg_license_line, listOf(CC_BY_NC_SA_URL), linkArgs = true),
            CreditLine(R.string.credits_mtg_modified),
            CreditLine(R.string.credits_mtg_not_gpl),
            CreditLine(R.string.credits_mtg_noncommercial),
            CreditLine(R.string.credits_mtg_no_endorsement),
        ),
        bullets = listOf(
            "discogs-effnet-bs64-1",
            "genre_discogs400-discogs-effnet-1",
            "danceability-discogs-effnet-1",
            "mtg_jamendo_instrument-discogs-effnet-1",
            "mtg_jamendo_moodtheme-discogs-effnet-1",
            "msd-musicnn-1",
        ),
        links = listOf(
            CreditLink(R.string.credits_link_essentia, "https://essentia.upf.edu/models.html"),
        ),
    )

    private val mtgReferences = CreditBlock.Card(
        title = R.string.credits_refs_title,
        body = R.string.credits_refs_body,
        bullets = listOf(
            "P. Alonso-Jiménez, X. Serra, D. Bogdanov — Music Representation Learning Based on Editorial Metadata from Discogs (ISMIR 2022)",
            "P. Alonso-Jiménez, D. Bogdanov, J. Pons, X. Serra — TensorFlow Audio Models in Essentia (ICASSP 2020)",
        ),
    )

    private val aiModels = CreditSection(
        title = R.string.credits_section_ai,
        intro = R.string.credits_section_ai_intro,
        blocks = listOf(mtgBlock, mtgReferences),
    )

    // ── Logiciels libres utilisés ────────────────────────────────────────────────────────────────────────────────────
    private val libraries = CreditSection(
        title = R.string.credits_section_libs,
        intro = R.string.credits_section_libs_intro,
        blocks = listOf(
            CreditBlock.Libraries(
                listOf(
                    Library("Kotlin / kotlinx (coroutines, serialization)", "Apache 2.0"),
                    Library("AndroidX (Core, Lifecycle, Activity, DataStore, Room, WorkManager, Navigation, Palette, Glance)", "Apache 2.0"),
                    Library("Jetpack Compose et Material 3", "Apache 2.0"),
                    Library("Material Components for Android", "Apache 2.0"),
                    Library("Accompanist Permissions", "Apache 2.0"),
                    Library("Hilt / Dagger", "Apache 2.0"),
                    Library("Media3 / ExoPlayer", "Apache 2.0"),
                    Library("Coil", "Apache 2.0"),
                    Library("TensorFlow Lite", "Apache 2.0"),
                    Library("ONNX Runtime", "MIT"),
                    Library("OkHttp", "Apache 2.0"),
                    Library("Gson", "Apache 2.0"),
                    Library("Guava", "Apache 2.0"),
                    Library("ZXing", "Apache 2.0"),
                    Library("Timber", "Apache 2.0"),
                    Library("NanoHTTPD", "BSD 3-Clause"),
                    Library("JAudioTagger", "LGPL v2.1+"),
                    Library("TarsosDSP", "GPL v3"),
                ),
            ),
        ),
    )

    // ── Lien externe (téléchargeur YouTube) ─────────────────────────────────────────────────────────────────────────
    private val externalLinks = CreditSection(
        title = R.string.credits_section_external,
        intro = null,
        blocks = listOf(
            CreditBlock.Card(
                title = R.string.credits_external_title,
                body = R.string.credits_external_body,
            ),
        ),
    )

    /** Ordre d'affichage de la page. */
    val sections: List<CreditSection> = listOf(creation, aiModels, libraries, externalLinks)
}