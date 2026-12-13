package com.fostiva.app.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Rapport de support : journaux des 3 derniers jours + e-mail prérempli.
 *
 * NOUVEAU FICHIER (Préférences › Aide et diagnostic). Réutilise le fichier de log commun ([DjLogger]) : AUCUN format nouveau,
 * le fichier joint est exactement celui que l'éditeur lit déjà aujourd'hui (une session = un `log-<horodatage>.txt`).
 *
 * Fonctionnement : les fichiers modifiés dans les 3 derniers jours ([DjLogger.SUPPORT_WINDOW_MS]) sont compressés dans UNE
 * archive ZIP du cache de l'application, jointe à un e-mail adressé à [LegalIdentity.CONTACT_EMAIL] via le client e-mail
 * de l'utilisateur (FileProvider). RIEN n'est envoyé automatiquement : l'utilisateur relit et envoie lui-même le message.
 *
 * PLAFOND : l'archive ne dépasse jamais [MAX_UNCOMPRESSED_BYTES] de texte non compressé (≈ quelques Mo une fois zippé,
 * bien en dessous de la limite de pièce jointe des messageries) ; si besoin, les fichiers les plus anciens sont omis
 * (la mention est écrite dans le log).
 */
@Singleton
class DiagnosticReport @Inject constructor(
    @ApplicationContext private val context: Context,
    private val djLogger: DjLogger,
) {

    /** Résumé affiché dans la page : nombre de fichiers et taille cumulée des journaux des 3 derniers jours. */
    data class Stats(val fileCount: Int, val totalBytes: Long)

    fun recentStats(): Stats {
        val files = djLogger.recentLogFiles()
        return Stats(files.size, files.sumOf { it.length() })
    }

    /**
     * Construit l'archive ZIP (hors thread principal). Retourne null si elle n'a pas pu être créée (erreur écrite dans le log).
     * Les anciennes archives du dossier de cache sont supprimées au passage : une seule archive à la fois.
     */
    suspend fun buildArchive(): File? = withContext(Dispatchers.IO) {
        try {
            val dir = File(context.cacheDir, DIR_NAME).apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val archive = File(dir, "fostiva-logs-$stamp.zip")

            // Du plus récent au plus ancien : si le plafond est atteint, ce sont les plus anciens qui sont omis.
            val newestFirst = djLogger.recentLogFiles().sortedByDescending { it.name }
            var budget = MAX_UNCOMPRESSED_BYTES
            val kept = mutableListOf<File>()
            var omitted = 0
            for (f in newestFirst) {
                if (f.length() <= budget) { kept += f; budget -= f.length() } else omitted++
            }
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                kept.sortedBy { it.name }.forEach { f ->
                    zip.putNextEntry(ZipEntry(f.name))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            djLogger.log(
                DjLogger.Category.DIAGNOSTIC,
                "Rapport de support préparé : ${kept.size} fichier(s) de log (${newestFirst.size} dans la fenêtre de 3 jours, $omitted omis pour taille) → " +
                        "${archive.name} (${archive.length()} octets).",
            )
            archive
        } catch (t: Throwable) {
            djLogger.logError(DjLogger.Category.DIAGNOSTIC, "Impossible de préparer l'archive des journaux", t)
            null
        }
    }

    /**
     * Intent d'envoi : e-mail à [LegalIdentity.CONTACT_EMAIL] avec [subject], [body] (zone à compléter + infos techniques)
     * et l'archive en pièce jointe. `message/rfc822` : seules les applications de messagerie sont proposées.
     */
    fun buildMailIntent(archive: File, subject: String, body: String, chooserTitle: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", archive)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "message/rfc822"
            putExtra(Intent.EXTRA_EMAIL, arrayOf(LegalIdentity.CONTACT_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(archive.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, chooserTitle)
    }

    companion object {
        private const val DIR_NAME = "diagnostic"
        /** Plafond de texte non compressé joint au rapport (100 Mo). */
        private const val MAX_UNCOMPRESSED_BYTES = 100L * 1024 * 1024
    }
}