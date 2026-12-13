package com.fostiva.app.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.media3.common.util.UnstableApi
import com.fostiva.app.MainActivity
import com.fostiva.app.R
import com.fostiva.app.audio.FostivaMediaService
import com.fostiva.app.data.model.PlaybackState
import com.fostiva.app.data.model.BackgroundMode
import com.fostiva.app.i18n.LocaleManager
import com.fostiva.app.ui.background.ScenePalettes
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

/**
 * Fostiva — Widget écran d'accueil
 *
 * ════════════════════════════════════════════════════════════════════
 * HISTORIQUE (corrections conservées)
 * ════════════════════════════════════════════════════════════════════
 *  • Le widget « mort » venait du broadcast qui n'atteignait jamais le receiver (voir
 *    FostivaWidgetReceiver). • Clic sur la zone titre/artiste → ouvre MainActivity. • Coins arrondis
 *    ([cornerRadius] + [appWidgetBackground]). • Favori : la base de données est la source de vérité ;
 *    le tap est traité par [WidgetActionCallback] sans réveiller le service (FavoritesPlaylistManager
 *    .syncFavorite — même chemin que le cœur de la page de lecture). • Seek : tap sur la barre →
 *    commande ACTION_SEEK vers FostivaMediaService.
 *
 * ════════════════════════════════════════════════════════════════════
 * CETTE VERSION
 * ════════════════════════════════════════════════════════════════════
 *
 * 1. FIABILITÉ (« Impossible de charger le widget », widget qui ne s'initialise pas) — 3 causes :
 *    a) layout initial / aperçu XML contenant des attributs de thème (?attr/…) : voir
 *       widget_fostiva_small.xml (réécrit, sans thème) ;
 *    b) bitmap de pochette décodé à PLEINE résolution puis envoyé au launcher (dépassement de la limite
 *       des RemoteViews, avec en plus 2 copies en mode Responsive) : voir [WidgetBitmaps] (tout est
 *       réduit et mis en cache) ;
 *    c) seuil du grand format à 130 dp alors qu'une cellule 4×2 standard fait ~110 dp (70 dp × 2 − 30 dp) :
 *       le grand format n'apparaissait jamais sur la plupart des téléphones. Passage de
 *       SizeMode.Responsive(250×60, 250×130) à [SizeMode.Exact] avec seuil [LARGE_MIN_HEIGHT] = 100 dp,
 *       et mise en page du grand widget CALCULÉE à partir de la hauteur réelle.
 *    + filet de sécurité : si la composition échoue, [onCompositionError] trace l'exception dans le log
 *      et affiche le layout de secours sans thème (widget_fostiva_small.xml) au lieu d'un écran d'erreur.
 *
 * 2. PETIT WIDGET : (historique — mise en page remplacée, voir « ÉVOLUTION » plus bas). Le décodage de la
 *    pochette reste réduit (voir 1.b).
 *
 * 3. GRAND WIDGET — nouvelle mise en page (de haut en bas) :
 *    • coin haut gauche : logo Fostiva complet (blanc, SANS pastille rouge, réduit à [LOGO_SCALE] de l'ancienne taille),
 *      tant qu'aucune chanson n'est lue (ou si la chanson n'a pas de pochette) ; si une chanson a une
 *      pochette, le logo est remplacé par la pochette (coins arrondis) et seules les lettres Fostiva
 *      ([R.drawable.ic_fostiva_wordmark]) sont affichées AU-DESSUS ;
 *    • à droite du logo / de la pochette : titre (gras) puis « artiste • album » en plus petit ;
 *    • coin haut droit : cœur favori, plus petit qu'avant (20 dp au lieu de 28 dp) et rouge doux
 *      identique à la pastille du logo (le rouge d'avant, BrandPrimary, était trop agressif) ;
 *    • au-dessus de la barre : ⏮ ⏸/▶ ⏭ répartis à parts égales sur toute la largeur (chaque tiers est
 *      une zone de tap) ;
 *    • en bas : barre de progression arrondie, dessinée au pixel (~600 positions, voir
 *      [WidgetBitmaps.progressBar]) au lieu de 12 gros segments ; les taps sur la barre restent gérés par
 *      [SEEK_ZONES] zones transparentes superposées (une barre de 48 vues dépassait les limites de
 *      RemoteViews — ici : 1 image + 16 zones vides).
 *    Fond : inchangé (pochette en plein cadre sous un voile, sinon fond neutre) ; le voile est un peu plus
 *    sombre que sur le petit widget car le texte n'a plus de plaque derrière lui.
 *
 * 4. LOGS : catégorie WIDGET du fichier commun (voir [WidgetLog]) — démarrage de la composition, format
 *    retenu + taille réelle, présence des bitmaps, actions (tap boutons / favori / seek), erreurs.
 *
 * ════════════════════════════════════════════════════════════════════
 * ÉVOLUTION — PETIT WIDGET CALQUÉ SUR LE GRAND + LETTRES Fostiva DU GRAND AGRANDIES
 * ════════════════════════════════════════════════════════════════════
 * 1. PETIT WIDGET (hauteur < [LARGE_MIN_HEIGHT]) : même esthétique que le grand, sur une seule ligne :
 *    • avec pochette : lettres Fostiva ([R.drawable.ic_fostiva_wordmark]) AU-DESSUS, hors de toute plaque, puis la pochette
 *      (coins arrondis) avec titre (gras) et artiste à sa DROITE — plus de plaque grise ni de texte « Fostiva » ;
 *    • sans pochette (ou aucune lecture) : logo Fostiva blanc complet ([R.drawable.ic_fostiva_logo], sans pastille) à gauche du texte ;
 *    • boutons ⏮ ⏸/▶ ⏭ : les MÊMES icônes que le grand (ic_widget_prev / play / pause / next), à la place des
 *      icônes système android.R.drawable.ic_media_* ;
 *    • fond : voile aussi foncé que celui du grand (le texte n'a plus de plaque), repli sur widget_surface ;
 *    • cotes déduites de la hauteur RÉELLE ([SmallMetrics]) ; pas de cœur ni de barre de progression (hauteur insuffisante).
 * 2. GRAND WIDGET : lettres Fostiva agrandies d'environ 20 % ([WORDMARK_FRACTION] 0,15 → 0,19, bornes 7–14 dp → 9–17 dp) ;
 *    la pochette perd au plus 3 dp pour leur laisser la place.
 *    RETOUCHE DU WORDMARK : le nouveau dessin ic_fostiva_wordmark.xml remplit maintenant TOUT son cadre en hauteur (avant, les
 *    lettres n'en occupaient que la moitié) : à la même taille d'affichage, les lettres étaient presque deux fois plus hautes
 *    et paraissaient beaucoup trop grandes. La taille d'AFFICHAGE du grand widget est donc réduite d'environ 25 %
 *    ([WORDMARK_FRACTION] 0,19 → 0,14, bornes 9–17 dp → 7–13 dp) ; les lettres restent un peu plus hautes qu'avant la retouche
 *    et la pochette récupère la place libérée. Le petit widget n'est pas modifié.
 * 3. LOGS : le format PETIT journalise désormais sa taille réelle, son affichage (pochette/logo) et son fond, comme le GRAND.
 */
class FostivaWidgetContent : GlanceAppWidget(errorUiLayout = R.layout.widget_fostiva_small) {

    override val sizeMode: SizeMode = SizeMode.Exact
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetLog.iOnChange(context, "Glance", "$id", "provideGlance démarré (id=$id) — sdk=${Build.VERSION.SDK_INT} fabricant=${Build.MANUFACTURER} modèle=${Build.MODEL}")
        // AJOUT (fonds) : mode de fond + fond perso lus UNE fois par dessin (le widget est redessiné quand on les change).
        val bgSettings = readBackgroundSettings(context)
        provideContent {
            val ctx      = LocalContext.current
            val snapshot = WidgetSnapshot.from(currentState<Preferences>())
            val size     = LocalSize.current
            val density  = ctx.resources.displayMetrics.density

            if (size.height >= LARGE_MIN_HEIGHT) {
                LargeWidget(ctx, snapshot, size, density, bgSettings)
            } else {
                SmallWidget(ctx, snapshot, size, density, bgSettings)
            }
        }
    }

    /** Filet de sécurité : trace l'exception, puis laisse Glance afficher [R.layout.widget_fostiva_small]. */
    override fun onCompositionError(context: Context, glanceId: GlanceId, appWidgetId: Int, throwable: Throwable) {
        WidgetLog.e(context, "Glance", "ERREUR DE COMPOSITION (appWidgetId=$appWidgetId) → layout de secours", throwable)
        super.onCompositionError(context, glanceId, appWidgetId, throwable)
    }

    companion object {
        /** Hauteur à partir de laquelle le grand format est utilisé (4×2 ≈ 110 dp, 4×1 ≈ 40–70 dp). */
        val LARGE_MIN_HEIGHT = 100.dp

        val PREF_TITLE        = stringPreferencesKey("widget_title")
        val PREF_ARTIST       = stringPreferencesKey("widget_artist")
        val PREF_ALBUM        = stringPreferencesKey("widget_album")      // NOUVEAU — « artiste • album »
        val PREF_IS_PLAYING   = booleanPreferencesKey("widget_is_playing")
        val PREF_PROGRESS     = floatPreferencesKey("widget_progress")
        val PREF_ARTWORK_PATH = stringPreferencesKey("widget_artwork_path")

        // Favori : id de la piste affichée + état favori reçus avec chaque broadcast.
        val PREF_SONG_ID      = longPreferencesKey("widget_song_id")
        val PREF_IS_FAVORITE  = booleanPreferencesKey("widget_is_favorite")

        const val ACTION_KEY        = "widget_action"
        const val ACTION_PLAY_PAUSE = "action_play_pause"
        const val ACTION_SKIP_NEXT  = "action_skip_next"
        const val ACTION_SKIP_PREV  = "action_skip_prev"

        // Bascule favori (traitée par WidgetActionCallback, pas par le service).
        const val ACTION_TOGGLE_FAVORITE = "action_toggle_favorite"

        // Commande de seek envoyée depuis la barre de progression.
        const val ACTION_SEEK           = "action_seek"
        const val EXTRA_SEEK_FRACTION   = "extra_seek_fraction"
        val KEY_SEEK_FRACTION = ActionParameters.Key<Float>("param_seek_fraction")

        @OptIn(UnstableApi::class)
        fun buildCommandIntent(context: Context, action: String): Intent =
            Intent(context, FostivaMediaService::class.java)
                .putExtra(ACTION_KEY, action)

        /** Commande de seek : cible directement le service (intent explicite). */
        @OptIn(UnstableApi::class)
        fun buildSeekIntent(context: Context, fraction: Float): Intent =
            Intent(context, FostivaMediaService::class.java)
                .putExtra(ACTION_KEY, ACTION_SEEK)
                .putExtra(EXTRA_SEEK_FRACTION, fraction)

        suspend fun updateWidgetState(
            context    : Context,
            glanceId   : GlanceId,
            title      : String,
            artist     : String,
            album      : String,
            isPlaying  : Boolean,
            progress   : Float,
            artworkPath: String,
            songId     : Long,
            isFavorite : Boolean,
        ) {
            updateAppWidgetState(context, glanceId) { prefs ->
                prefs[PREF_TITLE]        = title
                prefs[PREF_ARTIST]       = artist
                prefs[PREF_ALBUM]        = album
                prefs[PREF_IS_PLAYING]   = isPlaying
                prefs[PREF_PROGRESS]     = progress
                prefs[PREF_ARTWORK_PATH] = artworkPath
                prefs[PREF_SONG_ID]      = songId
                prefs[PREF_IS_FAVORITE]  = isFavorite
            }
        }

        /**
         * Après un redémarrage / une mise à jour de l'app : le DataStore garde « en lecture » alors que plus
         * rien ne joue → le widget afficherait ⏸ à tort (voir FostivaWidgetReceiver.handleSystemUpdate).
         */
        suspend fun resetPlayingFlag(context: Context, glanceId: GlanceId) {
            updateAppWidgetState(context, glanceId) { prefs -> prefs[PREF_IS_PLAYING] = false }
        }
    }
}

// ─── Données lues dans le DataStore ──────────────────────────────────────────────────────────────

/** Photo de l'état du widget. Valeurs par défaut = « aucune lecture » (titre vide, id −1). */
private data class WidgetSnapshot(
    val title      : String,
    val artist     : String,
    val album      : String,
    val isPlaying  : Boolean,
    val progress   : Float,
    val artworkPath: String,
    val songId     : Long,
    val isFavorite : Boolean,
) {
    /** Une piste est connue du widget (y compris l'entrée externe, dont l'id est négatif). */
    val hasTrack: Boolean get() = title.isNotBlank()

    /** Favori et déplacement dans le morceau n'ont de sens que pour une piste de la base (id ≥ 0). */
    val isLibraryTrack: Boolean get() = songId >= 0L

    companion object {
        fun from(p: Preferences) = WidgetSnapshot(
            title       = p[FostivaWidgetContent.PREF_TITLE].orEmpty(),
            artist      = p[FostivaWidgetContent.PREF_ARTIST].orEmpty(),
            album       = p[FostivaWidgetContent.PREF_ALBUM].orEmpty(),
            isPlaying   = p[FostivaWidgetContent.PREF_IS_PLAYING] ?: false,
            progress    = p[FostivaWidgetContent.PREF_PROGRESS] ?: 0f,
            artworkPath = p[FostivaWidgetContent.PREF_ARTWORK_PATH].orEmpty(),
            songId      = p[FostivaWidgetContent.PREF_SONG_ID] ?: -1L,
            isFavorite  = p[FostivaWidgetContent.PREF_IS_FAVORITE] ?: false,
        )
    }
}

// ─── AJOUT (fonds) : réglages et choix du fond ───────────────────────────────────────────────────

/** Réglages de fond lus dans les préférences (Préférences › Apparence › Fond de la page Lecture et du widget). */
private data class WidgetBackgroundSettings(
    val mode: BackgroundMode = BackgroundMode.DYNAMIC_FULL,
    val wallpaperPath: String? = null,
)

private suspend fun readBackgroundSettings(context: Context): WidgetBackgroundSettings = try {
    val prefs = EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java).userPreferences()
    WidgetBackgroundSettings(mode = prefs.backgroundMode.first(), wallpaperPath = prefs.wallpaperPath.first())
} catch (e: Exception) {
    WidgetLog.e(context, "Fond", "lecture des réglages de fond impossible → mode complet par défaut", e)
    WidgetBackgroundSettings()
}

/** Fond retenu : image (ou null = couleur unie), voile posé dessus, et nature du fond pour les logs. */
private class ResolvedBackground(val bitmap: Bitmap?, val veil: Color, val kind: String)

/**
 *  DYNAMIC_FULL     : pochette si elle existe, sinon scène « spotlights » statique (plus de fond uni moche) ;
 *  DYNAMIC_ART_ONLY : pochette, sinon fond perso, sinon couleur unie ;
 *  WALLPAPER_ONLY   : fond perso, sinon couleur unie ;
 *  NONE             : couleur unie (et logo quand il n'y a pas de pochette), comme un widget réinitialisé.
 */
private fun resolveBackground(context: Context, s: WidgetSnapshot, settings: WidgetBackgroundSettings, strongVeil: Boolean): ResolvedBackground {
    // [strongVeil] : voile foncé sous le texte. Les DEUX formats l'utilisent désormais (le petit n'a plus de plaque derrière son texte).
    val artworkVeil = if (strongVeil) Color(0x99000000) else Color(0x59000000)
    fun artwork() = s.artworkPath.takeIf { it.isNotBlank() }
        ?.let { p -> WidgetBitmaps.background(context, p)?.let { ResolvedBackground(it, artworkVeil, "pochette") } }
    fun wallpaper() = settings.wallpaperPath
        ?.let { p -> WidgetBitmaps.background(context, p)?.let { ResolvedBackground(it, artworkVeil, "fond perso") } }
    fun scene(): ResolvedBackground? {
        val seed = if (s.hasTrack) ScenePalettes.seedOf(s.songId, s.title, s.artist) else 7L
        return WidgetBitmaps.scene(context, seed)?.let { ResolvedBackground(it, Color(0x26000000), "scène") }
    }
    val plain = ResolvedBackground(null, artworkVeil, "uni")
    return when (settings.mode) {
        BackgroundMode.DYNAMIC_FULL     -> artwork() ?: scene() ?: plain
        BackgroundMode.DYNAMIC_ART_ONLY -> artwork() ?: wallpaper() ?: plain
        BackgroundMode.WALLPAPER_ONLY   -> wallpaper() ?: plain
        BackgroundMode.NONE             -> plain
    }
}

// Rayon des coins — appliqué au widget entier (la plaque de texte du petit format a été supprimée).
private val WIDGET_CORNER_RADIUS = 18.dp

// ═══════════════════════════════════════════════════════════════════════════════════════════════
//  PETIT WIDGET — même esthétique que le grand
// ═══════════════════════════════════════════════════════════════════════════════════════════════

// Cotes du petit format (dp). La hauteur RÉELLE (≈ 54–99 dp) se répartit entre les lettres Fostiva, la pochette et les marges.
private val SMALL_PAD_START       = 12.dp
private val SMALL_PAD_END         = 8.dp
private val SMALL_PAD_V           = 5.dp
private val SMALL_GAP             = 8.dp          // entre logo/pochette et texte (comme le grand)
private val SMALL_COVER_MIN       = 24.dp
private val SMALL_COVER_MAX       = 64.dp
private val SMALL_COVER_RADIUS    = 8.dp          // un peu moins arrondi que le grand (la pochette est plus petite)
private const val SMALL_WORDMARK_FRACTION = 0.20f // part de la hauteur utile prise par les lettres Fostiva
private val SMALL_WORDMARK_MIN    = 6.dp
private val SMALL_WORDMARK_MAX    = 10.dp
private const val SMALL_LOGO_FRACTION = 0.55f     // logo seul (sans pochette) : part de la hauteur utile
private val SMALL_SLOT_SIDE       = 28.dp         // largeur de tap de ⏮ et ⏭
private val SMALL_SLOT_CENTER     = 38.dp         // largeur de tap de ⏸/▶
private val SMALL_ICON_SIDE       = 22.dp
private val SMALL_ICON_CENTER     = 30.dp

/** Cotes du petit format, déduites de la hauteur RÉELLE du widget (même logique que [TopMetrics] pour le grand). */
private class SmallMetrics(heightOfWidget: Dp) {
    val inner: Dp = (heightOfWidget - SMALL_PAD_V * 2).coerceAtLeast(30.dp)

    // Mode « pochette » : lettres Fostiva au-dessus + pochette carrée (comme le grand).
    val wordmarkH: Dp = (inner * SMALL_WORDMARK_FRACTION).coerceIn(SMALL_WORDMARK_MIN, SMALL_WORDMARK_MAX)
    val wordmarkW: Dp = wordmarkH * WORDMARK_ASPECT
    val coverSize: Dp = (inner - wordmarkH - 2.dp).coerceIn(SMALL_COVER_MIN, SMALL_COVER_MAX)

    // Mode « logo » : logo Fostiva blanc seul, sans pastille (comme le grand).
    val logoH: Dp = (inner * SMALL_LOGO_FRACTION).coerceIn(18.dp, 34.dp)
    val logoW: Dp = logoH * LOGO_ASPECT
}

@Composable
private fun SmallWidget(context: Context, s: WidgetSnapshot, size: DpSize, density: Float, bgSettings: WidgetBackgroundSettings) {
    val m = SmallMetrics(size.height)

    // Bitmaps (réduits + mis en cache — voir WidgetBitmaps). Voile foncé identique au grand : plus de plaque derrière le texte.
    val bg = resolveBackground(context, s, bgSettings, strongVeil = true)
    val background = bg.bitmap
    val cover = if (s.hasTrack && s.artworkPath.isNotBlank()) {
        WidgetBitmaps.coverTile(
            context  = context,
            path     = s.artworkPath,
            sizePx   = (m.coverSize.value * density).roundToInt(),
            radiusPx = SMALL_COVER_RADIUS.value * density,
        )
    } else null

    WidgetLog.iOnChange(
        context, "Rendu", "small|${size.width.value.toInt()}x${size.height.value.toInt()}|track=${s.hasTrack}|cover=${cover != null}|bg=${bg.kind}|mode=${bgSettings.mode.name}",
        "format PETIT — taille réelle ${size.width.value.toInt()}x${size.height.value.toInt()} dp, densité=$density, hauteur utile=${m.inner.value.toInt()} dp, hasTrack=${s.hasTrack}, " +
                "affichage=${if (cover != null) "pochette ${m.coverSize.value.toInt()} dp + lettres Fostiva ${m.wordmarkH.value.toInt()} dp" else "logo blanc seul ${m.logoW.value.toInt()}x${m.logoH.value.toInt()} dp (sans pastille)"}, " +
                "mode=${bgSettings.mode.name}, fond=${bg.kind}, voile=foncé (comme le grand)",
    )

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(WIDGET_CORNER_RADIUS),
    ) {
        ArtworkBackground(
            background,
            veil     = bg.veil,
            fallback = Color(context.getColor(R.color.widget_surface)),
        )
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(start = SMALL_PAD_START, end = SMALL_PAD_END, top = SMALL_PAD_V, bottom = SMALL_PAD_V),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmallInfo(modifier = GlanceModifier.defaultWeight().fillMaxHeight(), s = s, m = m, cover = cover)
            SmallControls(isPlaying = s.isPlaying)
        }
    }
}

/**
 * Zone gauche du petit format (cliquable → ouvre [MainActivity]) : avec pochette, lettres Fostiva AU-DESSUS puis
 * pochette + titre/artiste à sa droite ; sans pochette, logo blanc complet + titre/artiste à sa droite.
 * Même construction que [TopSection] du grand format.
 */
@Composable
private fun SmallInfo(modifier: GlanceModifier, s: WidgetSnapshot, m: SmallMetrics, cover: Bitmap?) {
    val context = LocalContext.current
    Box(
        modifier = modifier.clickable(actionStartActivity(Intent(context, MainActivity::class.java))),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (cover != null) {
            Column(modifier = GlanceModifier.fillMaxWidth()) {
                Image(
                    provider           = ImageProvider(R.drawable.ic_fostiva_wordmark),
                    contentDescription = context.t(R.string.widget_label),
                    contentScale       = ContentScale.Fit,
                    modifier           = GlanceModifier.size(m.wordmarkW, m.wordmarkH),
                )
                Spacer(GlanceModifier.height(2.dp))
                Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        provider           = ImageProvider(cover),
                        contentDescription = context.t(R.string.cd_artwork),
                        contentScale       = ContentScale.Fit,
                        modifier           = GlanceModifier.size(m.coverSize),
                    )
                    Spacer(GlanceModifier.width(SMALL_GAP))
                    TrackTexts(modifier = GlanceModifier.defaultWeight(), s = s, titleSize = 14.sp, includeAlbum = false)
                }
            }
        } else {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Image(
                    provider           = ImageProvider(R.drawable.ic_fostiva_logo),
                    contentDescription = context.t(R.string.widget_label),
                    contentScale       = ContentScale.Fit,
                    modifier           = GlanceModifier.size(m.logoW, m.logoH),
                )
                Spacer(GlanceModifier.width(SMALL_GAP))
                TrackTexts(modifier = GlanceModifier.defaultWeight(), s = s, titleSize = 14.sp, includeAlbum = false)
            }
        }
    }
}

/** ⏮ ⏸/▶ ⏭ du petit format : mêmes icônes que le grand ([ControlSlot]), en cases plus étroites. */
@Composable
private fun SmallControls(isPlaying: Boolean) {
    val context = LocalContext.current
    Row(
        modifier          = GlanceModifier.fillMaxHeight(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ControlSlot(
            modifier    = GlanceModifier.width(SMALL_SLOT_SIDE).fillMaxHeight(),
            iconRes     = R.drawable.ic_widget_prev,
            description = context.t(R.string.cd_skip_previous),
            iconSize    = SMALL_ICON_SIDE,
            action      = widgetAction(FostivaWidgetContent.ACTION_SKIP_PREV),
        )
        ControlSlot(
            modifier    = GlanceModifier.width(SMALL_SLOT_CENTER).fillMaxHeight(),
            iconRes     = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
            description = context.t(if (isPlaying) R.string.cd_pause else R.string.cd_play),
            iconSize    = SMALL_ICON_CENTER,
            action      = widgetAction(FostivaWidgetContent.ACTION_PLAY_PAUSE),
        )
        ControlSlot(
            modifier    = GlanceModifier.width(SMALL_SLOT_SIDE).fillMaxHeight(),
            iconRes     = R.drawable.ic_widget_next,
            description = context.t(R.string.cd_skip_next),
            iconSize    = SMALL_ICON_SIDE,
            action      = widgetAction(FostivaWidgetContent.ACTION_SKIP_NEXT),
        )
    }
}

// ═══════════════════════════════════════════════════════════════════════════════════════════════
//  GRAND WIDGET
// ═══════════════════════════════════════════════════════════════════════════════════════════════

// Cotes verticales fixes (dp). Tout ce qui reste de la hauteur réelle va à la zone logo / pochette.
private val PAD_START      = 12.dp
private val PAD_END        = 12.dp
private val PAD_TOP        = 6.dp
private val PAD_BOTTOM     = 5.dp
private val GAP_TO_CONTROLS = 2.dp
private val CONTROLS_H     = 32.dp
private val PROGRESS_ZONE_H = 12.dp
private val PROGRESS_BAR_H = 4.dp
private val FIXED_VERTICAL = PAD_TOP + PAD_BOTTOM + GAP_TO_CONTROLS + CONTROLS_H + PROGRESS_ZONE_H

private val TOP_AREA_MIN   = 40.dp
private val TOP_AREA_MAX   = 110.dp
private val COVER_MAX      = 84.dp
private val TILE_MAX_H     = 96.dp
private val TILE_PADDING   = 5.dp
private val COVER_RADIUS   = 10.dp         // = rayon de widget_logo_tile.xml → même arrondi pochette / logo
private val TOP_GAP        = 8.dp          // entre logo/pochette et texte
private val HEART_ICON     = 20.dp         // ancien cœur : 28 dp
private val HEART_HIT      = 34.dp         // zone de tap du cœur (icône + marge)
private val HEART_RESERVED = 28.dp         // retrait à droite du texte pour ne pas passer sous le cœur

private const val SEEK_ZONES   = 16
private const val LOGO_ASPECT  = 888.11f / 415.31f    // ic_fostiva_logo.xml
private const val LOGO_SCALE   = 0.65f                 // logo seul : 65 % de l'ancienne hauteur (avant : trop large dans le widget)
private const val WORDMARK_ASPECT = 732f / 62f        // ic_fostiva_wordmark.xml (viewport recadré)
// Lettres Fostiva au-dessus de la pochette. Historique : 15 % de la zone (bornes 7–14 dp) → 19 % (9–17 dp) → 14 % (7–13 dp)
// depuis que le dessin du wordmark remplit toute la hauteur de son cadre (voir la doc en tête de fichier).
private const val WORDMARK_FRACTION = 0.14f
private val WORDMARK_MIN = 7.dp
private val WORDMARK_MAX = 13.dp

/** Cotes de la zone du haut, déduites de la hauteur RÉELLE du widget. */
private class TopMetrics(heightOfWidget: Dp) {
    val topArea: Dp = (heightOfWidget - FIXED_VERTICAL).coerceIn(TOP_AREA_MIN, TOP_AREA_MAX)

    // Mode « pochette » : lettres Fostiva (≈ 14 % de la zone) + 2 dp + pochette carrée.
    val wordmarkH: Dp = (topArea * WORDMARK_FRACTION).coerceIn(WORDMARK_MIN, WORDMARK_MAX)
    val wordmarkW: Dp = wordmarkH * WORDMARK_ASPECT
    val coverSize: Dp = (topArea - wordmarkH - 2.dp).coerceAtMost(COVER_MAX)

    // Mode « logo » : logo blanc seul (plus de pastille rouge), rapport 888:415, réduit de façon à moins mordre sur le texte.
    val logoH: Dp = (topArea.coerceAtMost(TILE_MAX_H) - TILE_PADDING * 2) * LOGO_SCALE
    val logoW: Dp = logoH * LOGO_ASPECT
}

@Composable
private fun LargeWidget(context: Context, s: WidgetSnapshot, size: DpSize, density: Float, bgSettings: WidgetBackgroundSettings) {
    val m = TopMetrics(size.height)

    // Bitmaps (réduits + mis en cache — voir WidgetBitmaps).
    val bg = resolveBackground(context, s, bgSettings, strongVeil = true)
    val background = bg.bitmap
    val cover = if (s.hasTrack && s.artworkPath.isNotBlank()) {
        WidgetBitmaps.coverTile(
            context  = context,
            path     = s.artworkPath,
            sizePx   = (m.coverSize.value * density).roundToInt(),
            radiusPx = COVER_RADIUS.value * density,
        )
    } else null

    val barWidthDp = (size.width - PAD_START - PAD_END).coerceAtMost(500.dp)
    val barWidthPx = (barWidthDp.value * density).roundToInt().coerceIn(240, 1100)
    val barHeightPx = (PROGRESS_BAR_H.value * density).roundToInt().coerceAtLeast(4)
    val barBitmap = WidgetBitmaps.progressBar(
        widthPx   = barWidthPx,
        heightPx  = barHeightPx,
        progress  = if (s.hasTrack) s.progress else 0f,
        fillColor = Color.White.toArgb(),
        trackColor = Color.White.copy(alpha = 0.30f).toArgb(),
    )

    WidgetLog.iOnChange(
        context, "Rendu", "large|${size.width.value.toInt()}x${size.height.value.toInt()}|track=${s.hasTrack}|cover=${cover != null}|bg=${bg.kind}|mode=${bgSettings.mode.name}",
        "format GRAND — taille réelle ${size.width.value.toInt()}x${size.height.value.toInt()} dp, densité=$density, " +
                "zone haute=${m.topArea.value.toInt()} dp, hasTrack=${s.hasTrack}, " +
                "affichage=${if (cover != null) "pochette ${m.coverSize.value.toInt()} dp + lettres Fostiva ${m.wordmarkW.value.toInt()}x${m.wordmarkH.value.toInt()} dp (taille réduite, dessin plein cadre)" else "logo blanc seul ${m.logoW.value.toInt()}x${m.logoH.value.toInt()} dp (sans pastille)"}, " +
                "mode=${bgSettings.mode.name}, fond=${bg.kind}, barre=${barWidthPx}x${barHeightPx}px, favori actif=${s.isLibraryTrack && s.hasTrack}",
    )

    val softRed = Color(context.getColor(R.color.widget_red))
    val canFavorite = s.hasTrack && s.isLibraryTrack
    val canSeek = s.hasTrack && s.isLibraryTrack

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(WIDGET_CORNER_RADIUS),
    ) {
        ArtworkBackground(
            background,
            veil     = bg.veil,
            fallback = Color(context.getColor(R.color.widget_surface)),
        )

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(start = PAD_START, end = PAD_END, top = PAD_TOP, bottom = PAD_BOTTOM),
        ) {
            // Zone du haut : absorbe la hauteur restante ; contrôles + barre restent collés en bas.
            TopSection(
                modifier    = GlanceModifier.fillMaxWidth().defaultWeight(),
                s           = s,
                m           = m,
                cover       = cover,
                canFavorite = canFavorite,
            )
            Spacer(GlanceModifier.height(GAP_TO_CONTROLS))
            ControlsRow(isPlaying = s.isPlaying)
            ProgressSection(bar = barBitmap, canSeek = canSeek)
        }

        // Cœur : coin haut droit du widget (par-dessus le reste).
        if (canFavorite) FavoriteCorner(isFavorite = s.isFavorite, activeColor = softRed)
    }
}

// ─── Haut : logo / pochette + textes ─────────────────────────────────────────────────────────────

@Composable
private fun TopSection(
    modifier   : GlanceModifier,
    s          : WidgetSnapshot,
    m          : TopMetrics,
    cover      : Bitmap?,
    canFavorite: Boolean,
) {
    val context = LocalContext.current
    val textEndPadding = if (canFavorite) HEART_RESERVED else 0.dp

    // Toute la zone ouvre l'application (le cœur et les boutons sont hors de cette zone ou au-dessus).
    Box(
        modifier = modifier.clickable(actionStartActivity(Intent(context, MainActivity::class.java))),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (cover != null) {
            // Chanson avec pochette : lettres Fostiva au-dessus, pochette à gauche du texte.
            Column(modifier = GlanceModifier.fillMaxWidth()) {
                Image(
                    provider           = ImageProvider(R.drawable.ic_fostiva_wordmark),
                    contentDescription = context.t(R.string.widget_label),
                    contentScale       = ContentScale.Fit,
                    modifier           = GlanceModifier.size(m.wordmarkW, m.wordmarkH),
                )
                Spacer(GlanceModifier.height(2.dp))
                Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        provider           = ImageProvider(cover),
                        contentDescription = context.t(R.string.cd_artwork),
                        contentScale       = ContentScale.Fit,
                        modifier           = GlanceModifier.size(m.coverSize),
                    )
                    Spacer(GlanceModifier.width(TOP_GAP))
                    TrackTexts(
                        modifier = GlanceModifier.defaultWeight().padding(end = textEndPadding),
                        s        = s,
                    )
                }
            }
        } else {
            // Aucune chanson (ou chanson sans pochette) : logo blanc complet, sans pastille, à gauche du texte.
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Image(
                    provider           = ImageProvider(R.drawable.ic_fostiva_logo),
                    contentDescription = context.t(R.string.widget_label),
                    contentScale       = ContentScale.Fit,
                    modifier           = GlanceModifier.size(m.logoW, m.logoH),
                )
                Spacer(GlanceModifier.width(TOP_GAP))
                TrackTexts(
                    modifier = GlanceModifier.defaultWeight().padding(end = textEndPadding),
                    s        = s,
                )
            }
        }
    }
}

/** Titre (gras) puis « artiste • album » (plus petit, atténué). Sans piste : message d'accueil. */
@Composable
private fun TrackTexts(
    modifier    : GlanceModifier,
    s           : WidgetSnapshot,
    titleSize   : TextUnit = 15.sp,
    subtitleSize: TextUnit = 12.sp,
    includeAlbum: Boolean = true,   // le petit format n'affiche que l'artiste (largeur limitée)
) {
    val context = LocalContext.current
    val title    = if (s.hasTrack) s.title else context.t(R.string.widget_no_playback)
    val subtitle = if (s.hasTrack) {
        listOf(s.artist, if (includeAlbum) s.album else "").filter { it.isNotBlank() }.joinToString("  •  ")
    } else {
        context.t(R.string.widget_no_track)
    }

    Column(modifier = modifier) {
        Text(
            text  = title,
            style = TextStyle(color = ColorProvider(Color.White), fontSize = titleSize, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
        if (subtitle.isNotBlank()) {
            Spacer(GlanceModifier.height(1.dp))
            Text(
                text  = subtitle,
                style = TextStyle(color = ColorProvider(Color.White.copy(alpha = 0.72f)), fontSize = subtitleSize),
                maxLines = 1,
            )
        }
    }
}

// ─── Cœur favori (coin haut droit) ───────────────────────────────────────────────────────────────

/**
 * Cœur plein (rouge doux = couleur de la pastille du logo) si la piste est en favoris, contour blanc
 * sinon. Icône 20 dp (l'ancienne : 28 dp, jugée trop présente) dans une zone de tap de 34 dp.
 */
@Composable
private fun FavoriteCorner(isFavorite: Boolean, activeColor: Color) {
    val context = LocalContext.current
    Box(
        modifier = GlanceModifier.fillMaxSize().padding(top = 2.dp, end = 4.dp),
        contentAlignment = Alignment.TopEnd,
    ) {
        Box(
            modifier = GlanceModifier
                .size(HEART_HIT)
                .clickable(widgetAction(FostivaWidgetContent.ACTION_TOGGLE_FAVORITE)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider           = ImageProvider(if (isFavorite) R.drawable.ic_widget_favorite else R.drawable.ic_widget_favorite_border),
                contentDescription = LocalContext.current.t(if (isFavorite) R.string.player_favorite_remove else R.string.player_favorite_add),
                colorFilter        = ColorFilter.tint(
                    ColorProvider(if (isFavorite) activeColor else Color.White.copy(alpha = 0.85f)),
                ),
                modifier           = GlanceModifier.size(HEART_ICON),
            )
        }
    }
}

// ─── Boutons : ⏮ ⏸/▶ ⏭ répartis sur toute la largeur ────────────────────────────────────────────

@Composable
private fun ControlsRow(isPlaying: Boolean) {
    val context = LocalContext.current
    Row(
        modifier          = GlanceModifier.fillMaxWidth().height(CONTROLS_H),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ControlSlot(
            modifier    = GlanceModifier.defaultWeight().fillMaxHeight(),
            iconRes     = R.drawable.ic_widget_prev,
            description = context.t(R.string.cd_skip_previous),
            iconSize    = 24.dp,
            action      = widgetAction(FostivaWidgetContent.ACTION_SKIP_PREV),
        )
        ControlSlot(
            modifier    = GlanceModifier.defaultWeight().fillMaxHeight(),
            iconRes     = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
            description = context.t(if (isPlaying) R.string.cd_pause else R.string.cd_play),
            iconSize    = 32.dp,
            action      = widgetAction(FostivaWidgetContent.ACTION_PLAY_PAUSE),
        )
        ControlSlot(
            modifier    = GlanceModifier.defaultWeight().fillMaxHeight(),
            iconRes     = R.drawable.ic_widget_next,
            description = context.t(R.string.cd_skip_next),
            iconSize    = 24.dp,
            action      = widgetAction(FostivaWidgetContent.ACTION_SKIP_NEXT),
        )
    }
}

/** Un tiers de la largeur : toute la case est cliquable (cible de tap large), l'icône est centrée. */
@Composable
private fun ControlSlot(
    modifier   : GlanceModifier,
    iconRes    : Int,
    description: String,
    iconSize   : Dp,
    action     : androidx.glance.action.Action,
) {
    Box(
        modifier = modifier.clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider           = ImageProvider(iconRes),
            contentDescription = description,
            colorFilter        = ColorFilter.tint(ColorProvider(Color.White)),
            modifier           = GlanceModifier.size(iconSize),
        )
    }
}

// ─── Barre de progression : image dessinée + zones de tap transparentes ─────────────────────────

/**
 * [bar] : barre arrondie dessinée au pixel (voir [WidgetBitmaps.progressBar]).
 * [SEEK_ZONES] zones vides et transparentes superposées reçoivent les taps : la zone i demande un seek
 * à la fraction (i + 0,5) / [SEEK_ZONES] — réparti uniformément sur toute la largeur. Le widget se
 * redessine presque instantanément car FostivaMediaService rediffuse l'état après un seek.
 */
@Composable
private fun ProgressSection(bar: Bitmap, canSeek: Boolean) {
    Box(
        modifier = GlanceModifier.fillMaxWidth().height(PROGRESS_ZONE_H),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider           = ImageProvider(bar),
            contentDescription = null,
            contentScale       = ContentScale.FillBounds,
            modifier           = GlanceModifier.fillMaxWidth().height(PROGRESS_BAR_H),
        )
        if (canSeek) {
            Row(modifier = GlanceModifier.fillMaxSize()) {
                for (i in 0 until SEEK_ZONES) {
                    Box(
                        modifier = GlanceModifier
                            .defaultWeight()
                            .fillMaxHeight()
                            .clickable(widgetSeekAction((i + 0.5f) / SEEK_ZONES)),
                        content = {},
                    )
                }
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════════════════════════
//  Communs
// ═══════════════════════════════════════════════════════════════════════════════════════════════

/**
 * Fond : pochette plein cadre (recadrée) sous un voile sombre [veil], sinon couleur unie [fallback].
 * (Les deux formats : voile foncé 0x99, sans plaque derrière le texte.)
 */
@Composable
private fun ArtworkBackground(bitmap: Bitmap?, veil: Color, fallback: Color) {
    if (bitmap != null) {
        Image(
            provider           = ImageProvider(bitmap),
            contentDescription = null,
            contentScale       = ContentScale.Crop,
            modifier           = GlanceModifier.fillMaxSize(),
        )
        Box(
            modifier = GlanceModifier.fillMaxSize().background(ColorProvider(veil)),
            content = {},
        )
    } else {
        Box(
            modifier = GlanceModifier.fillMaxSize().background(ColorProvider(fallback)),
            content = {},
        )
    }
}

private fun widgetAction(action: String) =
    actionRunCallback<WidgetActionCallback>(
        parameters = actionParametersOf(
            ActionParameters.Key<String>(FostivaWidgetContent.ACTION_KEY) to action,
        ),
    )

private fun widgetSeekAction(fraction: Float) =
    actionRunCallback<WidgetActionCallback>(
        parameters = actionParametersOf(
            ActionParameters.Key<String>(FostivaWidgetContent.ACTION_KEY) to FostivaWidgetContent.ACTION_SEEK,
            FostivaWidgetContent.KEY_SEEK_FRACTION to fraction,
        ),
    )

// ─── ActionCallback ───────────────────────────────────────────────────────────────────────────

class WidgetActionCallback : ActionCallback {
    @OptIn(UnstableApi::class)
    override suspend fun onAction(
        context   : Context,
        glanceId  : GlanceId,
        parameters: ActionParameters,
    ) {
        val action = parameters[ActionParameters.Key<String>(FostivaWidgetContent.ACTION_KEY)] ?: return

        // Favori : traité ici (base de données), sans démarrer le service de lecture.
        if (action == FostivaWidgetContent.ACTION_TOGGLE_FAVORITE) {
            WidgetLog.i(context, "Action", "tap ♥ favori")
            toggleFavorite(context, glanceId)
            return
        }

        val intent = if (action == FostivaWidgetContent.ACTION_SEEK) {
            val fraction = parameters[FostivaWidgetContent.KEY_SEEK_FRACTION] ?: return
            WidgetLog.i(context, "Action", "tap barre de progression → seek à ${"%.1f".format(fraction * 100)} %")
            FostivaWidgetContent.buildSeekIntent(context, fraction)
        } else {
            WidgetLog.i(context, "Action", "tap bouton $action")
            FostivaWidgetContent.buildCommandIntent(context, action)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Ex. : démarrage du service refusé par Android (restrictions d'arrière-plan). On trace, on ne plante pas.
            WidgetLog.e(context, "Action", "impossible de démarrer le service de lecture pour '$action'", e)
        }
    }

    /**
     * Bascule le favori de la piste affichée par le widget — même chemin que le cœur de la page de
     * lecture (PlayerViewModel.toggleFavorite) :
     *  1. état RÉEL relu en base (jamais le cœur affiché, potentiellement périmé) ;
     *  2. FavoritesPlaylistManager.syncFavorite : bascule le flag ET la playlist "❤ Favoris" ;
     *  3. si la piste vient d'être ajoutée : événement DJ FAVORITED (mêmes valeurs que le ViewModel) ;
     *  4. mise à jour immédiate du cœur de tous les widgets qui affichent cette piste.
     */
    @OptIn(UnstableApi::class)
    private suspend fun toggleFavorite(context: Context, glanceId: GlanceId) {
        try {
            val prefs  = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            val songId = prefs[FostivaWidgetContent.PREF_SONG_ID] ?: -1L
            if (songId < 0L) {
                WidgetLog.w(context, "Action", "favori ignoré : aucune piste de la bibliothèque affichée (id=$songId)")
                return
            }

            val entry = EntryPointAccessors.fromApplication(
                context.applicationContext, WidgetEntryPoint::class.java,
            )

            val song     = entry.songRepository().findById(songId)
            if (song == null) {
                WidgetLog.w(context, "Action", "favori ignoré : piste id=$songId introuvable en base")
                return
            }
            val newState = entry.favoritesPlaylistManager().syncFavorite(songId, song.isFavorite)
            WidgetLog.i(context, "Action", "favori basculé en base : '${song.displayTitle}' (id=$songId) ${song.isFavorite} → $newState")

            if (newState) {
                val playback  = FostivaMediaService.playbackState.value
                val isCurrent = playback.currentSong?.id == songId
                val shuffle = when (playback) {
                    is PlaybackState.Playing -> playback.shuffleMode
                    is PlaybackState.Paused  -> playback.shuffleMode
                    else                     -> entry.queueManager().currentShuffleMode
                }
                entry.djSkipDetector().recordFavorite(
                    songId       = songId,
                    positionMs   = if (isCurrent) playback.positionMs else 0L,
                    durationMs   = song.durationMs,
                    playbackMode = if (entry.djPlaybackController().isActive.value) "DJ_AI" else shuffle.name,
                    audioOutput  = "unknown",
                )
            }

            GlanceAppWidgetManager(context)
                .getGlanceIds(FostivaWidgetContent::class.java)
                .forEach { id ->
                    updateAppWidgetState(context, id) { p ->
                        if (p[FostivaWidgetContent.PREF_SONG_ID] == songId) {
                            p[FostivaWidgetContent.PREF_IS_FAVORITE] = newState
                        }
                    }
                }
            FostivaWidgetContent().updateAll(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WidgetLog.e(context, "Action", "erreur lors de la bascule du favori", e)
        }
    }
}
/** Texte dans la langue COURANTE de l'application (le contexte du widget reste figé dans la langue du démarrage du processus). */
private fun Context.t(@StringRes id: Int): String = LocaleManager.wrap(this).getString(id)