package com.fostiva.app.ui.background

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.fostiva.app.data.prefs.UserPreferences
import java.io.File

/**
 * Fostiva — Fond d'écran personnalisé : l'image choisie par l'utilisateur, plein écran (recadrée), recouverte
 * d'un voile de lisibilité.
 *
 * NOUVEAU FICHIER. Utilisé par FostivaApp (sous les pages Audio, Playlists et Préférences) et par la page Lecture
 * (modes « Pochettes uniquement » sans pochette et « Fond personnalisé »).
 *
 * @param veilColor  blanc en thème clair, noir en thème sombre (le texte reste lisible dans les deux) ;
 *                   noir sur la page Lecture dont le texte est toujours blanc
 * @param veilAlpha  intensité du voile (réglable dans Préférences › Apparence)
 * @param blur       niveau de flou de l'image, de 0 (nette, défaut) à 1 (flou maximal) — réglable dans
 *                   Préférences › Apparence. Même technique que le flou des pochettes ([Modifier.blur], matériel) :
 *                   disponible à partir d'Android 12 seulement ; en dessous le réglage est désactivé dans les
 *                   préférences et l'image reste nette (voir [WallpaperBlur.isSupported]).
 */
@Composable
fun CustomWallpaperLayer(
    path: String,
    veilColor: Color,
    veilAlpha: Float,
    modifier: Modifier = Modifier,
    blur: Float = 0f,
) {
    val context = LocalContext.current
    val radiusDp = WallpaperBlur.radiusDp(blur)
    Box(modifier = modifier.fillMaxSize()) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(File(path)).crossfade(true).build(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            // Rectangle : les bords restent pleins (sans lui, le flou fait apparaître une frange transparente autour de l'image).
            modifier = Modifier.fillMaxSize().then(
                if (radiusDp > 0f) Modifier.blur(radiusDp.dp, BlurredEdgeTreatment.Rectangle) else Modifier
            ),
        )
        Box(Modifier.fillMaxSize().background(veilColor.copy(alpha = veilAlpha.coerceIn(0f, 1f))))
    }
}

/** Réglage du flou du fond personnalisé : prise en charge selon la version d'Android et conversion niveau → rayon. */
object WallpaperBlur {
    /** `Modifier.blur` s'appuie sur RenderEffect : Android 12 (API 31) minimum, comme le flou des pochettes. */
    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** Rayon en dp pour un niveau de 0 à 1 ; 0 si le flou n'est pas pris en charge (l'image reste alors nette). */
    fun radiusDp(level: Float): Float =
        if (isSupported) level.coerceIn(0f, 1f) * UserPreferences.Defaults.WALLPAPER_BLUR_MAX_RADIUS_DP else 0f
}

/**
 * Vraie couleur de fond du thème (OPAQUE), fournie par [WallpaperHost].
 *
 * Avec un fond d'écran personnalisé, `MaterialTheme.colorScheme.background` devient TRANSPARENT pour que les pages
 * laissent voir l'image. Un panneau qui s'ouvre PAR-DESSUS une page (page Statistiques, Partage, éditeur de
 * métadonnées…) ne doit pas hériter de cette transparence : on y voyait les boutons de la page en dessous.
 * Ces panneaux utilisent donc [solidBackground] au lieu de `colorScheme.background`.
 */
val LocalSolidBackground = staticCompositionLocalOf<Color?> { null }

/** `true` quand un fond d'écran personnalisé est affiché sous l'application (voir [WallpaperHost]). */
val LocalHasCustomWallpaper = staticCompositionLocalOf { false }

/**
 * Fond OPAQUE à donner à tout panneau ouvert par-dessus une page, quel que soit le fond d'écran choisi.
 * Sans fond personnalisé (ou hors [WallpaperHost]) : exactement `colorScheme.background`, donc aucun changement.
 */
@Composable
fun solidBackground(): Color = LocalSolidBackground.current ?: MaterialTheme.colorScheme.background

/**
 * Pose le fond d'écran personnalisé SOUS toute l'application (pages Audio, Playlists, Préférences et leurs
 * sous-pages) : la couleur `background` du thème devient transparente, donc chaque Scaffold laisse voir l'image
 * sans qu'aucun écran n'ait à être modifié ; les cartes, panneaux et barres gardent leurs couleurs de surface.
 *
 * Voile : BLANC en thème clair, NOIR en thème sombre (le texte reste lisible dans les deux).
 * Sans image ([path] null) : comportement strictement identique à avant (fond de base du thème).
 *
 * La structure (Box + MaterialTheme) est la même avec ou sans image : choisir ou retirer un fond ne réinitialise
 * donc pas l'état des écrans affichés.
 *
 * Fournit aussi [LocalSolidBackground] (couleur de fond opaque d'origine) et [LocalHasCustomWallpaper] : les panneaux
 * ouverts par-dessus une page restent ainsi OPAQUES, et la recherche de la page Audio sait qu'un fond est affiché.
 */
@Composable
fun WallpaperHost(
    path: String?,
    veilAlpha: Float,
    blur: Float = 0f,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val darkTheme = scheme.background.luminance() < 0.5f
    Box(modifier = Modifier.fillMaxSize()) {
        if (path != null) {
            CustomWallpaperLayer(
                path = path,
                veilColor = if (darkTheme) Color.Black else Color.White,
                veilAlpha = veilAlpha,
                blur = blur,
            )
        }
        CompositionLocalProvider(
            LocalSolidBackground provides scheme.background,
            LocalHasCustomWallpaper provides (path != null),
        ) {
            MaterialTheme(colorScheme = if (path != null) scheme.copy(background = Color.Transparent) else scheme) {
                content()
            }
        }
    }
}