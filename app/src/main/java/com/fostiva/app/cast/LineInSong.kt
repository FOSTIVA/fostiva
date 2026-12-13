package com.fostiva.app.cast

import com.fostiva.app.data.model.Song
import com.fostiva.app.data.model.Speaker
import com.fostiva.app.dj.stats.catalog.StoryPalettes
import kotlin.random.Random

/**
 * Fostiva — LineInSong v2
 *
 * Morceau « synthétique » publié dans l'état de lecture quand l'ENTRÉE AUX d'un Port Sonos est
 * diffusée (voir CastBridge.startLineIn) :
 *  - titre  = « Entrée externe appartenant au réseau d'enceintes » ;
 *  - artiste = nom de la salle / du Port (ex. « Pièce multimédia »).
 * Il n'existe pas en base de données (id négatif réservé, aucun fichier) : le lecteur, le
 * mini-lecteur et le widget l'affichent comme n'importe quel morceau, sans changement de modèle.
 *
 * v2 — COULEURS DIFFÉRENTES À CHAQUE LANCEMENT : [newLaunch] (appelé par CastBridge.startLineIn) tire une nouvelle graine,
 * garantie de donner une PALETTE différente de la précédente. Elle reste stable pendant tout le lancement (pause/reprise,
 * recompositions : même fond). Avant, la graine ne dépendait que du nom du Port (toujours les mêmes couleurs).
 * Note : 6k+3 n'atteignait que 4 palettes sur 8 (seed mod 8 impair) ; 6k+3+r (r = 0..2) garde le style RUBANS
 * ((seed/3) impair) tout en couvrant les 8 palettes.
 *
 * [isLineIn] permet à l'interface de reconnaître ce mode (fond à rubans, pas d'artwork ni de barre
 * de progression, partage désactivé…). [seedFor] donne un graine STABLE par Port qui sélectionne le
 * style « rubans » du moteur de fonds des statistiques (DynamicStoryBackground : le style est
 * (|seed| / 3) % 2, RIBBONS pour un quotient impair → seed = 6k + 3).
 */
object LineInSong {

    /** Identifiant réservé (jamais généré par Room : auto-incrément positif). */
    const val ID = -7001L

    const val TITLE = "Entrée externe appartenant au réseau d'enceintes"

    fun build(port: Speaker): Song = build(port.name)

    fun build(portName: String): Song = Song(
        id            = ID,
        mediaStoreUri = "",
        filePath      = "",
        title         = TITLE,
        artist        = portName,
        album         = "",
        durationMs    = 0L,
    )

    fun isLineIn(song: Song?): Boolean = song?.id == ID

    @Volatile private var launchSeed: Int = -1

    /**
     * Nouveau lancement de l'entrée Aux : tire une graine RUBANS dont la palette diffère de celle du lancement précédent.
     * (Le nom du Port est ignoré : seul le lancement compte.)
     */
    fun newLaunch(portName: String) {
        val previous = launchSeed
        var candidate: Int
        do {
            candidate = Random.nextInt(0, 200) * 6 + 3 + Random.nextInt(0, 3)   // style RUBANS garanti, 8 palettes atteignables
        } while (previous >= 0 && StoryPalettes.paletteFor(candidate) == StoryPalettes.paletteFor(previous))
        launchSeed = candidate
    }

    /** Graine du lancement en cours (le fond de l'écran de lecture). [portName] conservé pour l'appelant ; une graine est tirée si aucun lancement n'a eu lieu. */
    fun seedFor(portName: String): Int {
        if (launchSeed < 0) newLaunch(portName)
        return launchSeed
    }
}