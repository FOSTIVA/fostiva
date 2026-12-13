package com.fostiva.app.share.link

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/** Ce qui doit être en place avant de créer ou rejoindre un lien Wi-Fi. */
enum class Requirement { PERMISSION, WIFI_OFF, LOCATION_OFF }

/**
 * Comme dans JamSync : localisation précise + (Android 13+) « appareils à proximité » + localisation du
 * téléphone ACTIVÉE, sur toutes les versions. Android s'en sert pour scanner le Wi-Fi (trouver le hotspot /
 * groupe de l'autre téléphone), même si l'app ne vous localise jamais.
 */
object SharePrerequisites {

    fun requiredPermissions(): List<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }

    fun missingPermissions(context: Context): List<String> =
        requiredPermissions().filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }

    fun isLocationEnabled(context: Context): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return LocationManagerCompat.isLocationEnabled(lm)
    }

    fun missing(context: Context): List<Requirement> {
        val list = ArrayList<Requirement>()
        if (missingPermissions(context).isNotEmpty()) list.add(Requirement.PERMISSION)
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifi != null && !wifi.isWifiEnabled) list.add(Requirement.WIFI_OFF)
        if (!isLocationEnabled(context)) list.add(Requirement.LOCATION_OFF)
        return list
    }

    fun describe(context: Context): String {
        val missing = missing(context)
        return if (missing.isEmpty()) "OK" else missing.joinToString { it.name }
    }
}