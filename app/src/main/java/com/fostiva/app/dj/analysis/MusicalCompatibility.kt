package com.fostiva.app.dj.analysis

import kotlin.math.abs

/**
 * Fostiva — DJ IA : compatibilité BPM/tonalité (roue de Camelot simplifiée).
 *
 * Copié TEL QUEL depuis l'ancien shuffle/SimilarityCalculator.kt (logique déjà
 * éprouvée, non modifiée) au moment de la suppression de l'ancien "DJ IA"/Smart
 * Shuffle — voir discussion de conception. dj/ ne dépend plus du package shuffle/,
 * qui n'existe plus (Linéaire/Shuffle restent des modes simples, sans intelligence).
 */
object MusicalCompatibility {

    fun bpmSimilarity(
        bpmA: Float, bpmB: Float,
        confA: Float = 0.5f, confB: Float = 0.5f,
    ): Float {
        if (bpmA <= 0f || bpmB <= 0f) return 0.5f
        val conf   = ((confA + confB) / 2f).coerceIn(0.1f, 1f)
        val direct = abs(bpmA - bpmB)
        val rawSim = when {
            direct < 5f  -> 1.0f
            direct < 20f -> 1f - direct / 20f
            direct < 40f -> 0.2f
            else -> {
                val ratio = if (bpmA > bpmB) bpmA / bpmB else bpmB / bpmA
                when {
                    abs(ratio - 2f)   < 0.1f -> 0.5f
                    abs(ratio - 1.5f) < 0.1f -> 0.3f
                    else -> 0f
                }
            }
        }
        return 0.5f + (rawSim - 0.5f) * conf
    }

    fun keySimilarity(
        keyA: String?, modeA: String?,
        keyB: String?, modeB: String?,
    ): Float {
        if (keyA == null || keyB == null) return 0.5f
        if (keyA == keyB && modeA == modeB) return 1.0f
        val semisA = keyToSemitones(keyA)
        val semisB = keyToSemitones(keyB)
        if (semisA < 0 || semisB < 0) return 0.5f
        val interval = circularDistance(semisA, semisB, 12)
        return when {
            interval == 0               -> 1.0f
            interval == 3 && modeA != modeB -> 0.78f
            interval == 7 || interval == 5  -> 0.82f
            interval == 2 || interval == 10 -> 0.52f
            interval == 4 || interval == 8  -> 0.35f
            else                            -> 0.08f
        }
    }

    /**
     * Compatibilité harmonique par la VRAIE roue de Camelot (règles usuelles du mixage harmonique), pour le F-Mix et le DJ IA.
     *
     * Pourquoi une fonction séparée de [keySimilarity] : celle-ci (conservée telle quelle, le graphe kNN et l'ancien shuffle en dépendent)
     * traite tout écart de 3 demi-tons entre modes différents comme une « relative », dans les deux sens : Fa# majeur était donc jugé
     * aussi compatible avec La mineur que Do majeur (la vraie relative). Ici : même code = 1,00 ; relative (même numéro, autre lettre)
     * = 0,90 ; voisin de ±1 sur la roue (quinte/quarte) = 0,85 ; diagonale ou ±2 = 0,55 ; au-delà, de plus en plus risqué.
     * Les tonalités parallèles (Do majeur / Do mineur) tombent à 0,25 : modes mélangés, à éviter en superposition longue.
     * Inconnu → 0,5 (neutre).
     */
    fun camelotSimilarity(keyA: String?, modeA: String?, keyB: String?, modeB: String?): Float {
        val a = camelot(keyA, modeA) ?: return 0.5f
        val b = camelot(keyB, modeB) ?: return 0.5f
        val d = circularDistance(a.number, b.number, 12)
        val sameLetter = a.minor == b.minor
        return when {
            d == 0 && sameLetter -> 1.0f
            d == 0 -> 0.90f
            sameLetter && d == 1 -> 0.85f
            sameLetter && d == 2 -> 0.55f
            !sameLetter && d == 1 -> 0.55f
            d == 2 -> 0.35f
            d == 3 -> 0.25f
            d == 4 -> 0.15f
            else -> 0.08f
        }
    }

    private class Camelot(val number: Int, val minor: Boolean)

    /** Position sur la roue de Camelot : numéro 1..12 (cercle des quintes, Do majeur = 8B, La mineur = 8A). */
    private fun camelot(key: String?, mode: String?): Camelot? {
        val semis = KEY_SEMITONES[key ?: return null] ?: return null
        val minor = mode.equals("minor", ignoreCase = true)
        val majorRoot = if (minor) (semis + 3) % 12 else semis
        val fifths = (majorRoot * 7) % 12
        return Camelot(((fifths + 7) % 12) + 1, minor)
    }

    private val KEY_SEMITONES = mapOf(
        "C" to 0, "C#" to 1, "D" to 2, "D#" to 3, "E" to 4,
        "F" to 5, "F#" to 6, "G" to 7, "G#" to 8, "A" to 9,
        "A#" to 10, "B" to 11,
        "Db" to 1, "Eb" to 3, "Gb" to 6, "Ab" to 8, "Bb" to 10,
    )

    private fun keyToSemitones(key: String): Int = KEY_SEMITONES[key] ?: -1

    private fun circularDistance(a: Int, b: Int, modulus: Int): Int {
        val diff = abs(a - b) % modulus
        return minOf(diff, modulus - diff)
    }
}