package com.fostiva.app.portability

import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Fostiva — Lecture / écriture du format M3U / M3U8 (fonctions pures, sans Android ni base de données).
 * Le M3U8 est le M3U en UTF-8 : c'est le format d'export par défaut (accents, alphabets non latins).
 * Les formats voisins PLS et XSPF sont dans [PlaylistTextCodec].
 *
 * ÉCRITURE ([build]) : UTF-8, `#EXTM3U`, `#PLAYLIST:`, puis pour chaque titre `#EXTINF:<secondes>,<Artiste - Titre>`,
 * `#EXTALB:<album>` (si connu) et le chemin. Les chemins sont écrits RELATIFS à la racine du stockage
 * (voir [relativePath]) : on ne divulgue pas l'organisation interne du téléphone de l'émetteur et un autre
 * appareil n'a de toute façon pas le même chemin absolu.
 *
 * LECTURE ([parse]) : tolérante, car les M3U viennent de partout (autres lecteurs, PC, ancienne version de
 * Fostiva) — BOM, fins de ligne Windows/Unix/Mac, `file://` encodé, antislashs, `#EXTINF` avec attributs,
 * `#EXTALB` / `#EXTART`, lignes inconnues ignorées. Les URL réseau sont comptées comme ignorées (Fostiva est
 * 100 % hors-ligne). L'encodage est détecté par [decode] (UTF-8 strict, sinon ISO-8859-1 des vieux fichiers).
 */
object M3uCodec {

    const val UNKNOWN_DURATION = -1

    /** Une entrée de playlist. [durationSecs] = [UNKNOWN_DURATION] si inconnue ; [label] = texte brut du #EXTINF. */
    data class Item(
        val path: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationSecs: Int,
        val label: String = "",
    )

    class Parsed(val name: String?, val items: List<Item>, val ignoredLines: Int)

    private val STORAGE_PREFIX =
        Regex("^/(storage/emulated/\\d+|storage/[^/]+|sdcard|mnt/sdcard)/", RegexOption.IGNORE_CASE)

    // ── Écriture ──────────────────────────────────────────────────────────────

    fun build(name: String, items: List<Item>): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#PLAYLIST:${oneLine(name)}")
        appendLine("# Exporté par Fostiva — ${items.size} titre(s)")
        items.forEach { item ->
            val text = if (item.artist.isBlank()) item.title else "${item.artist} - ${item.title}"
            appendLine("#EXTINF:${item.durationSecs},${oneLine(text)}")
            if (item.album.isNotBlank()) appendLine("#EXTALB:${oneLine(item.album)}")
            appendLine(item.path)
        }
    }

    /** `/storage/emulated/0/Music/A/b.mp3` → `Music/A/b.mp3` (idem carte SD `/storage/XXXX-XXXX/…`). */
    fun relativePath(absolute: String): String {
        val normalized = absolute.replace('\\', '/')
        val stripped = STORAGE_PREFIX.replace(normalized, "")
        return stripped.trimStart('/')
    }

    /** MediaStore renvoie « <unknown> » pour les étiquettes absentes : on écrit une chaîne vide. */
    fun cleanTag(value: String): String =
        value.trim().takeUnless { it.isEmpty() || it.equals("<unknown>", ignoreCase = true) } ?: ""

    // ── Lecture ───────────────────────────────────────────────────────────────

    fun parse(text: String): Parsed {
        var playlistName: String? = null
        var ignored = 0
        val items = ArrayList<Item>()
        var duration = UNKNOWN_DURATION
        var label = ""
        var album = ""
        var extArtist = ""

        for (raw in text.removePrefix("\uFEFF").split('\n', '\r')) {
            val line = raw.trim()
            if (line.isEmpty()) continue

            if (line.startsWith("#")) {
                when {
                    line.startsWith("#EXTINF:", ignoreCase = true) -> {
                        val body = line.substring("#EXTINF:".length)
                        val comma = body.indexOf(',')
                        val head = if (comma >= 0) body.substring(0, comma) else body
                        label = if (comma >= 0) body.substring(comma + 1).trim() else ""
                        duration = head.trim().substringBefore(' ').toDoubleOrNull()?.toInt()
                            ?.takeIf { it > 0 } ?: UNKNOWN_DURATION
                    }
                    line.startsWith("#PLAYLIST:", ignoreCase = true) ->
                        playlistName = line.substring("#PLAYLIST:".length).trim().ifEmpty { null }
                    line.startsWith("#EXTALB:", ignoreCase = true) ->
                        album = line.substring("#EXTALB:".length).trim()
                    line.startsWith("#EXTART:", ignoreCase = true) ->
                        extArtist = line.substring("#EXTART:".length).trim()
                }
                continue
            }

            val path = decodePath(line)
            if (path != null) items += toItem(path, label, duration, album, extArtist) else ignored++
            duration = UNKNOWN_DURATION
            label = ""
            album = ""
            extArtist = ""
        }
        return Parsed(playlistName, items, ignored)
    }

    /** UTF-8 strict, sinon ISO-8859-1 (anciens M3U Windows) : jamais de caractères « � » silencieux. */
    fun decode(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        String(bytes, Charsets.ISO_8859_1)
    }

    fun baseName(path: String): String = path.replace('\\', '/').substringAfterLast('/')

    fun stem(fileName: String): String = fileName.substringBeforeLast('.', fileName)

    // ── Interne ───────────────────────────────────────────────────────────────

    /** Construit une entrée à partir des morceaux bruts d'une ligne M3U / d'une section PLS (partagé par les autres formats). */
    fun toItem(path: String, label: String, duration: Int, album: String, extArtist: String): Item {
        val text = label.ifBlank { stem(baseName(path)) }
        val sep = text.indexOf(" - ")
        val artist: String
        val title: String
        when {
            extArtist.isNotBlank() -> {
                artist = extArtist
                title = text.removePrefix("$extArtist - ").trim().ifEmpty { text }
            }
            sep > 0 -> {
                artist = text.substring(0, sep).trim()
                title = text.substring(sep + 3).trim().ifEmpty { text }
            }
            else -> {
                artist = ""
                title = text
            }
        }
        return Item(path, title, artist, album, duration, text)
    }

    /** null = entrée inutilisable (URL réseau, autre schéma, décodage impossible). Partagé par PLS / XSPF. */
    fun decodePath(line: String): String? {
        val decoded = when {
            line.startsWith("file://", ignoreCase = true) ->
                runCatching { URLDecoder.decode(line.substring(7).replace("+", "%2B"), "UTF-8") }.getOrNull()
            line.contains("://") -> null
            else -> line
        }
        return decoded?.replace('\\', '/')
    }

    private fun oneLine(text: String): String = text.replace('\r', ' ').replace('\n', ' ').trim()
}