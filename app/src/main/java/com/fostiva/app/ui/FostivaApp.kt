package com.fostiva.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import com.fostiva.app.R
import com.fostiva.app.audio.MediaServiceConnection
import com.fostiva.app.data.model.Song
import com.fostiva.app.ui.audio.AlbumDetailScreen
import com.fostiva.app.ui.audio.ArtistDetailScreen
import com.fostiva.app.ui.audio.AudioScreen
import com.fostiva.app.ui.audio.LocalMetadataEditor
import com.fostiva.app.ui.audio.LocalSongDeleter
import com.fostiva.app.ui.audio.SongDeletionHost
import com.fostiva.app.ui.background.WallpaperHost
import com.fostiva.app.ui.audio.LocalSongQueueAdder
import com.fostiva.app.ui.audio.LocalUiLog
import com.fostiva.app.ui.audio.MetadataEditHost
import com.fostiva.app.ui.audio.SongActions
import com.fostiva.app.ui.player.MiniPlayer
import com.fostiva.app.ui.player.PlayerScreen
import com.fostiva.app.ui.playlists.PlaylistDetailScreen
import com.fostiva.app.ui.playlists.PlaylistPickerSheet
import com.fostiva.app.ui.playlists.PlaylistsScreen
import com.fostiva.app.ui.settings.SettingsPage
import com.fostiva.app.ui.settings.SettingsPageHost
import com.fostiva.app.ui.settings.SettingsScreen
import com.fostiva.app.ui.tutorial.TutorialScreen
import com.fostiva.app.ui.tutorial.TutorialTarget
import com.fostiva.app.ui.tutorial.tutorialTarget
import com.fostiva.app.ui.tutorial.TutorialHost
import com.fostiva.app.ui.tutorial.TutorialNewBanner
import com.fostiva.app.ui.update.UpdateReminderBanner
import com.fostiva.app.ui.theme.ArtworkPaletteExtractor
import com.fostiva.app.share.ui.ShareHost
import com.fostiva.app.ui.playlists.PlaylistPortHost
import com.fostiva.app.ui.theme.FostivaTheme
import com.fostiva.app.ui.theme.fostiva
import com.fostiva.app.util.AudioTab
import com.fostiva.app.util.DurationFormatter
import com.fostiva.app.viewmodel.AudioViewModel
import com.fostiva.app.viewmodel.MetadataEditViewModel
import com.fostiva.app.viewmodel.PlayerViewModel
import com.fostiva.app.viewmodel.SongDeletionViewModel
import com.fostiva.app.viewmodel.ThemeViewModel
import com.fostiva.app.viewmodel.TutorialViewModel
import com.fostiva.app.viewmodel.UpdateReminderViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File

/** [label] : nom FRANÇAIS réservé aux logs ; [labelRes] : libellé affiché dans la barre du bas (traduit). */
private data class TopLevelDest(val label: String, @StringRes val labelRes: Int, val icon: ImageVector)

/** Profondeur maximale de la pile de navigation (les plus anciennes entrées sont oubliées). */
private const val MAX_NAV_DEPTH = 50

// Index des onglets = position dans [TOP_LEVEL_DESTS]. L'onglet « Parcourir » a été supprimé :
// Lecture, Listes et Prefs ont donc glissé d'un cran (2→1, 3→2, 4→3).
private const val TAB_AUDIO     = 0
private const val TAB_PLAYER    = 1
private const val TAB_PLAYLISTS = 2
private const val TAB_SETTINGS  = 3

/** Cible de tuto de chaque onglet, dans l'ordre de [TOP_LEVEL_DESTS]. */
private val NAV_TARGETS = listOf(
    TutorialTarget.NAV_AUDIO, TutorialTarget.NAV_PLAYER, TutorialTarget.NAV_PLAYLISTS, TutorialTarget.NAV_SETTINGS,
)

private val TOP_LEVEL_DESTS = listOf(
    TopLevelDest("Audio",   R.string.nav_audio,     Icons.Rounded.LibraryMusic),   // TAB_AUDIO
    TopLevelDest("Lecture", R.string.nav_player,    Icons.Rounded.PlayCircle),     // TAB_PLAYER
    TopLevelDest("Listes",  R.string.nav_playlists, Icons.Rounded.QueueMusic),     // TAB_PLAYLISTS
    TopLevelDest("Prefs",   R.string.nav_settings,  Icons.Rounded.Settings),       // TAB_SETTINGS
)

@Composable
fun FostivaApp(
    mediaConnection                : MediaServiceConnection,
    onRequestAudioPermission       : () -> Unit = {},
    onRequestNotificationPermission: () -> Unit = {},
    onRequestWifiPermission        : () -> Unit = {},
    onOpenFolderPicker             : () -> Unit = {},
    folderPickerEvents             : Flow<Uri?>  = emptyFlow(),
    /** Vrai quand l'étape « autorisations » du premier lancement est terminée : l'offre du tour peut alors s'afficher (voir TutorialHost). */
    tourOfferReady                 : Boolean = false,
) {
    val playerViewModel : PlayerViewModel = hiltViewModel()
    val audioViewModel  : AudioViewModel  = hiltViewModel()
    // NOUVEAU — édition des métadonnées (hôte global : voir MetadataEditHost, plus bas).
    val metadataViewModel: MetadataEditViewModel = hiltViewModel()
    // AJOUT — suppression de fichiers audio (hôte global : voir SongDeletionHost, plus bas).
    val deletionViewModel: SongDeletionViewModel = hiltViewModel()
    // AJOUT — bannière de rappel de mise à jour (décision prise une fois au lancement : voir UpdateReminderViewModel).
    val updateReminderViewModel: UpdateReminderViewModel = hiltViewModel()
    // AJOUT — tutoriels : offre du tour au premier lancement, parcours par-dessus l'app et bannière « nouveaux guides » (voir tutorial/).
    val tutorialViewModel: TutorialViewModel = hiltViewModel()
    // REFONTE PRÉFÉRENCES — thème choisi (Système / Clair / Sombre), appliqué à toute l'app via FostivaTheme ci-dessous.
    val themeViewModel: ThemeViewModel = hiltViewModel()
    val themeMode by themeViewModel.themeMode.collectAsState()
    // Couleurs : palette Fostiva (défaut) ou couleurs du téléphone (Préférences › Apparence › Couleurs).
    val useSystemColors by themeViewModel.useSystemColors.collectAsState()
    // AJOUT — fond d'écran personnalisé (pages Audio, Playlists, Préférences) : image + voile de lisibilité.
    val wallpaperPath by themeViewModel.wallpaperPath.collectAsState()
    val wallpaperVeil by themeViewModel.wallpaperVeil.collectAsState()
    val wallpaperBlur by themeViewModel.wallpaperBlur.collectAsState()

    val playbackState    by playerViewModel.playbackState.collectAsState()
    val currentSong      by playerViewModel.currentSong.collectAsState()
    val isPlaying        by playerViewModel.isPlaying.collectAsState()
    val progressFraction = playbackState.progress

    // ════════════════════════════════════════════════════════════════════
    // NOUVEAU — PILE DE NAVIGATION UNIFIÉE (fix bouton retour, prise 2)
    // ════════════════════════════════════════════════════════════════════
    // PROBLÈME DE LA PRÉCÉDENTE TENTATIVE : `audioNavStack` (pile) et
    // `selectedTab` (simple valeur) étaient deux mécanismes SÉPARÉS. Un
    // changement d'onglet (`navigateToTab`) réinitialisait la pile Audio
    // sans jamais enregistrer "on était sur l'onglet Audio, sur l'artiste
    // X" nulle part. Donc : Audio → Artiste X → Prefs → retour ne pouvait
    // pas savoir qu'il fallait revenir à l'artiste X, puisque cette info
    // avait déjà été effacée au moment du changement d'onglet.
    //
    // FIX : une seule pile [navStack] qui enregistre TOUT — les
    // changements d'onglet ET la navigation Artiste/Album/Playlist — dans
    // l'ORDRE RÉEL où l'utilisateur les a faits. `selectedTab` n'est plus
    // une variable indépendante : il est DÉRIVÉ du sommet de la pile, donc
    // il ne peut plus jamais se désynchroniser de l'écran réellement
    // affiché. Un seul BackHandler dépile, quel que soit l'endroit d'où
    // on revient.
    val navStackSaver = remember {
        Saver<List<NavEntry>, ArrayList<NavEntry>>(
            save    = { ArrayList(it) },
            restore = { it.toList() },
        )
    }
    var navStack by rememberSaveable(stateSaver = navStackSaver) {
        mutableStateOf(listOf<NavEntry>(NavEntry.TabRoot(0)))
    }
    val currentEntry = navStack.last()
    val selectedTab: Int = when (currentEntry) {
        is NavEntry.TabRoot                    -> currentEntry.tab
        is NavEntry.Artist, is NavEntry.Album  -> TAB_AUDIO      // sous-écrans de l'onglet Audio
        is NavEntry.PlaylistDetail             -> TAB_PLAYLISTS  // sous-écran de l'onglet Listes
        is NavEntry.SettingsSubPage            -> TAB_SETTINGS   // sous-page de l'onglet Préférences
    }

    // ── Journal : chaque aller / retour est écrit dans le fichier de logs commun, avec la pile
    // complète, pour reconstituer le parcours de l'utilisateur en lisant uniquement le .txt.
    fun stackLabel(stack: List<NavEntry>) = stack.joinToString(" › ") { it.label() }

    fun pushNav(entry: NavEntry) {
        val from = navStack.last()
        // Plafond : changer de sous-page cent fois ne doit pas obliger à appuyer cent fois sur retour.
        navStack = (navStack + entry).takeLast(MAX_NAV_DEPTH)
        audioViewModel.logUi("Navigation", "→ ${entry.label()} (depuis ${from.label()}) — pile : ${stackLabel(navStack)}")
    }
    // Les instantanés de position (défilement, genres dépliés) des entrées qui ne sont plus dans la pile sont purgés.
    LaunchedEffect(navStack) { audioViewModel.uiMemory.retainSnapshots(navStack.map { it.uid }.toSet()) }

    val tutorialSession by tutorialViewModel.session.collectAsState()
    val tutorialActive = tutorialSession != null
    // Le tuto ouvre les vraies pages : on retient où l'utilisateur était et on l'y ramène à la fin (ou à la pause) du tuto.
    var stackBeforeTutorial by remember { mutableStateOf<List<NavEntry>?>(null) }
    LaunchedEffect(tutorialActive) {
        if (tutorialActive) {
            stackBeforeTutorial = navStack
            audioViewModel.logUi("Tutoriel", "tuto démarré — page d'origine mémorisée : ${stackLabel(navStack)}")
        } else {
            stackBeforeTutorial?.let {
                navStack = it
                audioViewModel.logUi("Tutoriel", "tuto terminé / en pause — retour à la page d'origine : ${stackLabel(it)}")
            }
            stackBeforeTutorial = null
        }
    }

    fun popNav() {
        if (navStack.size > 1) {
            val from = navStack.last()
            navStack = navStack.dropLast(1)
            audioViewModel.logUi("Navigation", "← retour : ${from.label()} → ${navStack.last().label()} — pile : ${stackLabel(navStack)}")
        }
    }

    /** Dernière sous-page Audio visitée (lue dans la pile) : celle qu'on retrouve en revenant sur l'onglet Audio. */
    val lastAudioSub: Int = navStack.asReversed()
        .firstNotNullOfOrNull { e -> (e as? NavEntry.TabRoot)?.takeIf { it.tab == TAB_AUDIO }?.sub } ?: 0

    /**
     * Appui sur une icône de la barre de navigation : va TOUJOURS à la
     * racine de l'onglet visé (comportement standard des barres de
     * navigation — comme rouvrir l'onglet "Accueil" d'Instagram revient en
     * haut du fil, pas là où on l'avait laissé). L'historique fin
     * (Artiste/Album/Playlist/sous-pages Audio) reste consultable via le bouton
     * retour système, qui lui dépile [navStack] pas à pas.
     *
     * NOUVEAU : pour l'onglet Audio, « la racine » est la dernière sous-page visitée.
     */
    fun navigateToTab(tab: Int) {
        val cur = navStack.last()
        // Déjà sur la racine de cet onglet (n'importe quelle sous-page Audio comprise) : rien à faire.
        if (cur is NavEntry.TabRoot && cur.tab == tab) return
        // L'onglet Audio se rouvre sur la dernière sous-page visitée (Pistes / Artistes / Albums / Genres).
        pushNav(NavEntry.TabRoot(tab, sub = if (tab == TAB_AUDIO) lastAudioSub else 0))
    }

    /**
     * Changement de sous-page de l'onglet Audio : POUSSÉ sur la pile, donc « retour » revient à la
     * sous-page précédente (puis, au bout, à l'écran d'avant l'onglet Audio).
     */
    fun selectAudioSub(sub: Int) {
        val cur = navStack.last()
        if (cur is NavEntry.TabRoot && cur.tab == TAB_AUDIO && cur.sub != sub) pushNav(NavEntry.TabRoot(0, sub))
    }

    // Dialog infos chanson
    var songInfoDialogSong by rememberSaveable { mutableStateOf<Song?>(null) }

    // Playlist picker global (utilisé depuis n'importe quel onglet).
    // NOUVEAU : liste de chansons (une ou plusieurs — actions généralisées). `remember` et non
    // `rememberSaveable` : Song n'est ni Parcelable ni Serializable, la sauvegarde d'état aurait planté.
    var playlistPickerSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    val playlistPickerState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val context = LocalContext.current

    /** URI partageable d'une chanson : fichier via FileProvider si lisible, sinon URI MediaStore. */
    fun shareUriFor(song: Song): Uri = try {
        val file = File(song.filePath)
        if (file.exists() && file.canRead()) {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } else {
            Uri.parse(song.mediaStoreUri)
        }
    } catch (_: Exception) { Uri.parse(song.mediaStoreUri) }

    fun mimeFor(song: Song): String = when (song.format.lowercase()) {
        "mp3"  -> "audio/mpeg"; "flac" -> "audio/flac"
        "aac", "m4a" -> "audio/mp4"; "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"; "wav" -> "audio/wav"
        "wma"  -> "audio/x-ms-wma"; else -> "audio/*"
    }

    /**
     * Partage Android "normal" d'UNE ou PLUSIEURS chansons (ACTION_SEND / ACTION_SEND_MULTIPLE).
     * (Le partage via Fostiva passe, lui, par ShareOverlayController, qui gère déjà les listes.)
     */
    fun shareSongs(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (songs.size == 1) {
            val song = songs[0]
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeFor(song)
                putExtra(Intent.EXTRA_STREAM, shareUriFor(song))
                putExtra(Intent.EXTRA_SUBJECT, song.title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            audioViewModel.logUi("Partage", "ACTION_SEND d'une chanson : '${song.displayTitle.take(40)}'(${song.id}) format=${song.format}")
            context.startActivity(Intent.createChooser(intent, context.getString(R.string.share_scope_title_songs, song.title)))
        } else {
            val uris = ArrayList(songs.map { shareUriFor(it) })
            val mimes = songs.map { mimeFor(it) }.distinct()
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mimes.singleOrNull() ?: "audio/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            audioViewModel.logUi("Partage", "ACTION_SEND_MULTIPLE de ${songs.size} chansons (type=${intent.type}, ids=${songs.take(15).joinToString(",") { it.id.toString() }})")
            context.startActivity(Intent.createChooser(intent, context.getString(R.string.share_chooser_tracks, songs.size)))
        }
    }

    fun shareSong(song: Song) = shareSongs(listOf(song))

    fun showSongInfo(song: Song) { songInfoDialogSong = song }
    fun showPlaylistPicker(songs: List<Song>) {
        audioViewModel.logUi("Playlist", "ouverture du sélecteur de playlist pour ${songs.size} chanson(s)")
        playlistPickerSongs = songs
    }

    // NOUVEAU — UN SEUL jeu d'actions (file / playlist / favoris / partage) pour 1..n chansons,
    // partagé par tous les écrans de l'onglet Audio. `remember` : instance stable, pour que les
    // listes ne soient pas recomposées à chaque tick de progression de la lecture.
    val songActions = remember(audioViewModel) {
        SongActions(
            onAddToQueue    = { audioViewModel.addToQueue(it) },
            onAddToPlaylist = { showPlaylistPicker(it) },
            onSetFavourite  = { list, fav -> audioViewModel.setFavourites(list, fav) },
            onShare         = { shareSongs(it) },
        )
    }

    // Journal UI (fichier de logs commun) mis à disposition de tous les composables de l'app.
    val queueAdder: (com.fostiva.app.data.model.Song) -> Unit = remember(audioViewModel) { { song -> audioViewModel.addToQueue(song) } }
    val uiLog = remember(audioViewModel) { { tag: String, msg: String -> audioViewModel.logUi(tag, msg) } }

    // NOUVEAU — « Modifier les métadonnées » : fourni à tous les menus ⋮ (piste, sélection, page Lecture).
    val openMetadataEditor = remember(metadataViewModel) { { songs: List<Song> -> metadataViewModel.open(songs) } }

    // AJOUT — « Supprimer de mon téléphone » : fourni à tous les menus ⋮ (piste, sélection, artiste, album…).
    val openSongDeleter = remember(deletionViewModel) { { songs: List<Song> -> deletionViewModel.request(songs) } }

    // NOUVEAU — un seul BackHandler pour toute l'application : dépile
    // [navStack] quel que soit l'écran affiché (Artiste, Album, Playlist,
    // ou un simple changement d'onglet). Se désactive tout seul une fois
    // revenu au tout premier écran (`navStack.size == 1`), laissant alors
    // le système fermer l'app normalement — comportement attendu.
    BackHandler(enabled = navStack.size > 1) { popNav() }

    FostivaTheme(themeMode = themeMode, useSystemColors = useSystemColors) {
        // AJOUT — fond d'écran personnalisé sous toute l'app (sans image : strictement le comportement d'avant).
        WallpaperHost(path = wallpaperPath, veilAlpha = wallpaperVeil, blur = wallpaperBlur) {
            CompositionLocalProvider(
                LocalUiLog provides uiLog,
                // Glissé vers la droite sur une chanson → « Ajouter à la file de lecture » (voir SongListItem).
                // Retiré sur l'onglet Lecture : la file de lecture elle-même ne doit pas réagir à ce glissé.
                LocalSongQueueAdder provides (if (selectedTab == TAB_PLAYER) null else queueAdder),
                LocalMetadataEditor provides openMetadataEditor,
                LocalSongDeleter provides openSongDeleter,
            ) {
                // Sur l'onglet Lecture, le mini-lecteur n'est PAS composé (ni animation de sortie, ni hauteur
                // résiduelle) : sinon PlayerScreen s'affichait avec la barre encore comptée dans la mise en page
                // puis se réarrangeait ~300 ms plus tard quand elle disparaissait.
                val miniPlayerAllowed = selectedTab != TAB_PLAYER
                LaunchedEffect(miniPlayerAllowed) {
                    audioViewModel.logUi("Layout", "mini-lecteur " +
                            if (miniPlayerAllowed) "autorisé (onglet ≠ Lecture)" else "retiré sans animation (onglet Lecture) → hauteur de la zone de contenu stable")
                }
                Scaffold(
                    bottomBar = {
                        Column {
                            if (miniPlayerAllowed) {
                                MiniPlayer(
                                    currentSong      = currentSong,
                                    visible          = currentSong != null,
                                    isPlaying        = isPlaying,
                                    progressFraction = progressFraction,
                                    palette          = ArtworkPaletteExtractor.DefaultPalette,
                                    onBarClick       = { navigateToTab(TAB_PLAYER) },
                                    onPlayPause      = { playerViewModel.togglePlayPause() },
                                    onNext           = { playerViewModel.next() },
                                    onPrevious       = { playerViewModel.previous() },
                                )
                            }
                            NavigationBar {
                                TOP_LEVEL_DESTS.forEachIndexed { index, dest ->
                                    // Chaque onglet a SON accent quand il est actif (une seule teinte visible à la fois) :
                                    // Audio = rouge de la marque (énergie) · Lecture = framboise · Listes = abricot ·
                                    // Préférences = turquoise (calme). Voir Color.kt pour l'harmonie.
                                    val scheme = MaterialTheme.colorScheme
                                    val extra  = MaterialTheme.fostiva
                                    val tabIndicator: Color; val tabIcon: Color; val tabText: Color
                                    when (index) {
                                        TAB_PLAYER    -> { tabIndicator = extra.accentSecondaryContainer; tabIcon = extra.onAccentSecondaryContainer; tabText = extra.accentSecondary }
                                        TAB_PLAYLISTS -> { tabIndicator = extra.accentTertiaryContainer;  tabIcon = extra.onAccentTertiaryContainer;  tabText = extra.accentTertiary }
                                        TAB_SETTINGS  -> { tabIndicator = extra.accentCalmContainer;      tabIcon = extra.onAccentCalmContainer;      tabText = extra.accentCalm }
                                        else          -> { tabIndicator = scheme.secondaryContainer;      tabIcon = scheme.onSecondaryContainer;      tabText = scheme.primary }
                                    }
                                    NavigationBarItem(
                                        colors = NavigationBarItemDefaults.colors(
                                            indicatorColor      = tabIndicator,
                                            selectedIconColor   = tabIcon,
                                            selectedTextColor   = tabText,
                                            unselectedIconColor = scheme.onSurfaceVariant,
                                            unselectedTextColor = scheme.onSurfaceVariant,
                                        ),
                                        // AJOUT (tutoriels) : chaque onglet est une cible possible (NAV_AUDIO, NAV_PLAYER, NAV_PLAYLISTS, NAV_SETTINGS).
                                        modifier = Modifier.tutorialTarget(NAV_TARGETS[index]),
                                        selected = selectedTab == index,
                                        onClick  = { navigateToTab(index) },
                                        icon     = { Icon(dest.icon, contentDescription = stringResource(dest.labelRes)) },
                                        label    = { Text(stringResource(dest.labelRes)) },
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    // CORRECTIF « bande vide au-dessus du mini-lecteur » : les écrans Préférences, Listes et
                    // Détail playlist contiennent chacun leur PROPRE Scaffold, qui rajoutait les marges système
                    // (barre d'état en haut, barre de navigation en bas) EN PLUS de [innerPadding] → ~110 px de vide
                    // en bas (le mot « Bibliothèque » coupé) et un grand vide en haut. consumeWindowInsets déclare
                    // ces marges comme déjà appliquées : les Scaffolds imbriqués n'ajoutent plus rien.
                    //
                    // CORRECTIF « fond perso visible au-dessus de la pochette floutée » (page Lecture) : innerPadding
                    // contient aussi la hauteur de la barre d'état ; en l'appliquant à la page Lecture, son fond (pochette
                    // floutée, scène, noir) commençait SOUS la barre d'état et laissait voir le fond d'écran personnalisé
                    // au-dessus. La page Lecture ne reçoit donc plus la marge du haut : son fond monte jusqu'en haut de
                    // l'écran, et elle reçoit cette hauteur en paramètre ([topInset]) pour que son contenu ne bouge pas.
                    val layoutDirection = LocalLayoutDirection.current
                    val contentPadding = if (selectedTab == TAB_PLAYER) PaddingValues(
                        start  = innerPadding.calculateStartPadding(layoutDirection),
                        end    = innerPadding.calculateEndPadding(layoutDirection),
                        bottom = innerPadding.calculateBottomPadding(),
                    ) else innerPadding
                    val playerTopInset = innerPadding.calculateTopPadding()
                    LaunchedEffect(selectedTab, playerTopInset) {
                        if (selectedTab == TAB_PLAYER) audioViewModel.logUi("Layout",
                            "page Lecture plein écran : fond étendu sous la barre d'état (marge haute ${playerTopInset.value.toInt()} dp reportée sur le contenu)")
                    }
                    Box(modifier = Modifier.fillMaxSize().padding(contentPadding).consumeWindowInsets(innerPadding)) {
                        when (selectedTab) {

                            // ── Audio ─────────────────────────────────────────────────
                            TAB_AUDIO -> when (val nav = currentEntry) {
                                is NavEntry.Artist -> ArtistDetailScreen(
                                    artistName        = nav.artistName,
                                    onPlaySong        = { s, q, _ -> audioViewModel.playSong(s, q); navigateToTab(TAB_PLAYER) },
                                    onNavigateToAlbum = { a, b, c -> pushNav(NavEntry.Album(a, b, c)) },
                                    actions           = songActions,
                                    onShowInfo        = { showSongInfo(it) },
                                )
                                is NavEntry.Album -> AlbumDetailScreen(
                                    albumName       = nav.albumName,
                                    artistName      = nav.artistName,
                                    artworkPath     = nav.artworkPath,
                                    onPlaySong      = { s, q, _ -> audioViewModel.playSong(s, q); navigateToTab(TAB_PLAYER) },
                                    onGoToArtist    = { pushNav(NavEntry.Artist(it.artist)) },
                                    actions         = songActions,
                                    onShowInfo      = { showSongInfo(it) },
                                )
                                // AJOUT — bannière de rappel de mise à jour (hors ligne, sans croix) : carte en haut de la page Audio,
                                // visible seulement quand le décompte de 20 jours est écoulé (voir UpdateReminder). Elle pousse la
                                // liste vers le bas au lieu de la recouvrir ; invisible = aucun espace pris.
                                else -> Column(Modifier.fillMaxSize()) {
                                    UpdateReminderBanner(viewModel = updateReminderViewModel)
                                    // AJOUT — bannière « nouveaux guides » (nouveau tuto jamais vu) : sous la mise à jour, invisible sinon.
                                    TutorialNewBanner(viewModel = tutorialViewModel)
                                    AudioScreen( // NavEntry.TabRoot(0, sub) — racine de l'onglet + sous-page
                                        subTab             = (nav as? NavEntry.TabRoot)?.sub ?: 0,
                                        onSubTabChange     = { selectAudioSub(it) },
                                        entryId            = nav.uid,
                                        onNavigateToPlayer = { navigateToTab(TAB_PLAYER) },
                                        onNavigateToArtist = { pushNav(NavEntry.Artist(it)) },
                                        onNavigateToAlbum  = { a, b, c -> pushNav(NavEntry.Album(a, b, c)) },
                                        actions            = songActions,
                                        onShowInfo         = { showSongInfo(it) },
                                        modifier           = Modifier.weight(1f),
                                    )
                                }
                            }

                            // ── Lecture ───────────────────────────────────────────────
                            TAB_PLAYER -> PlayerScreen(
                                actions      = songActions,
                                topInset     = playerTopInset,
                                onGoToArtist = { pushNav(NavEntry.Artist(it.artist)) },
                                onGoToAlbum  = { pushNav(NavEntry.Album(it.album, it.artist, it.artworkPath)) },
                                onShowInfo   = { showSongInfo(it) },
                                // Note « outils externes requis » (bouton de téléchargement) → Préférences › Outils externes.
                                onOpenSettingsPage = { pushNav(NavEntry.SettingsSubPage(it)) },
                            )

                            // ── Playlists ─────────────────────────────────────────────
                            TAB_PLAYLISTS -> {
                                val playlistEntry = currentEntry as? NavEntry.PlaylistDetail
                                if (playlistEntry != null) {
                                    // Vue détail playlist
                                    PlaylistDetailScreen(
                                        playlistId   = playlistEntry.playlistId,
                                        playlistName = playlistEntry.playlistName,
                                        onBack       = { popNav() },
                                        actions      = songActions,
                                        onShowInfo   = { showSongInfo(it) },
                                        onGoToArtist = { pushNav(NavEntry.Artist(it.artist)) },
                                        onGoToAlbum  = { pushNav(NavEntry.Album(it.album, it.artist, it.artworkPath)) },
                                    )
                                } else {
                                    PlaylistsScreen(
                                        onOpenPlaylist = { id, name -> pushNav(NavEntry.PlaylistDetail(id, name)) }
                                    )
                                }
                            }

                            // ── Paramètres ────────────────────────────────────────────
                            // ── Préférences : page principale, ou une de ses sous-pages (pile de navigation commune) ──
                            TAB_SETTINGS -> when (val nav = currentEntry) {
                                is NavEntry.SettingsSubPage -> SettingsPageHost(
                                    page                            = nav.page,
                                    onBack                          = { popNav() },
                                    onRequestAudioPermission        = onRequestAudioPermission,
                                    onRequestNotificationPermission = onRequestNotificationPermission,
                                    onRequestWifiPermission         = onRequestWifiPermission,
                                    onOpenFolderPicker              = onOpenFolderPicker,
                                    folderPickerEvents              = folderPickerEvents,
                                )
                                else -> SettingsScreen(
                                    onOpenPage = { pushNav(NavEntry.SettingsSubPage(it)) },
                                )
                            }
                        }
                    }
                }

                // ── Partage de musique entre deux téléphones (overlay plein écran, dans le thème de l'app) ──
                ShareHost()

                // ── Portabilité des playlists : confirmation d'import externe, progression et rapport (par-dessus tout onglet) ──
                PlaylistPortHost(
                    onGoToPlaylists = { navigateToTab(TAB_PLAYLISTS) },
                    onOpenPlaylist  = { id, name -> pushNav(NavEntry.PlaylistDetail(id, name)) },
                )

                // ── Modification des métadonnées : éditeur, autorisation système, progression (par-dessus tout onglet) ──
                MetadataEditHost(viewModel = metadataViewModel)

                // ── AJOUT — Suppression de fichiers audio : confirmation, autorisation système, progression (par-dessus tout onglet) ──
                SongDeletionHost(viewModel = deletionViewModel)

                // ── AJOUT — Tutoriels : offre du tour (premier lancement) et parcours guidé (par-dessus tout onglet) ──
                TutorialHost(
                    viewModel = tutorialViewModel,
                    tourOfferReady = tourOfferReady,
                    // Ouvre la vraie page demandée par l'étape (Audio › Pistes, Lecture, Listes, Préférences).
                    onNavigate = { screen ->
                        val cur = navStack.last()
                        audioViewModel.logUi("Tutoriel", "étape → page demandée : $screen (page actuelle : ${cur.label()})")
                        when (screen) {
                            TutorialScreen.AUDIO -> if (!(cur is NavEntry.TabRoot && cur.tab == TAB_AUDIO && cur.sub == 0)) pushNav(NavEntry.TabRoot(TAB_AUDIO, 0))
                            TutorialScreen.PLAYER -> navigateToTab(TAB_PLAYER)
                            TutorialScreen.PLAYLISTS -> navigateToTab(TAB_PLAYLISTS)
                            TutorialScreen.SETTINGS -> navigateToTab(TAB_SETTINGS)
                            TutorialScreen.NONE -> Unit
                        }
                    },
                )
            }
        }
    }

    // ── Dialog infos chanson ──────────────────────────────────────────────────
    songInfoDialogSong?.let { song ->
        SongInfoDialog(song = song, onDismiss = { songInfoDialogSong = null })
    }

    // ── Playlist picker global ────────────────────────────────────────────────
    if (playlistPickerSongs.isNotEmpty()) {
        PlaylistPickerSheet(
            songs      = playlistPickerSongs,
            sheetState = playlistPickerState,
            onDismiss  = { playlistPickerSongs = emptyList() },
        )
    }
}

// ─── Dialog métadonnées ───────────────────────────────────────────────────────

@Composable
private fun SongInfoDialog(song: Song, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
        title = { Text(song.displayTitle, style = MaterialTheme.typography.titleLarge, maxLines = 2) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                InfoRow(stringResource(R.string.song_info_title),         song.title.ifBlank { "—" })
                InfoRow(stringResource(R.string.song_info_artist),       song.artist.ifBlank { "—" })
                if (song.albumArtist.isNotBlank()) InfoRow(stringResource(R.string.song_info_album_artist), song.albumArtist)
                InfoRow(stringResource(R.string.song_info_album),         song.album.ifBlank { "—" })
                if (song.genre.isNotBlank()) InfoRow(stringResource(R.string.song_info_genre), song.genre)
                if (song.year > 0) InfoRow(stringResource(R.string.song_info_year), song.year.toString())
                Divider(modifier = Modifier.padding(vertical = 6.dp))
                InfoRow(stringResource(R.string.song_info_duration),         DurationFormatter.format(song.durationMs))
                if (song.format.isNotBlank()) InfoRow(stringResource(R.string.song_info_format), song.format.uppercase())
                if (song.bitrate > 0) InfoRow(stringResource(R.string.song_info_bitrate), stringResource(R.string.song_info_bitrate_value, song.bitrate))
                if (song.sampleRate > 0) InfoRow(stringResource(R.string.song_info_sample_rate), stringResource(R.string.song_info_sample_rate_value, song.sampleRate))
                if (song.fileSizeBytes > 0) InfoRow(stringResource(R.string.song_info_size), formatSize(song.fileSizeBytes))
                Divider(modifier = Modifier.padding(vertical = 6.dp))
                InfoRow(stringResource(R.string.song_info_path),        song.filePath.ifBlank { "—" })
                InfoRow(stringResource(R.string.song_info_favorite),        stringResource(if (song.isFavorite) R.string.value_yes else R.string.value_no))
                InfoRow("ID",            song.id.toString())
            }
        }
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun formatSize(bytes: Long): String = when {
    bytes >= 1_048_576L -> stringResource(R.string.size_megabytes, bytes / 1_048_576.0)
    bytes >= 1_024L     -> stringResource(R.string.size_kilobytes, bytes / 1_024.0)
    else                -> stringResource(R.string.size_bytes, bytes)
}

// ─── Navigation state ─────────────────────────────────────────────────────────

/**
 * Une seule pile pour toute l'application (voir la déclaration de [FostivaApp]
 * pour le détail du fonctionnement). [TabRoot] représente la racine d'un
 * onglet de la barre de navigation (Audio/Lecture/Listes/Prefs) ;
 * [Artist]/[Album] sont des sous-écrans de l'onglet Audio ; [PlaylistDetail]
 * est un sous-écran de l'onglet Listes.
 */
private sealed class NavEntry : java.io.Serializable {
    /** [sub] : sous-page de l'onglet Audio (0 Pistes · 1 Artistes · 2 Albums · 3 Genres) ; ignoré pour les autres onglets. */
    data class TabRoot(val tab: Int, val sub: Int = 0, override val uid: Long = nextNavUid()) : NavEntry()
    data class Artist(val artistName: String, override val uid: Long = nextNavUid()) : NavEntry()
    data class Album(val albumName: String, val artistName: String, val artworkPath: String?, override val uid: Long = nextNavUid()) : NavEntry()
    data class PlaylistDetail(val playlistId: Long, val playlistName: String, override val uid: Long = nextNavUid()) : NavEntry()
    /** Sous-page de l'onglet Préférences (Bibliothèque, DJ IA, Apparence, Autorisations…) — voir [SettingsPage]. */
    data class SettingsSubPage(val page: SettingsPage, override val uid: Long = nextNavUid()) : NavEntry()

    /**
     * Identifiant UNIQUE de cette entrée de pile (même après rotation / recréation du processus : il est sérialisé avec la pile).
     * Deux entrées identiques en apparence (ex. deux fois « Audio/Genres ») ont donc deux identifiants distincts : c'est la clé
     * des instantanés de position (voir AudioUiMemory) — retour par le bouton = position exacte de CETTE entrée.
     */
    abstract val uid: Long
}

/** Compteur d'identifiants d'entrées de pile : démarre sur l'horloge, donc toujours supérieur aux identifiants d'une session précédente restaurée. */
private val navUidCounter = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis() * 1000L)
private fun nextNavUid(): Long = navUidCounter.incrementAndGet()

/** Libellé lisible d'une entrée de pile, pour le journal. */
private fun NavEntry.label(): String = when (this) {
    is NavEntry.TabRoot -> {
        val name = TOP_LEVEL_DESTS.getOrNull(tab)?.label ?: "onglet $tab"
        if (tab == TAB_AUDIO) "$name/${AudioTab.LABELS.getOrElse(sub) { sub.toString() }}" else name
    }
    is NavEntry.Artist -> "Artiste « ${artistName.ifBlank { "inconnu" }} »"
    is NavEntry.Album -> "Album « $albumName » ($artistName)"
    is NavEntry.PlaylistDetail -> "Playlist « $playlistName »"
    is NavEntry.SettingsSubPage -> "Préférences › ${page.title}"
}