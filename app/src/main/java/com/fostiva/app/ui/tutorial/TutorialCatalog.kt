package com.fostiva.app.ui.tutorial

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.ui.graphics.vector.ImageVector
import com.fostiva.app.R
import com.fostiva.app.externaltools.ExternalTools

/**
 * Fostiva — CATALOGUE DES TUTORIELS (source unique : aucune autre liste à tenir à jour).
 *
 * ═══ COMMENT AJOUTER UN TUTORIEL (nouvelle fonctionnalité) ═══
 *  1. Ajouter ses textes dans `strings_tutorials.xml` (valeurs par défaut en anglais + les 7 langues).
 *  2. Ajouter un [TutorialChapter] à [TutorialCatalog.chapters] (à la position voulue : l'ordre de la liste EST l'ordre du tour).
 *  3. C'est tout : il apparaît dans Préférences › Tutoriels, dans le tour complet, et — comme son identifiant n'a
 *     jamais été vu — une bannière « nouveaux guides » le propose une fois au lancement suivant.
 *
 * ═══ MODIFIER UN TUTORIEL DÉJÀ PUBLIÉ ═══
 *  Incrémenter [TutorialChapter.revision] : il redevient « non vu » et la bannière le repropose une fois.
 *
 * ═══ RÈGLES D'ÉCRITURE ═══
 *  - Une étape = un bouton ou un petit ensemble de boutons, une idée, 1 à 3 phrases courtes.
 *  - [TutorialStep.quick] = fait partie du tour rapide (les fonctions phares seulement).
 *  - [TutorialStep.screen] + [TutorialStep.targets] : la page réelle à ouvrir et le(s) vrai(s) bouton(s) à mettre en lumière
 *    (voir TutorialTargets.kt pour déclarer un nouveau bouton ciblable). Le texte s'affiche sur la zone assombrie, du côté opposé.
 *  - [TutorialStep.icons] : icônes de REPLI (étape sans cible, ou cible absente de l'écran). Les libellés réutilisent les textes
 *    déjà traduits de l'app (ex. player_next) : rien à retraduire.
 *  - Les champs [TutorialChapter.label] / [TutorialStep.label] sont en FRANÇAIS : ils ne servent qu'aux logs.
 */

/** Niveau de parcours : tour rapide, tour complet, un seul chapitre (rejeu), ou nouveautés (chapitres jamais vus). */
enum class TourLevel { QUICK, FULL, CHAPTER, NEWS }

/** Une icône illustrant une étape : la VRAIE icône du bouton de l'app, avec son libellé déjà traduit. */
data class TutorialIcon(
    val icon: ImageVector,
    @StringRes val labelRes: Int? = null,
    /** true = couleur d'accent (état actif du bouton), false = couleur neutre (état inactif). */
    val accent: Boolean = true,
)

data class TutorialStep(
    val id: String,
    val label: String,
    @StringRes val titleRes: Int,
    @StringRes val bodyRes: Int,
    /** Textes (ids de ressources) insérés dans [bodyRes] à la place de %1$s, %2$s… (noms déjà traduits des sections). */
    val bodyArgs: List<Int> = emptyList(),
    val icons: List<TutorialIcon> = emptyList(),
    /** Page à ouvrir dans l'app quand l'étape s'affiche (l'app y navigue elle-même). */
    val screen: TutorialScreen = TutorialScreen.NONE,
    /** Éléments RÉELS de l'app mis en lumière (le reste de l'écran est assombri). Vide = pas de mise en lumière, carte centrée + [icons]. */
    val targets: List<TutorialTarget> = emptyList(),
    val quick: Boolean = false,
    /** Phrase supplémentaire optionnelle, affichée seulement si [extraVisible] est vrai. */
    @StringRes val extraRes: Int? = null,
    val extraArgs: List<Int> = emptyList(),
    val extraVisible: () -> Boolean = { true },
)

data class TutorialChapter(
    val id: String,
    val label: String,
    val revision: Int,
    @StringRes val titleRes: Int,
    @StringRes val summaryRes: Int,
    val icon: ImageVector,
    val steps: List<TutorialStep>,
)

object TutorialCatalog {

    val chapters: List<TutorialChapter> = listOf(

        // ── 1. Bibliothèque ─────────────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "library", label = "Votre musique", revision = 1,
            titleRes = R.string.tut_library_title, summaryRes = R.string.tut_library_summary, icon = Icons.Rounded.LibraryMusic,
            steps = listOf(
                TutorialStep(
                    id = "offline", label = "Toute la musique, hors ligne", quick = true,
                    screen = TutorialScreen.AUDIO, targets = listOf(TutorialTarget.NAV_AUDIO),
                    titleRes = R.string.tut_library_offline_title, bodyRes = R.string.tut_library_offline_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.LibraryMusic, R.string.nav_audio)),
                ),
                TutorialStep(
                    id = "browse", label = "Trouver un morceau vite",
                    screen = TutorialScreen.AUDIO, targets = listOf(TutorialTarget.AUDIO_SUBTABS),
                    titleRes = R.string.tut_library_browse_title, bodyRes = R.string.tut_library_browse_body,
                    icons = listOf(
                        TutorialIcon(Icons.Rounded.MusicNote, R.string.audio_tab_tracks),
                        TutorialIcon(Icons.Rounded.Album, R.string.audio_tab_albums),
                        TutorialIcon(Icons.Rounded.Person, R.string.audio_tab_artists),
                        TutorialIcon(Icons.Rounded.Category, R.string.audio_tab_genres),
                    ),
                ),
                TutorialStep(
                    id = "search", label = "Recherche et tri",
                    screen = TutorialScreen.AUDIO, targets = listOf(TutorialTarget.AUDIO_SEARCH),
                    titleRes = R.string.tut_library_search_title, bodyRes = R.string.tut_library_search_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.Search)),
                ),
                TutorialStep(
                    id = "scope", label = "Choisir où chercher",
                    screen = TutorialScreen.SETTINGS, targets = listOf(TutorialTarget.SETTINGS_LIBRARY),
                    titleRes = R.string.tut_library_scope_title, bodyRes = R.string.tut_library_scope_body,
                ),
            ),
        ),

        // ── 2. Lecture ──────────────────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "playback", label = "Lecture", revision = 1,
            titleRes = R.string.tut_playback_title, summaryRes = R.string.tut_playback_summary, icon = Icons.Rounded.PlayCircle,
            steps = listOf(
                TutorialStep(
                    id = "navigation", label = "Navigation", quick = true,
                    screen = TutorialScreen.PLAYER, targets = listOf(TutorialTarget.PLAYER_TRANSPORT),
                    titleRes = R.string.tut_playback_nav_title, bodyRes = R.string.tut_playback_nav_body,
                    icons = listOf(
                        TutorialIcon(Icons.Rounded.SkipPrevious, R.string.player_previous),
                        TutorialIcon(Icons.Rounded.Replay10, R.string.player_rewind_10),
                        TutorialIcon(Icons.Rounded.PlayArrow, R.string.player_play),
                        TutorialIcon(Icons.Rounded.Forward10, R.string.player_forward_10),
                        TutorialIcon(Icons.Rounded.SkipNext, R.string.player_next),
                    ),
                ),
                TutorialStep(
                    id = "favorite_repeat", label = "Favori et répétition",
                    screen = TutorialScreen.PLAYER, targets = listOf(TutorialTarget.PLAYER_FAVORITE, TutorialTarget.PLAYER_REPEAT),
                    titleRes = R.string.tut_playback_fav_title, bodyRes = R.string.tut_playback_fav_body,
                    icons = listOf(
                        TutorialIcon(Icons.Rounded.Favorite, R.string.player_favorite_add),
                        TutorialIcon(Icons.Rounded.Repeat, R.string.player_repeat_all),
                        TutorialIcon(Icons.Rounded.RepeatOne, R.string.player_repeat_one),
                    ),
                ),
            ),
        ),

        // ── 3. Modes d'écoute (linéaire / aléatoire / DJ) ───────────────────────────────────────────────────────
        TutorialChapter(
            id = "modes", label = "Modes d'écoute", revision = 1,
            titleRes = R.string.tut_modes_title, summaryRes = R.string.tut_modes_summary, icon = Icons.Rounded.Shuffle,
            steps = listOf(
                TutorialStep(
                    id = "three_modes", label = "Trois façons d'écouter", quick = true,
                    screen = TutorialScreen.PLAYER, targets = listOf(TutorialTarget.PLAYER_SHUFFLE),
                    titleRes = R.string.tut_modes_three_title, bodyRes = R.string.tut_modes_three_body,
                    icons = listOf(
                        TutorialIcon(Icons.Rounded.Shuffle, R.string.tut_mode_linear, accent = false),
                        TutorialIcon(Icons.Rounded.Shuffle, R.string.tut_mode_shuffle),
                        TutorialIcon(Icons.Rounded.AutoAwesome, R.string.tut_mode_dj),
                    ),
                ),
                TutorialStep(
                    id = "dj", label = "Le DJ", quick = true,
                    screen = TutorialScreen.SETTINGS, targets = listOf(TutorialTarget.SETTINGS_DJ),
                    titleRes = R.string.tut_modes_dj_title, bodyRes = R.string.tut_modes_dj_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.AutoAwesome, R.string.tut_mode_dj)),
                ),
            ),
        ),

        // ── 4. File d'attente ───────────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "queue", label = "File d'attente", revision = 1,
            titleRes = R.string.tut_queue_title, summaryRes = R.string.tut_queue_summary, icon = Icons.Rounded.QueueMusic,
            steps = listOf(
                TutorialStep(
                    id = "queue", label = "Composer la suite",
                    screen = TutorialScreen.PLAYER, targets = listOf(TutorialTarget.PLAYER_QUEUE),
                    titleRes = R.string.tut_queue_title_step, bodyRes = R.string.tut_queue_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.QueueMusic, R.string.player_queue)),
                ),
            ),
        ),

        // ── 5. Transitions et son ───────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "transitions", label = "Transitions et son", revision = 1,
            titleRes = R.string.tut_transitions_title, summaryRes = R.string.tut_transitions_summary, icon = Icons.Rounded.GraphicEq,
            steps = listOf(
                TutorialStep(
                    id = "fmix", label = "Transitions et F-Mix", quick = true,
                    screen = TutorialScreen.SETTINGS, targets = listOf(TutorialTarget.SETTINGS_TRANSITIONS),
                    titleRes = R.string.tut_transitions_fmix_title, bodyRes = R.string.tut_transitions_fmix_body,
                    icons = listOf(
                        TutorialIcon(Icons.Rounded.Block, R.string.mix_mode_off, accent = false),
                        TutorialIcon(Icons.Rounded.GraphicEq, R.string.mix_mode_classic),
                        TutorialIcon(Icons.Rounded.SwapHoriz, R.string.mix_mode_fmix),
                    ),
                ),
                TutorialStep(
                    id = "equalizer", label = "Égaliseur",
                    screen = TutorialScreen.SETTINGS, targets = listOf(TutorialTarget.SETTINGS_EQUALIZER),
                    titleRes = R.string.tut_transitions_eq_title, bodyRes = R.string.tut_transitions_eq_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.Equalizer, R.string.settings_eq_title)),
                ),
            ),
        ),

        // ── 6. Minuteur ─────────────────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "sleep", label = "Minuteur d'arrêt", revision = 1,
            titleRes = R.string.tut_sleep_title, summaryRes = R.string.tut_sleep_summary, icon = Icons.Rounded.Bedtime,
            steps = listOf(
                TutorialStep(
                    id = "sleep", label = "Une musique qui s'arrête seule",
                    screen = TutorialScreen.PLAYER, targets = listOf(TutorialTarget.PLAYER_SLEEP),
                    titleRes = R.string.tut_sleep_step_title, bodyRes = R.string.tut_sleep_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.Bedtime, R.string.sleep_timer_title)),
                ),
            ),
        ),

        // ── 7. Playlists ────────────────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "playlists", label = "Playlists", revision = 1,
            titleRes = R.string.tut_playlists_title, summaryRes = R.string.tut_playlists_summary, icon = Icons.Rounded.PlaylistPlay,
            steps = listOf(
                TutorialStep(
                    id = "create", label = "Vos propres listes", quick = true,
                    screen = TutorialScreen.PLAYLISTS, targets = listOf(TutorialTarget.PLAYLISTS_NEW),
                    titleRes = R.string.tut_playlists_create_title, bodyRes = R.string.tut_playlists_create_body,
                    icons = listOf(
                        TutorialIcon(Icons.Rounded.Add),
                        TutorialIcon(Icons.Rounded.MoreVert, R.string.player_song_actions),
                    ),
                ),
                TutorialStep(
                    id = "port", label = "Exporter et importer",
                    screen = TutorialScreen.PLAYLISTS,
                    titleRes = R.string.tut_playlists_port_title, bodyRes = R.string.tut_playlists_port_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.Share)),
                ),
            ),
        ),

        // ── 8. Gérer ses morceaux ───────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "manage", label = "Gérer ses morceaux", revision = 1,
            titleRes = R.string.tut_manage_title, summaryRes = R.string.tut_manage_summary, icon = Icons.Rounded.Checklist,
            steps = listOf(
                TutorialStep(
                    id = "actions", label = "Agir sur un ou plusieurs morceaux",
                    screen = TutorialScreen.AUDIO, targets = listOf(TutorialTarget.AUDIO_FIRST_SONG),
                    titleRes = R.string.tut_manage_actions_title, bodyRes = R.string.tut_manage_actions_body,
                    icons = listOf(
                        TutorialIcon(Icons.Rounded.MoreVert, R.string.player_song_actions),
                        TutorialIcon(Icons.Rounded.Edit, R.string.song_menu_edit_metadata),
                        TutorialIcon(Icons.Rounded.Delete, R.string.song_menu_delete),
                    ),
                ),
            ),
        ),

        // ── 9. Partage Fostiva ──────────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "share", label = "Partage Fostiva", revision = 1,
            titleRes = R.string.tut_share_title, summaryRes = R.string.tut_share_summary, icon = Icons.Rounded.Share,
            steps = listOf(
                TutorialStep(
                    id = "phone_to_phone", label = "Partager avec Fostiva", quick = true,
                    screen = TutorialScreen.PLAYER, targets = listOf(TutorialTarget.TOPBAR_SHARE),
                    titleRes = R.string.tut_share_phone_title, bodyRes = R.string.tut_share_phone_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.Share, R.string.tut_share_icon_label)),
                ),
                TutorialStep(
                    id = "web", label = "Pour tous les appareils",
                    screen = TutorialScreen.PLAYER,
                    titleRes = R.string.tut_share_web_title, bodyRes = R.string.tut_share_web_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.QrCode2)),
                ),
            ),
        ),

        // ── 10. Enceintes ───────────────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "speakers", label = "Enceintes", revision = 1,
            titleRes = R.string.tut_speakers_title, summaryRes = R.string.tut_speakers_summary, icon = Icons.Rounded.Speaker,
            steps = listOf(
                TutorialStep(
                    id = "cast", label = "Jouer sur une enceinte",
                    screen = TutorialScreen.PLAYER, targets = listOf(TutorialTarget.TOPBAR_SPEAKERS),
                    titleRes = R.string.tut_speakers_cast_title, bodyRes = R.string.tut_speakers_cast_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.Speaker, R.string.player_topbar_speakers)),
                ),
            ),
        ),

        // ── 11. Statistiques ────────────────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "stats", label = "Statistiques", revision = 1,
            titleRes = R.string.tut_stats_title, summaryRes = R.string.tut_stats_summary, icon = Icons.Rounded.BarChart,
            steps = listOf(
                TutorialStep(
                    id = "stats", label = "Votre écoute en chiffres",
                    screen = TutorialScreen.PLAYER, targets = listOf(TutorialTarget.TOPBAR_STATS),
                    titleRes = R.string.tut_stats_step_title, bodyRes = R.string.tut_stats_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.BarChart, R.string.player_topbar_stats)),
                ),
            ),
        ),

        // ── 12. Personnaliser et s'y retrouver ──────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "personalize", label = "Personnaliser et s'y retrouver", revision = 1,
            titleRes = R.string.tut_personalize_title, summaryRes = R.string.tut_personalize_summary, icon = Icons.Rounded.Palette,
            steps = listOf(
                TutorialStep(
                    id = "look", label = "Apparence",
                    screen = TutorialScreen.SETTINGS, targets = listOf(TutorialTarget.SETTINGS_APPEARANCE),
                    titleRes = R.string.tut_personalize_look_title, bodyRes = R.string.tut_personalize_look_body,
                    icons = listOf(TutorialIcon(Icons.Rounded.Palette, R.string.settings_page_appearance)),
                ),
                TutorialStep(
                    id = "map", label = "Où trouver quoi", quick = true,
                    screen = TutorialScreen.SETTINGS,
                    titleRes = R.string.tut_personalize_map_title, bodyRes = R.string.tut_personalize_map_body,
                    bodyArgs = listOf(
                        R.string.settings_section_playback, R.string.settings_section_music_ai,
                        R.string.settings_section_app, R.string.settings_section_help,
                    ),
                    // Outils externes : une seule ligne, uniquement si la fonction est compilée dans cet APK (désactivée par défaut).
                    extraRes = R.string.tut_personalize_external_extra,
                    extraArgs = listOf(R.string.settings_section_external_tools),
                    extraVisible = { ExternalTools.IS_AVAILABLE },
                ),
            ),
        ),

        // ── 13. Hors de l'application ───────────────────────────────────────────────────────────────────────────
        TutorialChapter(
            id = "outside", label = "Hors de l'application", revision = 1,
            titleRes = R.string.tut_outside_title, summaryRes = R.string.tut_outside_summary, icon = Icons.Rounded.Widgets,
            steps = listOf(
                TutorialStep(
                    id = "everywhere", label = "Commander de partout",
                    screen = TutorialScreen.NONE,
                    titleRes = R.string.tut_outside_step_title, bodyRes = R.string.tut_outside_body,
                    icons = listOf(
                        TutorialIcon(Icons.Rounded.Notifications),
                        TutorialIcon(Icons.Rounded.Widgets),
                        TutorialIcon(Icons.Rounded.DirectionsCar),
                    ),
                ),
            ),
        ),
    )

    private val byId: Map<String, TutorialChapter> = chapters.associateBy { it.id }

    fun chapter(id: String): TutorialChapter = byId.getValue(id)
    fun chapterOrNull(id: String): TutorialChapter? = byId[id]

    /** Étapes affichées pour un chapitre selon le niveau : le tour rapide ne garde que les étapes [TutorialStep.quick]. */
    fun stepsFor(chapter: TutorialChapter, level: TourLevel): List<TutorialStep> =
        if (level == TourLevel.QUICK) chapter.steps.filter { it.quick } else chapter.steps

    /** Chapitres du tour rapide (ceux qui ont au moins une étape rapide), dans l'ordre du catalogue. */
    val quickChapterIds: List<String> get() = chapters.filter { c -> c.steps.any { it.quick } }.map { it.id }

    val allChapterIds: List<String> get() = chapters.map { it.id }
}