package com.fostiva.app.scanner

import android.content.Context
import com.fostiva.app.data.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Scanner : Lecteur de métadonnées enrichies
 *
 * Lit les métadonnées audio en deux passes :
 *   1. MediaStore (rapide, déjà disponible dans [Song])
 *   2. JAudioTagger en fallback ou complément pour les champs
 *      absents de MediaStore : genre fin, BPM tag, artwork embarqué,
 *      ISRC, année de sortie, commentaires, compositeur.
 *
 * Utilisé par [ScanDiffEngine] lors des INSERT et UPDATE pour enrichir
 * les entités avant persistance en base.
 *
 * JAudioTagger supporte : MP3 (ID3v1/v2), FLAC, OGG, MP4/AAC, WMA, AIFF.
 * Les formats non supportés lèvent une [CannotReadException] catchée
 * silencieusement — les champs manquants restent null.
 *
 * Note : Les appels JAudioTagger sont bloquants (I/O disque). Toujours
 * invoquer depuis un dispatcher IO ou Default, jamais depuis le Main thread.
 */
@Singleton
class MetadataReader @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /**
     * Métadonnées enrichies extraites d'un fichier audio.
     *
     * @param genre         Genre ID3 complet (ex : "Afrobeat", "Jazz-Fostiva").
     * @param bpmTag        BPM écrit dans le tag (distinct du BPM calculé par TarsosDSP).
     * @param isrc          Code ISRC si présent dans le tag.
     * @param year          Année de sortie (4 chiffres ou null).
     * @param composer      Compositeur(s).
     * @param comment       Commentaire libre du tag.
     * @param hasEmbeddedArtwork  True si un tag APIC/PICTURE est présent.
     */
    data class RichMetadata(
        val genre              : String? = null,
        val bpmTag             : Float?  = null,
        val isrc               : String? = null,
        val year               : Int?    = null,
        val composer           : String? = null,
        val comment            : String? = null,
        val hasEmbeddedArtwork : Boolean = false,
    )

    // ── API publique ──────────────────────────────────────────────────

    /**
     * Lit les métadonnées enrichies du fichier désigné par [filePath].
     *
     * @param filePath  Chemin absolu vers le fichier audio.
     * @return          [RichMetadata] avec les champs disponibles, jamais null.
     *                  En cas d'erreur I/O ou de format non supporté, retourne
     *                  un objet vide (tous champs null / false).
     */
    fun read(filePath: String): RichMetadata {
        val file = File(filePath)
        if (!file.exists() || !file.canRead()) {
            Timber.w("MetadataReader : fichier inaccessible — $filePath")
            return RichMetadata()
        }

        return try {
            readWithJAudioTagger(file)
        } catch (e: Exception) {
            Timber.d(e, "MetadataReader : JAudioTagger échoué pour $filePath — métadonnées partielles")
            RichMetadata()
        }
    }

    /**
     * Variante pratique qui prend directement un [Song] domaine.
     */
    fun read(song: Song): RichMetadata = read(song.filePath)

    // ── Lecture JAudioTagger ──────────────────────────────────────────

    private fun readWithJAudioTagger(file: File): RichMetadata {
        // AudioFileIO.read() est bloquant — appeler sur IO dispatcher.
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tag
            ?: return RichMetadata()  // Pas de tag du tout

        val genre   = tag.safeGet(FieldKey.GENRE)
        val bpmStr  = tag.safeGet(FieldKey.BPM)
        val isrc    = tag.safeGet(FieldKey.ISRC)
        val yearStr = tag.safeGet(FieldKey.YEAR)
        val composer = tag.safeGet(FieldKey.COMPOSER)
        val comment  = tag.safeGet(FieldKey.COMMENT)

        // Détecter l'artwork embarqué sans l'extraire (extraction = ArtworkExtractor)
        val hasEmbeddedArtwork = try {
            tag.artworkList?.isNotEmpty() == true
        } catch (_: Exception) {
            false
        }

        return RichMetadata(
            genre              = genre?.takeIf { it.isNotBlank() },
            bpmTag             = bpmStr?.toFloatOrNull(),
            isrc               = isrc?.takeIf { it.isNotBlank() },
            year               = yearStr?.trimToYear(),
            composer           = composer?.takeIf { it.isNotBlank() },
            comment            = comment?.takeIf { it.isNotBlank() },
            hasEmbeddedArtwork = hasEmbeddedArtwork,
        )
    }

    // ── Helpers ───────────────────────────────────────────────────────

    /**
     * Lit un champ tag sans lever d'exception si le champ est absent ou vide.
     */
    private fun org.jaudiotagger.tag.Tag.safeGet(key: FieldKey): String? =
        try { getFirst(key)?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }

    /**
     * Extrait l'année sur 4 chiffres depuis des strings comme "2019", "2019-05-21",
     * ou "19" (interprété tel quel si < 4 chiffres).
     */
    private fun String.trimToYear(): Int? {
        val cleaned = trim()
        // Format ISO : "2019-05-21" → "2019"
        val fourDigit = Regex("""\b(19|20)\d{2}\b""").find(cleaned)?.value
        return fourDigit?.toIntOrNull()
    }
}
