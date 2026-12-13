package com.fostiva.app.ui.theme

import android.graphics.Color as AColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb

/**
 * Fostiva — SOURCE UNIQUE des couleurs de l'application (2/2) : palettes MULTICOLORES + outils d'harmonie.
 *
 * Les rôles de l'interface (marque, neutres, statuts) sont dans [BrandPrimary] & co (Color.kt). Ici vivent les
 * couleurs « de données », volontairement variées pour que l'app vive (pochettes générées, scènes, stories,
 * statistiques) — mais construites avec la même méthode, pour ne jamais tomber dans la cacophonie :
 *  - les 16 dégradés partagent la même saturation / luminosité (sombre riche → vif adouci), seules les teintes
 *    changent, réparties sur le cercle chromatique à partir de la teinte de marque (357°) ;
 *  - aucun doublon (l'ancienne liste répétait Indigo et Ardoise) ;
 *  - le blanc des initiales reste lisible au milieu de chaque dégradé (contraste ≥ 3:1, vérifié).
 */

// ─── 16 dégradés (pochettes de secours, scène « spotlights », widget, carrés de liste) ─────────────────
/** Un dégradé : [dark] (haut / fond) → [light] (bas / faisceaux). [name] sert aux LOGS uniquement. */
data class ArtworkGradient(val name: String, val dark: Color, val light: Color)

object ArtworkGradients {
    val all: List<ArtworkGradient> = listOf(
        ArtworkGradient("Crimson", Color(0xFF501114), Color(0xFFD63729)),
        ArtworkGradient("Framboise", Color(0xFF501130), Color(0xFFD62968)),
        ArtworkGradient("Corail", Color(0xFF501E11), Color(0xFFD66329)),
        ArtworkGradient("Abricot", Color(0xFF502E11), Color(0xFFD69129)),
        ArtworkGradient("Or", Color(0xFF503F11), Color(0xFFB8A423)),
        ArtworkGradient("Citron vert", Color(0xFF3D5011), Color(0xFF78B823)),
        ArtworkGradient("Émeraude", Color(0xFF115030), Color(0xFF23B882)),
        ArtworkGradient("Turquoise", Color(0xFF11504A), Color(0xFF23B3B8)),
        ArtworkGradient("Lagon", Color(0xFF114350), Color(0xFF2387B8)),
        ArtworkGradient("Océan", Color(0xFF113050), Color(0xFF2968D6)),
        ArtworkGradient("Indigo", Color(0xFF111550), Color(0xFF3429D6)),
        ArtworkGradient("Violet", Color(0xFF2A1150), Color(0xFF8529D6)),
        ArtworkGradient("Pourpre", Color(0xFF431150), Color(0xFFCB29D6)),
        ArtworkGradient("Magenta", Color(0xFF501143), Color(0xFFD6299C)),
        ArtworkGradient("Bordeaux", Color(0xFF420B18), Color(0xFFA32947)),
        ArtworkGradient("Nuit", Color(0xFF121726), Color(0xFF404E77)),
    )

    val count: Int get() = all.size

    /** Paires (sombre, claire) en ARGB — format de [com.fostiva.app.util.ArtworkFallbackGenerator] et des scènes. */
    val argbPairs: List<Pair<Int, Int>> = all.map { it.dark.toArgb() to it.light.toArgb() }

    /** Couleur unie d'un carré de remplacement (liste, mini-lecteur) : le côté sombre du dégradé. */
    fun solid(index: Int): Color = all[Math.floorMod(index, all.size)].dark
}

/** Dégradés des pochettes d'artistes / albums (même liste que les pochettes de morceaux). */
val ArtworkFallbackPalettes: List<Pair<Color, Color>> = ArtworkGradients.all.map { it.dark to it.light }

// ─── Page Statistiques ─────────────────────────────────────────────────────────────────────────────
/** Un « spot lumineux » de story : 3 teintes voisines (analogues) pour un fond animé vivant mais harmonieux. */
data class StoryTriple(val primary: Color, val secondary: Color, val tertiary: Color)

object StoryColorSets {
    val all: List<StoryTriple> = listOf(
        StoryTriple(Color(0xFFF4343D), Color(0xFFE93598), Color(0xFFE07B29)),   // marque → framboise → abricot
        StoryTriple(Color(0xFFF48A34), Color(0xFFE9353E), Color(0xFFE0298E)),   // abricot → rouge → framboise
        StoryTriple(Color(0xFF34F4E1), Color(0xFF35C5E9), Color(0xFF2985E0)),   // turquoise → bleu
        StoryTriple(Color(0xFFF4CE34), Color(0xFFE98635), Color(0xFFE02932)),   // or → abricot → rouge
        StoryTriple(Color(0xFF8134F4), Color(0xFF3541E9), Color(0xFF2985E0)),   // violet → indigo → bleu
        StoryTriple(Color(0xFF34F494), Color(0xFF35E9D7), Color(0xFF29BCE0)),   // émeraude → turquoise → cyan
        StoryTriple(Color(0xFFF434CE), Color(0xFFC535E9), Color(0xFF7229E0)),   // magenta → pourpre → violet
        StoryTriple(Color(0xFFBAF434), Color(0xFFE9C535), Color(0xFFE07B29)),   // citron → or → abricot
    )
}

/** Couleur d'accent de chaque catégorie de carte de statistiques (voir StatCardViews). */
val StatAccentIdentity  = BrandPrimary
val StatAccentHabits    = Color(0xFF3A91E9)
val StatAccentRecords   = Color(0xFFF1BB27)
val StatAccentDiscovery = Color(0xFFC550E2)
val StatAccentContrasts = Color(0xFF26D99D)
val StatAccentLibrary   = Color(0xFFA68C8E)

/**
 * Écran Statistiques / Dashboard « patchwork » : thème clair FIXE aux neutres de l'app (plus de crème).
 * Mêmes valeurs que le thème clair, pour une seule identité visuelle.
 */
val StatsCanvasBackground = NeutralLight100
val StatsCanvasInk        = TextOnLight
val StatsCanvasSelected   = BrandContainerLight

// ─── Outils d'harmonie et de contraste ─────────────────────────────────────────────────────────────
object ColorMath {

    /** Rapport de contraste WCAG entre deux couleurs opaques (1 = identiques, 21 = noir / blanc). */
    fun contrast(a: Color, b: Color): Float {
        val la = a.luminance(); val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }

    /** Tourne la teinte de [c] de [degrees]° (saturation / valeur conservées). */
    fun rotateHue(c: Color, degrees: Float): Color {
        val hsv = FloatArray(3)
        AColor.colorToHSV(c.toArgb(), hsv)
        hsv[0] = ((hsv[0] + degrees) % 360f + 360f) % 360f
        return Color(AColor.HSVToColor(hsv))
    }

    /** Teinte de [c] en degrés (0–360). */
    fun hue(c: Color): Float {
        val hsv = FloatArray(3)
        AColor.colorToHSV(c.toArgb(), hsv)
        return hsv[0]
    }

    /** Éclaircit [c] (vers le blanc) jusqu'à atteindre [minRatio]:1 de contraste sur [background]. */
    fun ensureContrast(c: Color, background: Color, minRatio: Float): Color {
        var out = c
        var step = 0
        while (contrast(out, background) < minRatio && step < 12) {
            out = lerp(out, Color.White, 0.12f)
            step++
        }
        return out
    }

    /** Écrit une couleur en hexadécimal CSS (#RRGGBB) — utilisé par la page web de partage. */
    fun toCssHex(c: Color): String = "#%06X".format(c.toArgb() and 0xFFFFFF)
}

/**
 * Page Lecture : couleur d'accompagnement déduite de l'accent (pochette ou scène). La relation d'harmonie
 * change selon la teinte de l'accent (analogue, split-complémentaire, triadique, analogue inverse) : deux
 * pochettes voisines n'ont donc pas toujours la même « recette ». Le résultat garde un contraste ≥ 3:1 sur
 * le fond sombre de la page Lecture.
 */
object PlayerAccentHarmony {

    /** Nom de la recette appliquée (pour les LOGS). */
    fun recipeName(accent: Color): String = RECIPES[recipeIndex(accent)].first

    fun secondaryFor(accent: Color): Color {
        val shifted = ColorMath.rotateHue(accent, RECIPES[recipeIndex(accent)].second)
        return ColorMath.ensureContrast(shifted, NeutralDark950, MIN_CONTRAST)
    }

    private fun recipeIndex(accent: Color): Int = (ColorMath.hue(accent) / 30f).toInt().coerceIn(0, 11) % RECIPES.size

    const val MIN_CONTRAST = 3f

    private val RECIPES = listOf(
        "analogue +30°" to 30f,
        "split-complémentaire +150°" to 150f,
        "triadique +120°" to 120f,
        "analogue −30°" to -30f,
    )
}