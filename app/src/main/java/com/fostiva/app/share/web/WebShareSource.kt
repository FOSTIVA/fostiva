package com.fostiva.app.share.web

import com.fostiva.app.data.entity.SongEntity
import java.io.File

/** Contenu prêt à être servi par [WebShareHttpServer]. */
sealed interface WebShareSource {
    /** L'APK installé (un seul fichier, à la racine et sous `/Fostiva.apk`). */
    class Apk(val file: File) : WebShareSource

    /**
     * Des titres : [names] = nom de fichier proposé au téléchargement pour chaque titre (même ordre que [songs],
     * uniques) ; [pageHtml] = page d'accueil déjà construite dans la langue de l'application.
     */
    class Songs(val songs: List<SongEntity>, val names: List<String>, val pageHtml: String) : WebShareSource
}

/** Noms de fichiers proposés au récepteur : « Artiste - Titre.ext », sans caractère interdit, uniques. */
object WebShareNames {
    private const val MAX_BASE_LENGTH = 120
    private val FORBIDDEN = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    fun forSongs(songs: List<SongEntity>): List<String> {
        val used = HashSet<String>()
        return songs.map { song ->
            val base = listOf(song.artist, song.title)
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals("<unknown>", ignoreCase = true) }
                .joinToString(" - ")
                .ifEmpty { "Fostiva" }
                .replace(FORBIDDEN, "_")
                .take(MAX_BASE_LENGTH)
                .trim()
            val ext = extensionOf(song)
            var candidate = if (ext.isEmpty()) base else "$base.$ext"
            var n = 2
            // Deux titres identiques (même artiste et titre) ne doivent pas s'écraser dans le ZIP.
            while (!used.add(candidate.lowercase())) {
                candidate = if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext"
                n++
            }
            candidate
        }
    }

    /** Extension du fichier d'origine (mp3, flac…), sinon le champ « format » de la bibliothèque, sinon vide. */
    fun extensionOf(song: SongEntity): String {
        val fromPath = song.filePath.substringAfterLast('.', "").lowercase()
        if (fromPath.length in 2..5 && fromPath.all { it.isLetterOrDigit() }) return fromPath
        val fromFormat = song.format.lowercase().filter { it.isLetterOrDigit() }
        return if (fromFormat.length in 2..5) fromFormat else ""
    }

    fun mimeOf(extension: String): String = when (extension) {
        "mp3" -> "audio/mpeg"
        "m4a", "mp4" -> "audio/mp4"
        "aac" -> "audio/aac"
        "flac" -> "audio/flac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        else -> "application/octet-stream"
    }
}