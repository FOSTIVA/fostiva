package com.fostiva.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Fostiva — SOURCE UNIQUE des couleurs de l'application (1/2).
 *
 * Deux fichiers seulement portent les couleurs :
 *  - ce fichier : les RÔLES de l'interface (marque, accents, neutres, statuts) → thèmes clair/sombre ;
 *  - [ColorPalettes] (ColorPalettes.kt) : les palettes MULTICOLORES (pochettes de secours, scènes, stories,
 *    catégories de stats) et les outils d'harmonie / de contraste.
 * Côté XML (widget, icône, notification, Android Auto) : res/values/colors.xml, qui reprend ces mêmes valeurs.
 *
 * ── Pour changer la couleur de TOUTE l'application ─────────────────────────────────────────────
 *  Modifier [BrandPrimary] (+ ses variantes juste en dessous) ici, ET `fostiva_brand_*` dans colors.xml.
 *  Aucun autre fichier ne contient de couleur de palette.
 *
 * ── Harmonie (teinte de la marque ≈ 357°) ──────────────────────────────────────────────────────
 *  - Marque      : rouge #FF1420 (bouton ▶, éléments actifs)            → ÉNERGIE
 *  - Secondaire  : framboise (analogue −30°)  → favoris, modes, joie     → ÉNERGIE DOUCE
 *  - Tertiaire   : abricot (analogue +30°)    → records, chaleur         → CHALEUR
 *  - Calme       : turquoise (complémentaire) → réglages, connexions     → CALME
 *  - Succès      : vert (split-complémentaire) ; Info : bleu (split-complémentaire)
 *  - Erreur      : ambre doré — volontairement ≠ du rouge de marque (une action destructive ne se confond plus
 *                  avec un élément actif)
 *  - Neutres     : gris TEINTÉS de rouge (plus de crème « générique »)
 * Chaque teinte existe en 2 versions : claire/vive pour le thème SOMBRE, profonde pour le thème CLAIR
 * (contraste ≥ 4,5:1 sur le fond, vérifié).
 */

// ─── Marque ───────────────────────────────────────────────────────────────────
val BrandPrimary       = Color(0xFFFF1420)   // accent principal (thème sombre, bouton ▶) — valeur exacte de la marque
val BrandPrimaryDim    = Color(0xFFD4101B)   // variante légèrement plus sombre
val BrandPrimaryDark   = Color(0xFFA50D16)   // primary du thème clair (contraste 7:1 sur le fond clair)
val BrandContainerDark      = Color(0xFF3D0A0E)   // surbrillance de l'élément actif (thème sombre)
val OnBrandContainerDark    = Color(0xFFFCCFD1)
val BrandContainerLight     = Color(0xFFFCCFD1)   // surbrillance de l'élément actif (thème clair)
val OnBrandContainerLight   = Color(0xFF79060C)

// ─── Neutres sombres (teintés de rouge) ──────────────────────────────────────
val NeutralDark950 = Color(0xFF0D0808)   // fond de l'app (thème sombre) ; aussi « noir de marque » sur la page Lecture
val NeutralDark900 = Color(0xFF130D0D)
val NeutralDark800 = Color(0xFF181111)   // surfaces
val NeutralDark700 = Color(0xFF231A1B)   // surfaces variantes (cartes, puces)
val NeutralDark600 = Color(0xFF382E2E)   // contours
val TextOnDark          = Color(0xFFF4F0F1)
val TextOnDarkSecondary = Color(0xFFB4A7A8)

// ─── Neutres clairs (teintés de rose très pâle) ──────────────────────────────
val NeutralLight100 = Color(0xFFFAF4F5)   // fond de l'app (thème clair)
val NeutralLight50  = Color(0xFFFDFCFC)   // surfaces
val NeutralLight200 = Color(0xFFF2E9E9)   // surfaces variantes
val NeutralLight300 = Color(0xFFD4C4C5)   // contours
val TextOnLight          = Color(0xFF170C0D)
val TextOnLightSecondary = Color(0xFF6D5556)

/** Blanc pur : textes et icônes posés sur des images / scènes (jamais sur la palette de l'interface). */
val White = Color(0xFFFFFFFF)

// ─── Statut : erreur / action destructive (≠ rouge de marque) ────────────────
val StatusErrorDark              = Color(0xFFFFC233)
val OnStatusErrorDark            = Color(0xFF2B1D00)
val StatusErrorContainerDark     = Color(0xFF352803)
val OnStatusErrorContainerDark   = Color(0xFFFFE29A)
val StatusErrorLight             = Color(0xFF9A5B00)
val OnStatusErrorLight           = Color(0xFFFFFFFF)
val StatusErrorContainerLight    = Color(0xFFFFEFC2)
val OnStatusErrorContainerLight  = Color(0xFF5C3600)

/** Erreur « générique » (écrans à thème fixe sombre, ex. page Lecture). */
val StatusError = StatusErrorDark

// ─── Accents : rôles supplémentaires hors Material (framboise, abricot, calme, succès, info) ──
@Immutable
class FostivaExtraColors(
    val accentSecondary: Color, val onAccentSecondary: Color,
    val accentSecondaryContainer: Color, val onAccentSecondaryContainer: Color,
    val accentTertiary: Color, val onAccentTertiary: Color,
    val accentTertiaryContainer: Color, val onAccentTertiaryContainer: Color,
    val accentCalm: Color, val onAccentCalm: Color,
    val accentCalmContainer: Color, val onAccentCalmContainer: Color,
    val statusSuccess: Color, val statusSuccessContainer: Color, val onStatusSuccessContainer: Color,
    val statusInfo: Color, val statusInfoContainer: Color, val onStatusInfoContainer: Color,
)

internal val DarkExtraColors = FostivaExtraColors(
    accentSecondary = Color(0xFFE949A1), onAccentSecondary = NeutralDark950,
    accentSecondaryContainer = Color(0xFF380A21), onAccentSecondaryContainer = Color(0xFFF9C8E0),
    accentTertiary = Color(0xFFE99149), onAccentTertiary = NeutralDark950,
    accentTertiaryContainer = Color(0xFF341D09), onAccentTertiaryContainer = Color(0xFFF8D9BE),
    accentCalm = Color(0xFF49E9E0), onAccentCalm = NeutralDark950,
    accentCalmContainer = Color(0xFF0B2D2B), onAccentCalmContainer = Color(0xFFBFF5F1),
    statusSuccess = Color(0xFF49E991), statusSuccessContainer = Color(0xFF0D2B1C), onStatusSuccessContainer = Color(0xFFC4F5DD),
    statusInfo = Color(0xFF49A1E9), statusInfoContainer = Color(0xFF0C2031), onStatusInfoContainer = Color(0xFFC5E0F8),
)

internal val LightExtraColors = FostivaExtraColors(
    accentSecondary = Color(0xFFAB216D), onAccentSecondary = White,
    accentSecondaryContainer = Color(0xFFFAD1E6), onAccentSecondaryContainer = Color(0xFF6B0F40),
    accentTertiary = Color(0xFFAB5F21), onAccentTertiary = White,
    accentTertiaryContainer = Color(0xFFFAE4D1), onAccentTertiaryContainer = Color(0xFF6B3508),
    accentCalm = Color(0xFF0F7F79), onAccentCalm = White,
    accentCalmContainer = Color(0xFFCBF6F3), onAccentCalmContainer = Color(0xFF06504C),
    statusSuccess = Color(0xFF1B7F46), statusSuccessContainer = Color(0xFFCDF4E0), onStatusSuccessContainer = Color(0xFF0A4A28),
    statusInfo = Color(0xFF216DAB), statusInfoContainer = Color(0xFFD4E7F7), onStatusInfoContainer = Color(0xFF0E3F66),
)

/** Rôles supplémentaires du thème courant (injectés par [FostivaTheme]). */
val LocalFostivaExtraColors = staticCompositionLocalOf { DarkExtraColors }

/** Accès : `MaterialTheme.fostiva.accentCalm`, `MaterialTheme.fostiva.accentSecondary`… */
val MaterialTheme.fostiva: FostivaExtraColors
    @Composable
    @ReadOnlyComposable
    get() = LocalFostivaExtraColors.current