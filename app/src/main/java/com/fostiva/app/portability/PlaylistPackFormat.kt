package com.fostiva.app.portability

import com.fostiva.app.R
import com.fostiva.app.i18n.UiText
import com.fostiva.app.share.model.ShareException
import com.fostiva.app.share.protocol.ManifestEntry
import org.json.JSONArray
import org.json.JSONObject

/** Avancement d'un export / import, affiché dans la boîte de progression (total = 0 → indéterminé). */
data class PortProgress(val label: UiText, val done: Int, val total: Int)

/**
 * Fostiva — Format du « pack de playlist » (.zip) : un seul fichier autonome qui permet à quelqu'un qui n'a
 * AUCUN des morceaux de recevoir la playlist complète.
 *
 * Contenu de l'archive, dans cet ordre (le manifeste est volontairement en premier : l'import le lit sans
 * parcourir tout l'archive) :
 *
 *   fostiva-playlist.json   manifeste lisible (JSON indenté) : nom, date, et pour chaque titre ses étiquettes,
 *                          sa durée, sa taille et son SHA-256 — format structuré, courant et lisible par
 *                          machine, au sens de l'article 20 du RGPD (droit à la portabilité).
 *   playlist.m3u8          la même playlist en M3U standard (chemins `tracks/…`) : utilisable telle quelle dans
 *                          n'importe quel autre lecteur après décompression.
 *   analysis/NNN.json      (optionnel, avant chaque titre) analyses IA du titre, au format opaque déjà utilisé
 *                          par le partage téléphone à téléphone — évite au destinataire de tout ré-analyser.
 *   tracks/NNN - … .ext    les fichiers audio, non recompressés.
 *
 * Réutilise [ManifestEntry] du partage : mêmes champs, donc le dédoublonnage du partage
 * ([com.fostiva.app.share.data.DuplicateFinder]) s'applique tel quel.
 */
object PlaylistPackFormat {

    const val FORMAT = "fostiva-playlist"
    const val VERSION = 1

    const val MANIFEST_NAME = "fostiva-playlist.json"
    const val M3U_NAME = "playlist.m3u8"
    const val TRACKS_DIR = "tracks/"
    const val ANALYSIS_DIR = "analysis/"

    /** Garde-fous contre une archive hostile ou corrompue. */
    const val MAX_TRACKS = 20_000
    const val MAX_MANIFEST_BYTES = 32L * 1024 * 1024
    const val MAX_ANALYSIS_BYTES = 16L * 1024 * 1024

    /** [file] et [analysisFile] sont des noms d'entrées dans l'archive (jamais utilisés comme chemins disque). */
    class PackTrack(val entry: ManifestEntry, val file: String, val analysisFile: String)

    class PackManifest(val name: String, val exportedAt: Long, val tracks: List<PackTrack>)

    fun manifestJson(manifest: PackManifest): String {
        val array = JSONArray()
        manifest.tracks.forEach { t ->
            val e = t.entry
            array.put(
                JSONObject()
                    .put("title", e.title)
                    .put("artist", e.artist)
                    .put("album", e.album)
                    .put("durationMs", e.durationMs)
                    .put("sizeBytes", e.sizeBytes)
                    .put("sha256", e.sha256)
                    .put("ext", e.ext)
                    .put("file", t.file)
                    .put("analysis", t.analysisFile)
            )
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("app", "Fostiva")
            .put("name", manifest.name)
            .put("exportedAt", manifest.exportedAt)
            .put("trackCount", array.length())
            .put("tracks", array)
            .toString(2)
    }

    /** @throws ShareException si ce n'est pas un pack Fostiva, s'il est trop récent ou illisible. */
    fun parseManifest(text: String): PackManifest {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw ShareException(UiText.res(R.string.port_err_manifest_unreadable), "JSON invalide: ${e.message}", e)
        }
        if (root.optString("format") != FORMAT) {
            throw ShareException(
                UiText.res(R.string.port_err_not_a_pack),
                "format='${root.optString("format")}' (attendu '$FORMAT')",
            )
        }
        val version = root.optInt("version", 0)
        if (version < 1 || version > VERSION) {
            throw ShareException(
                UiText.res(R.string.port_err_pack_newer),
                "version=$version (supportée: $VERSION)",
            )
        }
        val array = root.optJSONArray("tracks")
            ?: throw ShareException(UiText.res(R.string.port_err_manifest_empty), "champ 'tracks' absent")
        if (array.length() > MAX_TRACKS) {
            throw ShareException(UiText.res(R.string.port_err_too_many), "${array.length()} titres > $MAX_TRACKS")
        }
        val tracks = (0 until array.length()).map { k ->
            val o = array.getJSONObject(k)
            val ext = o.optString("ext").lowercase().filter { it.isLetterOrDigit() }.take(5).ifEmpty { "mp3" }
            PackTrack(
                entry = ManifestEntry(
                    index = k,
                    title = o.optString("title"),
                    artist = o.optString("artist"),
                    album = o.optString("album"),
                    sizeBytes = o.getLong("sizeBytes"),
                    durationMs = o.optLong("durationMs"),
                    sha256 = o.getString("sha256").lowercase(),
                    ext = ext,
                ),
                file = o.getString("file"),
                analysisFile = o.optString("analysis"),
            )
        }
        return PackManifest(root.optString("name"), root.optLong("exportedAt"), tracks)
    }

    /** `tracks/003 - Artiste - Titre.mp3` ([position] commence à 1, [width] = nombre de chiffres). */
    fun trackFileName(position: Int, artist: String, title: String, ext: String, width: Int): String {
        val base = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" - ").ifBlank { "titre" }
        return "$TRACKS_DIR${position.toString().padStart(width, '0')} - ${sanitize(base)}.$ext"
    }

    fun analysisFileName(position: Int, width: Int): String =
        "$ANALYSIS_DIR${position.toString().padStart(width, '0')}.json"

    /** Nom de fichier sûr : sans séparateurs, caractères réservés ni caractères de contrôle. */
    fun sanitize(name: String, max: Int = 80): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(max).trim()
}