package com.fostiva.app.util

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Fostiva — Utilitaire : Permissions Android
 *
 * Centralise les vérifications de permissions pour éviter la duplication
 * et adapter les noms de permissions aux différentes versions d'Android.
 *
 * Android 13+ : READ_MEDIA_AUDIO remplace READ_EXTERNAL_STORAGE pour l'audio.
 * Android 12+ : BLUETOOTH_CONNECT remplace BLUETOOTH pour les appareils BT.
 *
 * Les demandes effectives sont faites dans les Composables via
 * `rememberPermissionState` (Accompanist) ou `ActivityResultLauncher`.
 * Ce helper ne fait que vérifier l'état courant.
 */
object PermissionHelper {

    // ── Audio / Stockage ─────────────────────────────────────────────

    /**
     * Permission de lecture des fichiers audio selon la version d'Android.
     * - API 33+ : [Manifest.permission.READ_MEDIA_AUDIO]
     * - API < 33 : [Manifest.permission.READ_EXTERNAL_STORAGE]
     */
    val AUDIO_PERMISSION: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    /**
     * True si l'application a la permission de lire les fichiers audio.
     */
    fun hasAudioPermission(context: Context): Boolean =
        hasPermission(context, AUDIO_PERMISSION)

    // ── Bluetooth ─────────────────────────────────────────────────────

    /**
     * Permission Bluetooth selon la version d'Android.
     * - API 31+ : [Manifest.permission.BLUETOOTH_CONNECT]
     * - API < 31 : [Manifest.permission.BLUETOOTH]
     */
    val BLUETOOTH_PERMISSION: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_CONNECT
        } else {
            @Suppress("DEPRECATION")
            Manifest.permission.BLUETOOTH
        }

    fun hasBluetoothPermission(context: Context): Boolean =
        hasPermission(context, BLUETOOTH_PERMISSION)

    // ── Notifications ─────────────────────────────────────────────────

    /**
     * Sur Android 13+, POST_NOTIFICATIONS est une permission runtime.
     * Sur les versions antérieures, elle est toujours accordée.
     */
    fun hasNotificationPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }

    // ── Wi-Fi / Réseau local ─────────────────────────────────────────

    /**
     * Permission runtime liée à la découverte réseau (enceintes Sonos / DLNA, mDNS / SSDP) — voir la
     * stratégie par version d'Android sur [WIFI_PERMISSION] / [hasWifiPermission].
     */
    val WIFI_PERMISSION: String
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> Manifest.permission.NEARBY_WIFI_DEVICES
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S        -> Manifest.permission.ACCESS_FINE_LOCATION
            else                                                  -> Manifest.permission.ACCESS_COARSE_LOCATION
        }

    /**
     * CORRECTIF (refonte Préférences) : cette vérification DOIT porter sur la même permission que celle
     * réellement demandée par MainActivity.requestWifiPermission() — sinon la page Autorisations affichait
     * « accordée » sur Android 12 (ACCESS_WIFI_STATE est toujours accordée) alors que la localisation
     * nécessaire à la découverte d'enceintes ne l'était pas, et le bouton « Accorder » n'avait plus d'effet.
     *   - API 33+     : NEARBY_WIFI_DEVICES
     *   - API 31-32   : ACCESS_FINE_LOCATION
     *   - API < 31    : ACCESS_COARSE_LOCATION
     */
    fun hasWifiPermission(context: Context): Boolean = hasPermission(context, WIFI_PERMISSION)

    // NOTE : l'« Accès à tous les fichiers » (MANAGE_EXTERNAL_STORAGE) a été SUPPRIMÉ de l'application : trop sensible pour les
    // antivirus (voir ApkUpdateChecker). La mise à jour passe par le sélecteur de fichiers d'Android, sans autorisation.

    // ── Récapitulatif ─────────────────────────────────────────────────

    /**
     * Retourne l'état de toutes les permissions pertinentes pour Fostiva.
     */
    data class PermissionsStatus(
        val audio: Boolean,
        val bluetooth: Boolean,
        val notifications: Boolean,
    ) {
        /** True si toutes les permissions requises sont accordées. */
        val allGranted: Boolean get() = audio
    }

    fun getStatus(context: Context) = PermissionsStatus(
        audio         = hasAudioPermission(context),
        bluetooth     = hasBluetoothPermission(context),
        notifications = hasNotificationPermission(context),
    )

    // ── Paramètres système ────────────────────────────────────────────

    /**
     * Retourne un [Intent] pour ouvrir les paramètres de l'application
     * dans les réglages système (quand l'utilisateur a coché "Ne plus demander").
     */
    fun openAppSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    // ── Interne ───────────────────────────────────────────────────────

    private fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}