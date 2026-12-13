package com.fostiva.app.share

import android.os.Build

/**
 * Fostiva — Partage de musique entre deux téléphones : constantes centralisées.
 *
 * Tout ce qui est « réglage » du module se trouve ici (aucune valeur magique ailleurs) pour qu'un
 * test ou un ajustement après lecture des logs ne demande de toucher qu'un seul fichier.
 */
object ShareConfig {
    /** Domaine GitHub Pages hébergeant assetlinks.json + la page de secours ouverte si Fostiva n'est pas installé. */
    // TODO(fostiva) : adresse PROVISOIRE (fostiva.com). À préciser quand le site sera en ligne :
    //   - page de secours ouverte sans l'app : https://<LINK_HOST><LINK_PATH> (installation de l'APK)
    //   - fichier /.well-known/assetlinks.json sur ce même domaine (App Links)
    //   Si LINK_HOST change : mettre à jour AUSSI les deux android:host de AndroidManifest.xml.
    const val LINK_HOST = "fostiva.com"
    const val LINK_PATH = "/r"
    const val LINK_BASE = "https://$LINK_HOST$LINK_PATH"

    const val PROTOCOL_VERSION = 1

    /** AID de l'application NFC Forum Type 4 Tag (émulation de tag NDEF). */
    const val NFC_AID = "D2760000850101"

    /** Android 10 (API 29) minimum : WifiNetworkSpecifier + WifiP2pConfig.Builder. */
    const val MIN_SDK = 29

    const val CHUNK_SIZE = 64 * 1024
    const val MAX_FRAME_BYTES = 2 * 1024 * 1024
    const val MAX_PLAIN_FRAME_BYTES = 64 * 1024
    const val MANIFEST_PART_SIZE = 150

    /** Durée de validité d'un QR/NFC côté émetteur (le serveur se ferme ensuite). */
    const val SESSION_TTL_MS = 10 * 60 * 1000L
    /** Durée du partage de titres par navigateur (« Sans Fostiva ») : plus longue, car il peut y avoir beaucoup de fichiers à télécharger. */
    const val WEB_SONGS_TTL_MS = 30 * 60 * 1000L
    const val EMITTER_LINK_TIMEOUT_MS = 15_000L
    /** Le système peut mettre 7 à 17 s à repérer le hotspot (constaté dans les logs) : marge confortable. */
    const val RECEIVER_JOIN_TIMEOUT_MS = 30_000L
    /** Attente maximale quand l'utilisateur doit rejoindre le Wi-Fi à la main (réglages Android). */
    const val MANUAL_WAIT_MS = 120_000L
    const val CONNECT_WINDOW_MS = 25_000L
    const val CONNECT_ATTEMPT_TIMEOUT_MS = 2_500
    /** Essai de connexion directe quand les deux téléphones sont déjà sur le même Wi-Fi. */
    const val LAN_CONNECT_TIMEOUT_MS = 2_500
    const val SOCKET_IDLE_TIMEOUT_MS = 45_000
    /** Aucune donnée échangée pendant ce délai en plein transfert → on ferme la connexion (une écriture bloquée n'a pas de délai propre). */
    const val STALL_TIMEOUT_MS = 25_000L
    const val ACCEPT_WAIT_TIMEOUT_MS = 5 * 60 * 1000L
    const val SCAN_WAIT_TIMEOUT_MS = 180_000L

    /** Dossier de réception (MediaStore, relatif au stockage principal). */
    const val RECEIVE_DIR = "Music/Fostiva/Reçus"
    const val FREE_SPACE_MARGIN_BYTES = 64L * 1024 * 1024

    const val NOTIFICATION_CHANNEL_ID = "fostiva_share"
    const val NOTIFICATION_ID = 7301

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= MIN_SDK
}