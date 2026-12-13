package com.fostiva.app.ui.background

import android.graphics.Color as AColor
import com.fostiva.app.data.model.Song
import com.fostiva.app.ui.theme.ArtworkGradients
import com.fostiva.app.util.ArtworkFallbackGenerator
import kotlin.math.abs

/**
 * Fostiva — Palettes et traits de la scène « spotlights » (fond d'une chanson SANS pochette).
 *
 * NOUVEAU FICHIER. Les couleurs viennent des 16 palettes de [ArtworkFallbackGenerator.PALETTES] (aucune couleur
 * nouvelle à maintenir) : chaque palette sombre→claire devient un [ScenePalette] à 4 couleurs.
 */
data class ScenePalette(
    /** Fond de la scène (très sombre, teinté). */
    val base: Int,
    /** Faisceau principal (couleur claire de la palette). */
    val beamA: Int,
    /** Faisceau secondaire (mélange sombre/clair, plus saturé). */
    val beamB: Int,
    /** Lueur des ondes au sol et des poussières (claire, tirant vers le blanc). */
    val glow: Int,
)

/** Caractéristiques musicales qui pilotent le mouvement : tempo (BPM) et énergie (0–1). */
data class SceneTraits(val bpm: Float = 0f, val energy: Float = DEFAULT_ENERGY) {
    companion object {
        const val DEFAULT_ENERGY = 0.55f
        val Default = SceneTraits()
    }
}

object ScenePalettes {

    /** Noms (FRANÇAIS, réservés aux LOGS) : portés par les dégradés centralisés dans ui/theme/ColorPalettes.kt. */
    private val NAMES: List<String> = ArtworkGradients.all.map { it.name }

    val count: Int get() = ArtworkFallbackGenerator.PALETTES.size

    fun name(index: Int): String = NAMES.getOrElse(index) { "?" }

    fun get(index: Int): ScenePalette {
        val (dark, light) = ArtworkFallbackGenerator.PALETTES[Math.floorMod(index, count)]
        return ScenePalette(
            base = lerp(dark, AColor.BLACK, 0.62f),
            beamA = light,
            beamB = lerp(dark, light, 0.55f),
            glow = lerp(light, AColor.WHITE, 0.35f),
        )
    }

    /** Index de palette déterministe pour une graine (widget, premier affichage). */
    fun indexFor(seed: Long): Int = Math.floorMod(mix(seed), count.toLong()).toInt()

    /**
     * Index pour une graine, GARANTI différent de [previous] (deux chansons sans pochette consécutives ne
     * partagent jamais la même palette). Retourne l'index habituel de la graine si [previous] est null ou
     * différent ; sinon décale de 1 à 14 crans (jamais 0 ni 16 → toujours distinct).
     */
    fun indexDistinctFrom(seed: Long, previous: Int?): Int {
        val natural = indexFor(seed)
        if (previous == null || natural != previous) return natural
        val shift = 1 + Math.floorMod(mix(seed xor 0x5DEECE66DL), 14L).toInt()
        return (natural + shift) % count
    }

    fun lerp(a: Int, b: Int, f: Float): Int {
        val t = f.coerceIn(0f, 1f)
        return AColor.argb(
            (AColor.alpha(a) + (AColor.alpha(b) - AColor.alpha(a)) * t).toInt(),
            (AColor.red(a) + (AColor.red(b) - AColor.red(a)) * t).toInt(),
            (AColor.green(a) + (AColor.green(b) - AColor.green(a)) * t).toInt(),
            (AColor.blue(a) + (AColor.blue(b) - AColor.blue(a)) * t).toInt(),
        )
    }

    fun lerp(a: ScenePalette, b: ScenePalette, f: Float) = ScenePalette(
        base = lerp(a.base, b.base, f),
        beamA = lerp(a.beamA, b.beamA, f),
        beamB = lerp(a.beamB, b.beamB, f),
        glow = lerp(a.glow, b.glow, f),
    )

    /** Mélange de bits (finaliseur splitmix64) : des identifiants consécutifs donnent des palettes éloignées. */
    internal fun mix(seed: Long): Long {
        var z = seed + -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return abs(z xor (z ushr 31)) // abs : floorMod garde de toute façon un résultat positif
    }

    /** Graine stable d'une chanson (identifiant, ou titre|artiste pour une source externe sans identifiant). */
    fun seedOf(song: Song): Long = seedOf(song.id, song.title, song.artist)

    /** Même graine à partir des seules informations dont dispose le widget (identifiant, titre, artiste). */
    fun seedOf(id: Long, title: String, artist: String): Long =
        if (id > 0L) id else "$title|$artist".hashCode().toLong()

    /**
     * Tempo effectif de la scène : le BPM déjà analysé s'il est plausible (replié dans 60–180), sinon un tempo
     * dérivé de la graine (84–128) pour que chaque morceau garde un rythme propre et stable.
     */
    fun effectiveBpm(bpm: Float, seed: Long): Float {
        if (bpm in 40f..240f) {
            var b = bpm
            while (b > 180f) b /= 2f
            while (b < 60f) b *= 2f
            return b
        }
        return 84f + Math.floorMod(mix(seed xor 0x1234L), 45L)
    }
}