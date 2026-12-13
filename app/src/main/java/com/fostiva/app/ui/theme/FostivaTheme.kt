package com.fostiva.app.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.fostiva.app.data.model.ThemeMode

// ─── Composition locals ───────────────────────────────────────────────────────

/** Current artwork palette – updated by [PlayerScreen] on every track change. */
val LocalArtworkPalette = compositionLocalOf { ArtworkPaletteExtractor.DefaultPalette }

/** Shortcut to read the artwork palette anywhere in the tree. */
val artworkPalette: ArtworkPaletteExtractor.ArtworkPalette
    @Composable
    @ReadOnlyComposable
    get() = LocalArtworkPalette.current

// ─── Schémas de couleurs Fostiva (valeurs dans Color.kt — aucune couleur écrite ici) ─────────────────────

/**
 * Rôles Material 3 → palette Fostiva. Tous les rôles utilisés par les composants (barre de navigation,
 * onglets, puces, interrupteurs, champs…) sont définis explicitement : plus aucune valeur par défaut de
 * Material (violet / lavande / crème) ne peut apparaître.
 *  - primary                : le rouge de marque (actions, éléments actifs) ;
 *  - secondaryContainer     : la SURBRILLANCE de l'élément actif (onglet de la barre de navigation, puce choisie)
 *                             = teinte de la marque (rose-rouge sombre / pâle) ;
 *  - secondary / tertiary   : framboise / abricot ; le calme (turquoise) est dans [FostivaExtraColors].
 */
private val DarkColorScheme = darkColorScheme(
    primary = BrandPrimary,
    onPrimary = NeutralDark950,
    primaryContainer = BrandContainerDark,
    onPrimaryContainer = OnBrandContainerDark,
    inversePrimary = BrandPrimaryDark,
    secondary = DarkExtraColors.accentSecondary,
    onSecondary = DarkExtraColors.onAccentSecondary,
    secondaryContainer = BrandContainerDark,
    onSecondaryContainer = OnBrandContainerDark,
    tertiary = DarkExtraColors.accentTertiary,
    onTertiary = DarkExtraColors.onAccentTertiary,
    tertiaryContainer = DarkExtraColors.accentTertiaryContainer,
    onTertiaryContainer = DarkExtraColors.onAccentTertiaryContainer,
    background = NeutralDark950,
    onBackground = TextOnDark,
    surface = NeutralDark800,
    onSurface = TextOnDark,
    surfaceVariant = NeutralDark700,
    onSurfaceVariant = TextOnDarkSecondary,
    surfaceTint = BrandPrimary,
    inverseSurface = NeutralLight100,
    inverseOnSurface = TextOnLight,
    error = StatusErrorDark,
    onError = OnStatusErrorDark,
    errorContainer = StatusErrorContainerDark,
    onErrorContainer = OnStatusErrorContainerDark,
    outline = NeutralDark600,
    outlineVariant = NeutralDark700,
    scrim = NeutralDark950,
    surfaceBright = NeutralDark600,
    surfaceDim = NeutralDark950,
    surfaceContainerLowest = NeutralDark950,
    surfaceContainerLow = NeutralDark900,
    surfaceContainer = NeutralDark800,
    surfaceContainerHigh = NeutralDark700,
    surfaceContainerHighest = NeutralDark600,
)

private val LightColorScheme = lightColorScheme(
    primary = BrandPrimaryDark,
    onPrimary = White,
    primaryContainer = BrandContainerLight,
    onPrimaryContainer = OnBrandContainerLight,
    inversePrimary = BrandPrimary,
    secondary = LightExtraColors.accentSecondary,
    onSecondary = LightExtraColors.onAccentSecondary,
    secondaryContainer = BrandContainerLight,
    onSecondaryContainer = OnBrandContainerLight,
    tertiary = LightExtraColors.accentTertiary,
    onTertiary = LightExtraColors.onAccentTertiary,
    tertiaryContainer = LightExtraColors.accentTertiaryContainer,
    onTertiaryContainer = LightExtraColors.onAccentTertiaryContainer,
    background = NeutralLight100,
    onBackground = TextOnLight,
    surface = NeutralLight50,
    onSurface = TextOnLight,
    surfaceVariant = NeutralLight200,
    onSurfaceVariant = TextOnLightSecondary,
    surfaceTint = BrandPrimaryDark,
    inverseSurface = NeutralDark800,
    inverseOnSurface = TextOnDark,
    error = StatusErrorLight,
    onError = OnStatusErrorLight,
    errorContainer = StatusErrorContainerLight,
    onErrorContainer = OnStatusErrorContainerLight,
    outline = NeutralLight300,
    outlineVariant = NeutralLight200,
    scrim = NeutralDark950,
    surfaceBright = White,
    surfaceDim = NeutralLight200,
    surfaceContainerLowest = White,
    surfaceContainerLow = NeutralLight50,
    surfaceContainer = NeutralLight200,
    surfaceContainerHigh = NeutralLight200,
    surfaceContainerHighest = NeutralLight300,
)

/**
 * Rôles supplémentaires quand l'utilisateur choisit les couleurs du téléphone : les accents secondaire /
 * tertiaire / calme suivent le schéma système ; succès et info gardent leur teinte sémantique.
 */
private fun systemExtras(scheme: ColorScheme, dark: Boolean): FostivaExtraColors {
    val base = if (dark) DarkExtraColors else LightExtraColors
    return FostivaExtraColors(
        accentSecondary = scheme.secondary, onAccentSecondary = scheme.onSecondary,
        accentSecondaryContainer = scheme.secondaryContainer, onAccentSecondaryContainer = scheme.onSecondaryContainer,
        accentTertiary = scheme.tertiary, onAccentTertiary = scheme.onTertiary,
        accentTertiaryContainer = scheme.tertiaryContainer, onAccentTertiaryContainer = scheme.onTertiaryContainer,
        accentCalm = scheme.tertiary, onAccentCalm = scheme.onTertiary,
        accentCalmContainer = scheme.tertiaryContainer, onAccentCalmContainer = scheme.onTertiaryContainer,
        statusSuccess = base.statusSuccess, statusSuccessContainer = base.statusSuccessContainer,
        onStatusSuccessContainer = base.onStatusSuccessContainer,
        statusInfo = base.statusInfo, statusInfoContainer = base.statusInfoContainer,
        onStatusInfoContainer = base.onStatusInfoContainer,
    )
}

// ─── Theme entry-point ────────────────────────────────────────────────────────

/**
 * Fostiva app theme.
 *
 * - Par défaut ([useSystemColors] = false) : les couleurs de Fostiva (rouge de marque + accents harmonisés)
 *   sont appliquées PARTOUT, quel que soit le fond d'écran du téléphone.
 * - [useSystemColors] = true (Préférences › Apparence › Couleurs) : Material You, Android 12+ seulement ;
 *   sur un appareil plus ancien, la palette Fostiva reste utilisée.
 * - Provides [LocalArtworkPalette] so any composable can read the current
 *   artwork-extracted colors (accent, overlay alpha, …) without prop-drilling.
 * - Provides [LocalFostivaExtraColors] : framboise / abricot / calme / succès / info (`MaterialTheme.fostiva`).
 *
 * @param themeMode Thème choisi dans Préférences › Apparence : [ThemeMode.SYSTEM] suit l'appareil,
 *        [ThemeMode.LIGHT] / [ThemeMode.DARK] le forcent. Les icônes de la barre d'état et de navigation
 *        suivent aussi ce choix (sinon : icônes sombres sur fond sombre quand le thème de l'app
 *        diffère de celui du système).
 * @param useSystemColors Préférence « Utiliser les couleurs du système » (désactivée par défaut).
 * @param artworkPalette Pass the current [ArtworkPaletteExtractor.ArtworkPalette]
 *        extracted by [PlayerViewModel] to propagate artwork tinting throughout the UI.
 */
@Composable
fun FostivaTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    useSystemColors: Boolean = false,
    artworkPalette: ArtworkPaletteExtractor.ArtworkPalette = ArtworkPaletteExtractor.DefaultPalette,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT  -> false
        ThemeMode.DARK   -> true
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    val applySystemColors = useSystemColors && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorScheme = when {
        applySystemColors -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    val extraColors = when {
        applySystemColors -> systemExtras(colorScheme, darkTheme)
        darkTheme -> DarkExtraColors
        else -> LightExtraColors
    }

    CompositionLocalProvider(
        LocalArtworkPalette provides artworkPalette,
        LocalFostivaExtraColors provides extraColors,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = FostivaTypography,
            content = content,
        )
    }
}

/**
 * Couleurs des interrupteurs (Switch) — SOURCE UNIQUE pour toute l'application (Préférences, partage…).
 *
 * CORRECTIF : avec les couleurs par défaut de Material 3, le rond d'un interrupteur DÉSACTIVÉ était dessiné en `outline`, la
 * même couleur que la piste (`surfaceContainerHighest`) dans nos deux thèmes : il ne restait qu'un ovale vide. Ici le rond
 * désactivé prend `onSurfaceVariant` (gris lisible) sur une piste `surfaceVariant`, avec un contour de la même couleur que le
 * rond. Activé : rond `onPrimary` sur piste `primary` (le rouge de la marque). Toutes les couleurs viennent du thème
 * (clair, sombre ou couleurs du système) : aucune valeur en dur.
 */
@Composable
fun fostivaSwitchColors(): SwitchColors {
    val scheme = MaterialTheme.colorScheme
    return SwitchDefaults.colors(
        checkedThumbColor = scheme.onPrimary,
        checkedTrackColor = scheme.primary,
        checkedBorderColor = scheme.primary,
        uncheckedThumbColor = scheme.onSurfaceVariant,
        uncheckedTrackColor = scheme.surfaceVariant,
        uncheckedBorderColor = scheme.onSurfaceVariant,
    )
}

/** Remonte les ContextWrapper jusqu'à l'Activity hôte (null en aperçu). */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity       -> this
    is ContextWrapper -> baseContext.findActivity()
    else              -> null
}