package com.fostiva.app.share.transfer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import androidx.core.content.ContextCompat
import com.fostiva.app.BuildConfig
import com.fostiva.app.share.link.LocalAddressFinder
import com.fostiva.app.share.link.SharePrerequisites
import com.fostiva.app.share.log.ShareLog
import com.fostiva.app.share.nfc.NfcPreferredService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Écrit en début de session tout le contexte utile au débogage (modèle, Android, Wi-Fi, permissions, localisation, NFC, espace libre). */
class SessionContextLogger @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: ShareLog,
) {
    @Suppress("DEPRECATION")
    fun log(role: String) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val free = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(-1L)
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = runCatching { cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) } }.getOrNull()
        val defaultNet = listOfNotNull(
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) "WIFI" else null,
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) "DONNÉES_MOBILES" else null,
        ).ifEmpty { listOf("aucun") }
        fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        val nearby = if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.NEARBY_WIFI_DEVICES).toString() else "n/a"
        log.i(
            "CONTEXT",
            "rôle=$role · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · " +
                    "app ${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE} · wifi=${wifi?.isWifiEnabled} · nfc=${NfcPreferredService.status(context)} · " +
                    "permissions: localisation précise=${granted(Manifest.permission.ACCESS_FINE_LOCATION)} appareils à proximité=$nearby · " +
                    "localisation du téléphone activée=${SharePrerequisites.isLocationEnabled(context)} · " +
                    "capacités Wi-Fi: 5GHz=${runCatching { wifi?.is5GHzBandSupported }.getOrNull()} P2P=${runCatching { wifi?.isP2pSupported }.getOrNull()} · " +
                    "économiseur de batterie=${power?.isPowerSaveMode} · optimisation batterie ignorée=${power?.isIgnoringBatteryOptimizations(context.packageName)} · réseau par défaut=$defaultNet · " +
                    "prérequis manquants=${SharePrerequisites.describe(context)} · espace libre=${free}o · adresses locales=${LocalAddressFinder.describeAll()}",
        )
    }
}