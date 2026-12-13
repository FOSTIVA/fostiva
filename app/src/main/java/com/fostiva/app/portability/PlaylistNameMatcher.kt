package com.fostiva.app.portability

import java.text.Normalizer

/**
 * Fostiva — Comparaison de NOMS de playlists à l'import (fonctions pures, sans regex, testables en JVM).
 *
 * SANS REGEX volontairement : sur Android les expressions régulières passent par le moteur ICU, plus strict que celui de la JVM
 * (accolades et crochets non échappés refusés) ; une erreur d'initialisation d'un `object` y fait planter l'application entière
 * (voir correctif « arrêts à l'import » — plantage juste après le bilan de l'import).
 *
 * Deux usages :
 *  - [key] : clé de comparaison entre le nom de la playlist importée et les playlists déjà présentes (n'importe quel nom) ;
 *  - [fold] / [stripGroups] : briques réutilisées par [FavoritesNameMatcher].
 */
object PlaylistNameMatcher {

    /** Un marqueur de doublon final est un nombre de 1 à 2 chiffres (« (2) », « [3] ») : une année (« (2019) ») reste dans la clé. */
    private const val MAX_COUNTER_DIGITS = 2

    /**
     * Clé de comparaison : accents retirés, minuscules, seules les lettres et chiffres sont gardées (espaces, ponctuation et émojis
     * ignorés), après retrait des marqueurs de doublon FINAUX (« Nom (2) » — le nom que Fostiva donne à un doublon — ou « Nom [2] »).
     * Les chiffres du nom sont conservés : « Rock 90 » et « Rock 80 » restent distincts.
     */
    fun key(name: String): String {
        var s = name.trim()
        while (true) {
            s = stripTrailingCounter(s) ?: break
        }
        return fold(s, keepDigits = true)
    }

    /** true si [a] et [b] désignent la même playlist au sens de [key] (et ne sont pas vides). */
    fun sameName(a: String, b: String): Boolean {
        val ka = key(a)
        return ka.isNotEmpty() && ka == key(b)
    }

    /** Retire les accents, passe en minuscules et ne garde que les lettres (et les chiffres si [keepDigits]). */
    fun fold(text: String, keepDigits: Boolean): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val sb = StringBuilder(decomposed.length)
        for (c in decomposed) {
            if (Character.getType(c) == Character.NON_SPACING_MARK.toInt()) continue
            if (c.isLetter() || (keepDigits && c.isDigit())) sb.append(c.lowercaseChar())
        }
        return sb.toString()
    }

    /** Retire tout ce qui est entre parenthèses, crochets ou accolades (groupes imbriqués inclus). */
    fun stripGroups(text: String): String {
        val sb = StringBuilder(text.length)
        var depth = 0
        for (c in text) {
            when {
                c == '(' || c == '[' || c == '{' -> depth++
                (c == ')' || c == ']' || c == '}') && depth > 0 -> { depth--; if (depth == 0) sb.append(' ') }
                depth == 0 -> sb.append(c)
            }
        }
        return sb.toString()
    }

    /** « Nom (2) » → « Nom » ; null si [s] ne se termine pas par un marqueur de doublon. */
    private fun stripTrailingCounter(s: String): String? {
        val t = s.trimEnd()
        if (t.isEmpty()) return null
        val open = when (t.last()) {
            ')' -> '('
            ']' -> '['
            else -> return null
        }
        val start = t.lastIndexOf(open)
        if (start < 0) return null
        val inner = t.substring(start + 1, t.length - 1).trim()
        if (inner.isEmpty() || inner.length > MAX_COUNTER_DIGITS || !inner.all { it.isDigit() }) return null
        return t.substring(0, start)
    }
}