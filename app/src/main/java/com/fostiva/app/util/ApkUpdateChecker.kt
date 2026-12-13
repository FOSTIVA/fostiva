package com.fostiva.app.util

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.fostiva.app.dj.util.DjLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Verdict de la vérification d'un fichier d'installation choisi par l'utilisateur. [fileName] = nom affiché par le sélecteur. */
sealed interface ApkInspectResult {
    val fileName: String

    /** Fostiva, plus récent que la version installée, signé avec la même clé : Android l'acceptera comme mise à jour. */
    data class NewerVersion(override val fileName: String, val versionName: String, val versionCode: Long) : ApkInspectResult

    /** Fostiva, mais pas plus récent que la version installée. */
    data class NotNewer(override val fileName: String, val versionName: String, val versionCode: Long) : ApkInspectResult

    /** Un autre paquet (une autre application). */
    data class NotFostiva(override val fileName: String, val packageName: String) : ApkInspectResult

    /** Fostiva, mais signé avec une AUTRE clé : Android refuserait l'installation par-dessus l'app actuelle. */
    data class WrongSignature(override val fileName: String, val versionName: String) : ApkInspectResult

    /** Fichier illisible (incomplet, pas un APK, signature illisible…). [detail] : cause technique, pour le journal. */
    data class Unreadable(override val fileName: String, val detail: String) : ApkInspectResult
}

/**
 * Fostiva — Vérification d'un fichier de mise à jour (APK) CHOISI PAR L'UTILISATEUR.
 *
 * RÉÉCRIT. Avant, Fostiva cherchait seul un APK dans le dossier Téléchargements à chaque démarrage, ce qui exigeait
 * l'autorisation « Accès à tous les fichiers » (MANAGE_EXTERNAL_STORAGE), puis lançait lui-même l'installation, ce qui exigeait
 * « Installer des applis inconnues » (REQUEST_INSTALL_PACKAGES). Ces deux autorisations, cumulées avec INTERNET, sont la
 * signature classique d'un logiciel malveillant installeur : les antivirus (Norton App Advisor…) les signalent, ce qui
 * effrayait inutilement l'utilisateur. Elles sont SUPPRIMÉES du manifeste.
 *
 * Nouveau fonctionnement, sans aucune autorisation supplémentaire :
 *  1. Préférences › Application › Mises à jour : l'utilisateur touche la ligne et choisit le fichier téléchargé dans le
 *     sélecteur de fichiers d'Android (accès accordé à CE SEUL fichier, le temps de la vérification) ;
 *  2. le fichier est copié dans le cache privé de l'app (supprimé aussitôt après), puis on vérifie, comme avant :
 *     a) même nom de paquet que l'app installée ; b) versionCode strictement supérieur ; c) MÊME signature (le nom du
 *     fichier n'a aucune importance : « fostiva(1).apk », « fostiva-1.2.3.apk »… sont reconnus à leur contenu) ;
 *  3. si tout est bon, on renvoie l'utilisateur vers ses fichiers ([openDownloadsIntent]) : il touche le fichier et confirme
 *     l'installation avec l'installateur d'Android. Fostiva n'installe rien lui-même.
 *
 * Fonctionne HORS LIGNE. Rien n'est envoyé nulle part. Chaque étape est écrite dans le journal commun (catégorie UPDATE).
 */
@Singleton
class ApkUpdateChecker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: DjLogger,
) {
    private val _result = MutableStateFlow<ApkInspectResult?>(null)

    /** Dernier verdict à afficher (null = rien à afficher ou déjà fermé). */
    val result: StateFlow<ApkInspectResult?> = _result.asStateFlow()

    /** Vérifie le fichier désigné par [uri] (renvoyé par le sélecteur de fichiers) et publie le verdict dans [result]. */
    suspend fun inspect(uri: Uri) {
        val name = displayName(uri)
        log.log(
            DjLogger.Category.UPDATE,
            "[APK] fichier choisi : « $name » (Android ${Build.VERSION.SDK_INT}, version installée ${AppVersion.NAME} / code ${AppVersion.CODE}) — vérification lancée.",
        )
        val verdict = runCatching { withContext(Dispatchers.IO) { verify(uri, name) } }
            .getOrElse {
                log.logError(DjLogger.Category.UPDATE, "[APK] ÉCHEC de la vérification de « $name » : ${it.javaClass.simpleName}: ${it.message}", it)
                ApkInspectResult.Unreadable(name, "${it.javaClass.simpleName}: ${it.message}")
            }
        log.log(DjLogger.Category.UPDATE, "[APK] verdict pour « $name » : $verdict")
        _result.value = verdict
    }

    /** Ferme la boîte de résultat. */
    fun dismiss(reason: String) {
        if (_result.value != null) log.log(DjLogger.Category.UPDATE, "[APK] boîte de résultat fermée — $reason.")
        _result.value = null
    }

    /** Ouvre l'application « Téléchargements » d'Android : l'utilisateur y touche le fichier pour lancer l'installation. */
    fun openDownloadsIntent(): Intent =
        Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun logAction(message: String) = log.log(DjLogger.Category.UPDATE, "[APK] $message")

    fun logActionWarn(message: String) = log.logWarn(DjLogger.Category.UPDATE, "[APK] $message")

    // ── Vérification (thread d'arrière-plan) ─────────────────────────────────────────────────────

    private fun verify(uri: Uri, name: String): ApkInspectResult {
        val pm = context.packageManager
        val dir = File(context.cacheDir, TEMP_DIR).apply { mkdirs() }
        // Reste d'une vérification interrompue (app tuée en cours de copie) : on nettoie avant de commencer.
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val temp = File(dir, "inspect.apk")
        try {
            val copied = copyToCache(uri, temp)
                ?: return ApkInspectResult.Unreadable(name, "copie impossible ou fichier trop volumineux (> ${MAX_APK_BYTES / (1024 * 1024)} Mo)")
            log.log(DjLogger.Category.UPDATE, "[APK] « $name » copié dans le cache privé : ${copied / 1024} Ko.")
            if (copied < MIN_APK_BYTES) {
                return ApkInspectResult.Unreadable(name, "fichier trop petit ($copied octets) : pas un vrai APK")
            }

            val info = runCatching { pm.getPackageArchiveInfo(temp.absolutePath, 0) }.getOrNull()
                ?: return ApkInspectResult.Unreadable(name, "manifeste illisible (téléchargement incomplet ou fichier qui n'est pas un APK)")
            val versionName = info.versionName ?: codeOf(info).toString()
            val code = codeOf(info)
            log.log(DjLogger.Category.UPDATE, "[APK] « $name » : paquet ${info.packageName}, version $versionName (code $code).")

            if (info.packageName != context.packageName) return ApkInspectResult.NotFostiva(name, info.packageName)
            if (code <= AppVersion.CODE.toLong()) return ApkInspectResult.NotNewer(name, versionName, code)

            // Signature : plus lent (l'APK est vérifié en entier), donc fait en dernier.
            val installedSigners = signerDigests(installedInfo(pm))
            val fileSigners = signerDigests(archiveInfoWithSigners(pm, temp))
            log.log(DjLogger.Category.UPDATE, "[APK] signataires : app installée=${installedSigners.size}, fichier=${fileSigners.size}.")
            return when {
                fileSigners.isEmpty() || installedSigners.isEmpty() ->
                    ApkInspectResult.Unreadable(name, "signature illisible (on ne propose rien sans pouvoir la vérifier)")
                fileSigners != installedSigners -> ApkInspectResult.WrongSignature(name, versionName)
                else -> ApkInspectResult.NewerVersion(name, versionName, code)
            }
        } finally {
            // Le fichier copié ne sert qu'à la vérification : toujours supprimé (il pèse plusieurs dizaines de Mo).
            runCatching { temp.delete() }
        }
    }

    /** Copie le contenu de [uri] dans [target] ; renvoie le nombre d'octets, ou null si illisible / trop gros. */
    private fun copyToCache(uri: Uri, target: File): Long? {
        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() ?: return null
        input.use { source ->
            target.outputStream().use { out ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                var total = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_APK_BYTES) return null
                    out.write(buffer, 0, read)
                }
                return total
            }
        }
    }

    private fun displayName(uri: Uri): String {
        val fromProvider = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return fromProvider?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "?"
    }

    private fun installedInfo(pm: PackageManager): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        }

    private fun archiveInfoWithSigners(pm: PackageManager, file: File): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
        }
    }.getOrNull()

    private fun codeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()

    /** Empreintes SHA-256 des certificats signataires courants (ensemble vide si illisibles). */
    private fun signerDigests(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        @Suppress("DEPRECATION")
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.signingInfo?.apkContentsSigners else info.signatures
        val sha = MessageDigest.getInstance("SHA-256")
        return signatures?.map { sig -> sha.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) } }?.toSet() ?: emptySet()
    }

    private companion object {
        /** Sous-dossier du cache privé où le fichier est copié le temps de la vérification. */
        const val TEMP_DIR = "update_check"
        /** En dessous, ce n'est pas un vrai APK (téléchargement vide ou page d'erreur renommée). */
        const val MIN_APK_BYTES = 1_000_000L
        /** Au-delà, on refuse de copier (protège le stockage du téléphone d'un fichier démesuré choisi par erreur). */
        const val MAX_APK_BYTES = 400L * 1024 * 1024
        const val COPY_BUFFER_BYTES = 64 * 1024
    }
}