package com.fostiva.app.portability

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Fostiva — Formats de playlist TEXTE : M3U/M3U8 ([M3uCodec]), PLS et XSPF (fonctions pures, sans Android).
 *
 *  - M3U8 : défaut (UTF-8, universel).
 *  - PLS  : format INI (`File1=`, `Title1=`, `Length1=`) — Winamp, VLC, beaucoup de lecteurs réseau.
 *  - XSPF : XML (métadonnées riches : titre, artiste, album, durée en ms) — VLC, Strawberry, Clementine.
 *
 * Tous produisent la même structure [M3uCodec.Item] : l'import (correspondance avec la bibliothèque) ne dépend
 * donc pas du format. Le XSPF est lu SANS analyseur XML (expressions régulières + décodage des entités) : aucune
 * résolution d'entité externe n'est possible, donc pas de faille XXE sur un fichier reçu d'un tiers.
 */
object PlaylistTextCodec {

    enum class Kind { M3U, PLS, XSPF }

    private val OPTS = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    private val TRACK = Regex("<track\\b[^>]*>(.*?)</track>", OPTS)
    private val CDATA = Regex("<!\\[CDATA\\[(.*?)]]>", RegexOption.DOT_MATCHES_ALL)
    private val PLS_LINE = Regex("^(file|title|length)(\\d+)\\s*=(.*)$", RegexOption.IGNORE_CASE)

    // ── Détection + lecture ───────────────────────────────────────────────────

    fun detect(text: String): Kind {
        val head = text.removePrefix("\uFEFF").trimStart().take(512).lowercase()
        return when {
            head.startsWith("<?xml") || head.startsWith("<playlist") -> Kind.XSPF
            head.startsWith("[playlist]") -> Kind.PLS
            else -> Kind.M3U
        }
    }

    fun parse(text: String): Pair<Kind, M3uCodec.Parsed> {
        val kind = detect(text)
        val parsed = when (kind) {
            Kind.M3U -> M3uCodec.parse(text)
            Kind.PLS -> parsePls(text)
            Kind.XSPF -> parseXspf(text)
        }
        return kind to parsed
    }

    // ── Écriture ──────────────────────────────────────────────────────────────

    fun build(kind: Kind, name: String, items: List<M3uCodec.Item>): String = when (kind) {
        Kind.M3U -> M3uCodec.build(name, items)
        Kind.PLS -> buildPls(items)
        Kind.XSPF -> buildXspf(name, items)
    }

    // ── PLS ───────────────────────────────────────────────────────────────────

    private class PlsEntry(var file: String? = null, var title: String = "", var length: Int = M3uCodec.UNKNOWN_DURATION)

    fun parsePls(text: String): M3uCodec.Parsed {
        val entries = java.util.TreeMap<Int, PlsEntry>()
        for (raw in text.removePrefix("\uFEFF").split('\n', '\r')) {
            val m = PLS_LINE.find(raw.trim()) ?: continue
            val index = m.groupValues[2].toIntOrNull() ?: continue
            val value = m.groupValues[3].trim()
            val entry = entries.getOrPut(index) { PlsEntry() }
            when (m.groupValues[1].lowercase()) {
                "file" -> entry.file = value
                "title" -> entry.title = value
                "length" -> entry.length = value.toIntOrNull()?.takeIf { it > 0 } ?: M3uCodec.UNKNOWN_DURATION
            }
        }
        var ignored = 0
        val items = ArrayList<M3uCodec.Item>()
        for (e in entries.values) {
            val path = e.file?.let { M3uCodec.decodePath(it) }
            if (path == null) ignored++ else items += M3uCodec.toItem(path, e.title, e.length, "", "")
        }
        return M3uCodec.Parsed(null, items, ignored)
    }

    private fun buildPls(items: List<M3uCodec.Item>): String = buildString {
        appendLine("[playlist]")
        items.forEachIndexed { i, item ->
            val n = i + 1
            val text = if (item.artist.isBlank()) item.title else "${item.artist} - ${item.title}"
            appendLine("File$n=${item.path}")
            appendLine("Title$n=${text.replace('\r', ' ').replace('\n', ' ').trim()}")
            appendLine("Length$n=${item.durationSecs}")
        }
        appendLine("NumberOfEntries=${items.size}")
        appendLine("Version=2")
    }

    // ── XSPF ──────────────────────────────────────────────────────────────────

    fun parseXspf(text: String): M3uCodec.Parsed {
        val body = text.removePrefix("\uFEFF")
        val name = tag(body.substringBefore("<track", body), "title")?.ifEmpty { null }
        var ignored = 0
        val items = ArrayList<M3uCodec.Item>()
        for (m in TRACK.findAll(body)) {
            val block = m.groupValues[1]
            val location = tag(block, "location")
            val path = location?.let { decodeLocation(it) }
            if (path == null) {
                ignored++
                continue
            }
            val artist = tag(block, "creator").orEmpty()
            val album = tag(block, "album").orEmpty()
            val title = tag(block, "title").orEmpty().ifBlank { M3uCodec.stem(M3uCodec.baseName(path)) }
            val secs = tag(block, "duration")?.toLongOrNull()?.let { (it / 1000).toInt() }?.takeIf { it > 0 }
                ?: M3uCodec.UNKNOWN_DURATION
            val label = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" - ")
            items += M3uCodec.Item(path, title, artist, album, secs, label)
        }
        return M3uCodec.Parsed(name, items, ignored)
    }

    private fun buildXspf(name: String, items: List<M3uCodec.Item>): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<playlist version="1" xmlns="http://xspf.org/ns/0/">""")
        appendLine("  <title>${escape(name)}</title>")
        appendLine("  <creator>Fostiva</creator>")
        appendLine("  <trackList>")
        items.forEach { item ->
            appendLine("    <track>")
            appendLine("      <location>${escape(encodePath(item.path))}</location>")
            appendLine("      <title>${escape(item.title)}</title>")
            if (item.artist.isNotBlank()) appendLine("      <creator>${escape(item.artist)}</creator>")
            if (item.album.isNotBlank()) appendLine("      <album>${escape(item.album)}</album>")
            if (item.durationSecs > 0) appendLine("      <duration>${item.durationSecs * 1000L}</duration>")
            appendLine("    </track>")
        }
        appendLine("  </trackList>")
        appendLine("</playlist>")
    }

    private fun tag(block: String, name: String): String? =
        Regex("<$name\\b[^>]*>(.*?)</$name>", OPTS).find(block)?.groupValues?.get(1)?.let { unescape(it) }?.trim()

    /** Un `location` XSPF est une URI : `file://` décodé, chemin relatif décodé, autres schémas (http…) refusés. */
    private fun decodeLocation(location: String): String? {
        if (location.contains("://") && !location.startsWith("file://", ignoreCase = true)) return null
        val stripped = if (location.startsWith("file://", ignoreCase = true)) location.substring(7) else location
        val decoded = runCatching { URLDecoder.decode(stripped.replace("+", "%2B"), "UTF-8") }.getOrDefault(stripped)
        return decoded.replace('\\', '/').ifBlank { null }
    }

    private fun encodePath(path: String): String =
        path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    private fun unescape(raw: String): String {
        val noCdata = CDATA.replace(raw) { it.groupValues[1].replace("&", "&amp;") }
        return noCdata
            .replace(Regex("&#x([0-9a-fA-F]+);")) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
            .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&amp;", "&")
    }
}