package com.fostiva.app.share.model

import androidx.annotation.StringRes
import com.fostiva.app.R

/** Technique utilisée pour le lien Wi-Fi direct entre les deux téléphones. */
/** [label] : nom FRANÇAIS réservé aux logs ; [labelRes] : nom affiché (traduit). */
enum class ShareTransport(val code: String, val label: String, @StringRes val labelRes: Int) {
    HOTSPOT("h", "Hotspot local", R.string.share_transport_hotspot),
    WIFI_DIRECT("p", "Wi-Fi Direct", R.string.share_transport_wifi_direct),
    /** Aucun lien créé : les deux téléphones sont déjà sur le même réseau (Wi-Fi, ou point d'accès activé à la main). */
    LAN("n", "Même Wi-Fi", R.string.share_transport_lan);

    companion object {
        fun fromCode(code: String?): ShareTransport? = entries.firstOrNull { it.code == code }
    }
}