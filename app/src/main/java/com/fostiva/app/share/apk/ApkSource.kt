package com.fostiva.app.share.apk

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.fostiva.app.share.log.ShareLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — Source de l'APK à partager (partage de l'application, sans Internet).
 *
 * ════════════════════════════════════════════════════════════════════
 * NOUVEAU FICHIER — tout ce qui touche au fichier APK est ici
 * ════════════════════════════════════════════════════════════════════
 * - [locate] : l'application lit SON PROPRE APK installé (`ApplicationInfo.sourceDir`). Aucune recherche
 *   dans Téléchargements, aucune permission de stockage. Fonctionne uniquement pour un APK « universel »
 *   (distribution directe) : une installation en plusieurs morceaux (splits, App Bundle) n'est pas
 *   réinstallable ailleurs → [Located.Unavailable].
 * - [ensureDownloadCopy] : copie l'APK dans Téléchargements/Fostiva/Fostiva.apk (MediaStore, sans permission
 *   à partir d'Android 10). Appelée à chaque démarrage : ne recopie que si l'APK installé a changé
 *   (mise à jour) ou si la copie a disparu. Ainsi l'APK reste toujours disponible, même si l'utilisateur
 *   vide son dossier Téléchargements (la copie est refaite au lancement suivant).
 * - [cacheCopy] : copie dans le cache interne, exposée via FileProvider, pour la feuille de partage Android
 *   (méthode A : Quick Share, Bluetooth, messageries…).
 *
 * LIMITE CONNUE (Android 11+) : après une désinstallation puis une réinstallation, l'ancien fichier de
 * Téléchargements/Fostiva n'appartient plus à la nouvelle installation : elle ne peut ni le lire ni
 * l'écraser et Android nomme la nouvelle copie « Fostiva (1).apk ». Supprimer le dossier Téléchargements/Fostiva
 * avant de réinstaller évite ce doublon (ce cas est écrit dans les logs).
 */
@Singleton
class ApkSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: ShareLog,
) {

    /** Résultat de la recherche de l'APK installé. */
    sealed interface Located {
        /** [signature] change à chaque nouvelle version installée (taille + date du fichier). */
        data class Ok(val file: File, val signature: String) : Located

        /** [technical] : détail FRANÇAIS réservé aux logs. */
        data class Unavailable(val technical: String) : Located
    }

    fun locate(): Located {
        val info = context.applicationInfo
        val splits = info.splitSourceDirs
        if (!splits.isNullOrEmpty()) {
            return Located.Unavailable("installation en plusieurs APK (${splits.size} split(s)) : base.apk seul n'est pas réinstallable")
        }
        val file = File(info.sourceDir)
        if (!file.isFile || !file.canRead()) {
            return Located.Unavailable("APK installé illisible : ${info.sourceDir} (existe=${file.exists()}, lisible=${file.canRead()})")
        }
        return Located.Ok(file, "${file.length()}-${file.lastModified()}")
    }

    // ── Méthode A : feuille de partage Android ──────────────────────────────────────────────────────

    /** Copie de l'APK dans le cache + URI FileProvider, ou null si l'APK n'est pas partageable. */
    suspend fun shareUri(): Uri? = withContext(Dispatchers.IO) {
        val located = locate() as? Located.Ok ?: return@withContext null
        val dir = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
        val target = File(dir, APK_FILE_NAME)
        val sigFile = File(dir, "$APK_FILE_NAME.sig")
        val upToDate = target.isFile && target.length() == located.file.length() &&
                sigFile.isFile && runCatching { sigFile.readText() }.getOrNull() == located.signature
        if (!upToDate) {
            val tmp = File(dir, "$APK_FILE_NAME.tmp")
            runCatching {
                FileInputStream(located.file).use { input -> tmp.outputStream().use { input.copyTo(it, COPY_BUFFER) } }
                if (target.exists()) target.delete()
                check(tmp.renameTo(target)) { "renommage impossible" }
                sigFile.writeText(located.signature)
                log.i("APK", "copie cache créée pour la feuille de partage (${target.length()} octets)")
            }.onFailure {
                tmp.delete()
                log.e("APK", "copie cache impossible : ${it.javaClass.simpleName} ${it.message}", it)
                return@withContext null
            }
        } else {
            log.i("APK", "copie cache déjà à jour (${target.length()} octets)")
        }
        runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target) }
            .onFailure { log.e("APK", "FileProvider.getUriForFile a échoué : ${it.message}", it) }
            .getOrNull()
    }

    // ── Copie dans Téléchargements/Fostiva ───────────────────────────────────────────────────────────

    /** À appeler au démarrage de l'application (hors thread principal). Silencieux : tout est écrit dans les logs. */
    suspend fun ensureDownloadCopy() = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 29) {
            log.i("APK", "copie dans Téléchargements ignorée : Android ${Build.VERSION.SDK_INT} < 10 (MediaStore.Downloads indisponible)")
            return@withContext
        }
        val located = when (val l = locate()) {
            is Located.Ok -> l
            is Located.Unavailable -> {
                log.w("APK", "copie dans Téléchargements impossible : ${l.technical}")
                return@withContext
            }
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val resolver = context.contentResolver
        runCatching {
            val existing = findDownloadEntry()
            val knownSignature = prefs.getString(KEY_SIGNATURE, null)
            if (existing != null && knownSignature == located.signature) {
                log.i("APK", "Téléchargements/Fostiva/$APK_FILE_NAME déjà à jour (signature=${located.signature})")
                return@runCatching
            }
            val created = existing == null
            val uri = existing ?: resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, APK_FILE_NAME)
                    put(MediaStore.Downloads.MIME_TYPE, APK_MIME)
                    put(MediaStore.Downloads.RELATIVE_PATH, RELATIVE_PATH)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                },
            ) ?: error("MediaStore.insert a renvoyé null")
            log.i(
                "APK",
                if (created) "copie de l'APK vers Téléchargements/Fostiva (nouvelle entrée)…"
                else "mise à jour de la copie dans Téléchargements/Fostiva (ancienne signature=$knownSignature → ${located.signature})…",
            )
            try {
                if (!created) resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 1) }, null, null)
                resolver.openOutputStream(uri, "wt")?.use { out ->
                    FileInputStream(located.file).use { it.copyTo(out, COPY_BUFFER) }
                } ?: error("openOutputStream a renvoyé null")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                if (created) runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            prefs.edit().putString(KEY_SIGNATURE, located.signature).apply()
            val finalName = displayNameOf(uri)
            if (finalName != null && finalName != APK_FILE_NAME) {
                log.w(
                    "APK",
                    "Android a renommé la copie en « $finalName » : un ancien $APK_FILE_NAME d'une précédente installation " +
                            "existe encore (non accessible). Supprimer le dossier Téléchargements/Fostiva puis relancer Fostiva.",
                )
            } else {
                log.i("APK", "copie terminée : Téléchargements/Fostiva/$APK_FILE_NAME (${located.file.length()} octets)")
            }
        }.onFailure { log.e("APK", "copie dans Téléchargements échouée : ${it.javaClass.simpleName} ${it.message}", it) }
    }

    /** Entrée MediaStore de NOTRE copie (Android 11+ ne montre que les fichiers de l'application sans permission). */
    @RequiresApi(29)
    private fun findDownloadEntry(): Uri? {
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?"
        val args = arrayOf(APK_FILE_NAME, RELATIVE_PATH_WITH_SLASH)
        context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)?.use { c ->
            if (c.moveToFirst()) return ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0))
        }
        return null
    }

    @RequiresApi(29)
    private fun displayNameOf(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    companion object {
        const val APK_FILE_NAME = "Fostiva.apk"
        const val APK_MIME = "application/vnd.android.package-archive"
        private const val CACHE_DIR = "apk_share"
        private const val PREFS = "fostiva_apk_copy"
        private const val KEY_SIGNATURE = "download_copy_signature"
        private const val COPY_BUFFER = 256 * 1024
        private val RELATIVE_PATH = "${Environment.DIRECTORY_DOWNLOADS}/Fostiva"
        private val RELATIVE_PATH_WITH_SLASH = "$RELATIVE_PATH/"
    }
}