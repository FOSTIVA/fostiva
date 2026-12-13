package com.fostiva.app.dj.stats.catalog

import androidx.compose.ui.graphics.Color
import com.fostiva.app.ui.theme.StoryColorSets

/**
 * Fostiva — Page Statistiques : palettes "spot lumineux" utilisées à la fois par
 * le fond animé de la Story ([com.fostiva.app.ui.stats.DynamicStoryBackground])
 * et par l'image de partage ([com.fostiva.app.dj.stats.share.ShareImageComposer])
 * — voir discussion : "il faut que l'image générée reprenne les couleurs et la
 * dynamique qui était présente au moment du partage". Un [seed] donné (index de
 * la carte dans la Story, ou hash stable de son id dans le Dashboard) retourne
 * TOUJOURS la même palette des deux côtés.
 */
object StoryPalettes {

    data class Palette(val primary: Color, val secondary: Color, val tertiary: Color)

    /** Triplets de teintes voisines, définis dans ui/theme/ColorPalettes.kt (source unique des couleurs). */
    private val palettes = StoryColorSets.all.map { Palette(it.primary, it.secondary, it.tertiary) }

    /** [seed] peut être négatif (hashCode) — toujours ramené dans [0, palettes.size). */
    fun paletteFor(seed: Int): Palette {
        val index = ((seed % palettes.size) + palettes.size) % palettes.size
        return palettes[index]
    }
}