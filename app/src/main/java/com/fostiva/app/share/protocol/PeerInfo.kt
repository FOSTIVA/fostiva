package com.fostiva.app.share.protocol

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.fostiva.app.BuildConfig
import com.fostiva.app.share.ShareConfig
import com.fostiva.app.share.data.AnalysisVersions
import org.json.JSONObject

/** Identité technique d'un téléphone, échangée dans HELLO / HELLO_ACK (aucun secret). */
data class PeerInfo(
    val deviceName: String,
    val appVersionCode: Int,
    val appVersionName: String,
    val sdk: Int,
    val featuresVersion: Int,
    val djVersion: Int,
    val protocol: Int,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("dev", deviceName).put("avc", appVersionCode).put("avn", appVersionName)
        .put("sdk", sdk).put("fv", featuresVersion).put("dv", djVersion).put("pv", protocol)

    fun describe(): String =
        "$deviceName (app $appVersionName/$appVersionCode, Android SDK $sdk, analyses f=$featuresVersion dj=$djVersion, proto $protocol)"

    companion object {
        fun fromJson(json: JSONObject) = PeerInfo(
            deviceName = json.optString("dev", "Téléphone"),
            appVersionCode = json.optInt("avc"),
            appVersionName = json.optString("avn"),
            sdk = json.optInt("sdk"),
            featuresVersion = json.optInt("fv"),
            djVersion = json.optInt("dv"),
            protocol = json.optInt("pv"),
        )

        fun local(context: Context): PeerInfo {
            val userName = runCatching { Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()
            val fallback = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            return PeerInfo(
                deviceName = userName?.takeIf { it.isNotBlank() } ?: fallback,
                appVersionCode = BuildConfig.VERSION_CODE,
                appVersionName = BuildConfig.VERSION_NAME,
                sdk = Build.VERSION.SDK_INT,
                featuresVersion = AnalysisVersions.FEATURES,
                djVersion = AnalysisVersions.DJ,
                protocol = ShareConfig.PROTOCOL_VERSION,
            )
        }
    }
}