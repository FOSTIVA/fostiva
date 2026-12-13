package com.fostiva.app.dj.util

import android.content.Context
import com.fostiva.app.BuildConfig
import com.fostiva.app.dj.analysis.DjModelConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — DJ IA : logging structuré TRÈS détaillé, vers fichier + Logcat (voir
 * discussion — "je souhaite tout les détails possibles").
 *
 * Un fichier par session d'app : logs/log-[horodatage].txt, dans le dossier de
 * fichiers externes de l'app. Écrivain persistant (BufferedWriter ouvert une seule
 * fois, flush après chaque ligne) plutôt que ré-ouvrir le fichier à chaque appel —
 * nécessaire maintenant que le volume de logs est beaucoup plus élevé (catégorie
 * DATABASE en particulier). Les fichiers de plus d'une semaine sont supprimés
 * automatiquement au démarrage.
 */
@Singleton
class DjLogger @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    enum class Category {
        EXTRACTION, INDEX, WORLDMODEL, PLANNER, RANKING, TRANSITION, PERSONALIZATION,
        SESSION, EVENT, DATABASE, PLAYBACK,
        // CORRECTIF (voir discussion — "bpm=0.0 pour tous les morceaux") : catégorie dédiée
        // pour ShuffleAnalysisWorker/AudioFeatureExtractor (calcul bpm/tonalité "maison").
        // Avant ce correctif, ce worker ne loguait qu'avec Timber (donc invisible dans le
        // fichier de log détaillé) — la catégorie EXTRACTION seule (DjDeepAnalysisWorker) ne
        // pouvait donc montrer QUE la lecture (toujours à 0/null), jamais la cause réelle.
        SHUFFLE,
        // PAGE STATISTIQUES — toutes les requêtes d'agrégation (StatsRepository),
        // le scoring de cartes (StatCardScorer) et le partage d'image
        // (ShareImageComposer) journalisent ici, pour diagnostiquer facilement un
        // écran vide/lent sans avoir à recouper plusieurs catégories.
        STATS,
        // AJOUT (voir discussion — diffusion Sonos) : catégorie dédiée à la découverte réseau
        // et à la diffusion vers les enceintes (SpeakerDiscoveryService, LocalHttpServer,
        // UPnPController, CastBridge). Ces classes écrivaient auparavant vers des Toast
        // (perdus dès que l'app passe en arrière-plan) ou vers un fichier séparé — tout part
        // maintenant dans le même fichier de session que le DJ IA, pour pouvoir corréler
        // facilement une action de cast avec ce qui se passait côté lecture/DJ IA au même
        // horodatage.
        CAST,
        // AJOUT (voir discussion — égaliseur logiciel + file d'attente + DJ IA prédictif) :
        // EQUALIZER = réglages EQ, configuration du pipeline audio, mesures crête/RMS
        // avant/après (preuve que l'EQ agit), rendu Sonos/UPnP ; QUEUE = chaque mutation
        // de la file (ajout, retrait, déplacement, next/previous, changement de mode) avec
        // un instantané complet de la file après l'opération.
        EQUALIZER,
        QUEUE,
        // AJOUT (partage de musique entre deux téléphones : QR/NFC + Wi-Fi direct) : SHARE =
        // toute la chaîne — jeton, lien Wi-Fi (hotspot / Wi-Fi Direct), NFC, poignée de main
        // chiffrée, manifeste, dédoublonnage, transfert, import des analyses IA. Chaque ligne
        // porte l'identifiant de session [sid], IDENTIQUE dans les logs des deux téléphones.
        SHARE,
        // AJOUT (voir discussion — minuteur d'arrêt) : TIMER = tout le cycle de vie du minuteur
        // (ouverture de la page, choix des valeurs, démarrage, décompte, annulation, expiration,
        // ordre de pause envoyé au service + vérification de l'état après la pause). Un seul
        // fichier de session : on peut donc voir ce que faisait la lecture/le cast au moment
        // exact où la musique a été coupée.
        TIMER,
        // AJOUT (voir discussion — barre d'actions de la page Lecture + bouton Notube) : UI =
        // interactions de l'écran Lecture qui ne relèvent d'aucun autre module (ordre des boutons
        // de la barre du haut, clics, disclaimer Notube, ouverture du navigateur — seul point
        // de l'app qui sort du principe 100 % hors-ligne, donc à tracer précisément).
        UI,
        // AJOUT (voir discussion — portabilité RGPD des playlists) : PORT = export / import de playlists :
        // M3U seul ou pack ZIP (manifeste, musiques, analyses IA). Chaque opération porte un identifiant
        // court [op] ; on y trouve le détail des correspondances M3U (par chemin, nom de fichier, titre +
        // artiste + durée), le dédoublonnage, la copie des fichiers (SHA-256 vérifié) et le bilan final.
        PORT,
        // AJOUT (voir discussion — modification des métadonnées) : TAGS = toute l'édition de tags,
        // pochette, nom de fichier et dossier : ouverture de l'éditeur, valeurs avant/après, demande
        // d'autorisation système (createWriteRequest), copie de travail, écriture JAudioTagger,
        // relecture de vérification, mise à jour de la base, renommage/déplacement MediaStore,
        // rafraîchissement de la file de lecture, file d'attente du morceau en cours de lecture.
        TAGS,
        // AJOUT (voir discussion — widget écran d'accueil) : WIDGET = tout le cycle de vie du widget
        // (APPWIDGET_UPDATE au démarrage / après mise à jour de l'app, broadcasts reçus du service de
        // lecture, écriture de l'état, choix du format petit/grand + taille réelle, décodage des
        // bitmaps (pochette, fond), barre de progression, taps sur les boutons / favori / seek,
        // erreurs de composition). Même fichier de session que le reste : on peut donc recouper un
        // « Impossible de charger le widget » avec ce que faisait la lecture au même horodatage.
        WIDGET,
        // AJOUT (voir discussion — refonte de la page Préférences) : SETTINGS = navigation dans les
        // Préférences (ouverture de chaque page / sous-page), chaque réglage modifié (ancienne → nouvelle
        // valeur : thème, fond dynamique, transitions, durée minimale, analyse au démarrage, égaliseur…),
        // dossiers exclus, demandes d'autorisations, scan lancé depuis les réglages et réglages
        // effectivement appliqués par le scanner. Un seul fichier de session : on recoupe un réglage
        // avec ce que faisaient la lecture, le scan ou le DJ IA au même horodatage.
        SETTINGS,
        // AJOUT (voir discussion — suppression de fichiers audio) : DELETE = tout le cycle d'une suppression
        // (demande depuis un menu ⋮, page de confirmation Fostiva, confirmation système Android 11+, fichiers
        // réellement supprimés, retrait de la file de lecture, nettoyage de la base, bilan).
        DELETE,
        // AJOUT (voir discussion — fonds d'écran) : BACKGROUND = fond personnalisé (import, voile, retrait),
        // mode de fond de la page Lecture / du widget, scène « spotlights » (palette choisie, transitions de palette,
        // tempo utilisé) et rendu du widget.
        BACKGROUND,
        // AJOUT (voir discussion — corrections de build + Android Auto) : AUTO = service Android Auto
        // (connexion du client, onGetRoot, chaque onLoadChildren avec son nombre d'éléments et sa durée,
        // erreurs de chargement). Même fichier de session que le reste de l'app.
        AUTO,
        // AJOUT (voir discussion — nettoyage des logs avant publication) : GENERAL = filet de sécurité. Toute ligne
        // passée par Timber (≈ 160 appels répartis dans 44 fichiers) est désormais redirigée ici par [TimberFileTree],
        // dans TOUS les builds (debug ET release), vers la catégorie la plus proche de la classe appelante ; GENERAL
        // reçoit celles qui n'ont aucune catégorie évidente. LIBRARY = scan de la bibliothèque, lecture des pochettes,
        // index (scanner/, util/ArtworkExtractor…) qui n'avait aucune catégorie propre.
        GENERAL,
        LIBRARY,
        // AJOUT (page Préférences › Aide et diagnostic) : DIAGNOSTIC = préparation du rapport de support (fichiers de
        // log des 3 derniers jours zippés, ouverture du client e-mail) et effacement des journaux.
        DIAGNOSTIC,
        // AJOUT (bannière de mise à jour hors ligne) : UPDATE = décision d'affichage (âge de l'installation, report),
        // chaque bouton touché, ouverture du navigateur vers la page de téléchargement.
        UPDATE,
        // AJOUT (système de tutoriels) : TUTORIAL = offre du tour au premier lancement (avec l'état réel du scan et de l'analyse DJ à ce
        // moment-là), démarrage de chaque parcours (rapide / complet / chapitre / nouveautés / reprise), chaque étape affichée, sauts de
        // chapitre, abandons (position mémorisée), fins, chapitres marqués « vus » et bannière « nouveaux guides ».
        TUTORIAL,
    }

    companion object {
        /** Préfixe des tags Timber émis par [DjLogger] lui-même (Logcat, debug seulement) : [TimberFileTree] les ignore (garde anti-boucle). */
        const val TIMBER_TAG_PREFIX = "DJ_"
        /** Fenêtre des journaux joints au rapport de support : 3 jours. */
        const val SUPPORT_WINDOW_MS = 3L * 24 * 3600 * 1000
    }

    private val logsDir: File by lazy {
        File(context.getExternalFilesDir(null), "logs").apply { mkdirs() }
    }

    private val sessionFile: File by lazy {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        File(logsDir, "log-$stamp.txt")
    }

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var writer: BufferedWriter? = null

    init {
        purgeOldLogs()
        writer = try {
            BufferedWriter(FileWriter(sessionFile, true))
        } catch (e: Exception) {
            Timber.w(e, "DjLogger : impossible d'ouvrir le fichier de log en écriture")
            null
        }
        log(Category.SESSION, "=== Nouvelle session — logging détaillé actif (fichier: ${sessionFile.name}) ===")
    }

    @Synchronized
    fun log(category: Category, message: String) {
        val line = "[${timeFormat.format(Date())}] [$category] $message"
        // Logcat : debug seulement. En release, le fichier de log est la SEULE destination (aucun coût Logcat) ;
        // en debug, [TimberFileTree] ignore ce tag (préfixe DJ_) pour ne pas réécrire la même ligne dans le fichier.
        if (BuildConfig.DEBUG) Timber.tag(TIMBER_TAG_PREFIX + category.name).d(message)
        try {
            writer?.appendLine(line)
            writer?.flush()
        } catch (e: Exception) {
            Timber.w(e, "DjLogger : échec écriture fichier de log")
        }
    }

    /** Log une opération base de données avec durée d'exécution (catégorie DATABASE — voir discussion). */
    fun logDb(operation: String, table: String, detail: String, durationMs: Long? = null) {
        val timing = if (durationMs != null) " (${durationMs}ms)" else ""
        log(Category.DATABASE, "$operation sur '$table'$timing — $detail")
    }

    /**
     * Log un avertissement (non-bloquant) — préfixe uniforme "⚠", pour repérer les points
     * de vigilance en parcourant le fichier sans pour autant interrompre le flux (catégorie CAST
     * notamment, voir discussion diffusion Sonos).
     */
    fun logWarn(category: Category, message: String) {
        log(category, "⚠ $message")
    }

    /**
     * Log une erreur avec le détail complet de l'exception (stacktrace tronquée à 10 lignes +
     * cause éventuelle) — utilisé notamment par le module de diffusion Sonos (catégorie CAST)
     * pour qu'une exception avalée en amont (ex: SetAVTransportURI qui échoue silencieusement
     * côté CastBridge) reste malgré tout intégralement retrouvable dans le fichier de log.
     */
    fun logError(category: Category, message: String, throwable: Throwable? = null) {
        val sb = StringBuilder("✗ ERREUR — $message")
        if (throwable != null) {
            sb.append("\n  ↳ ${throwable.javaClass.name}: ${throwable.message}")
            throwable.stackTrace.take(10).forEach { sb.append("\n      at $it") }
            throwable.cause?.let { sb.append("\n  ↳ Cause : ${it.javaClass.name}: ${it.message}") }
        }
        log(category, sb.toString())
    }

    /** Exécute [block], logue automatiquement sa durée sous la catégorie donnée. */
    inline fun <T> timed(category: Category, label: String, block: () -> T): T {
        val start = System.currentTimeMillis()
        val result = block()
        log(category, "$label — ${System.currentTimeMillis() - start}ms")
        return result
    }

    @Synchronized
    private fun purgeOldLogs() {
        try {
            val cutoff = System.currentTimeMillis() - DjModelConstants.LOG_RETENTION_MS
            logsDir.listFiles()?.forEach { file ->
                if (file.lastModified() < cutoff) file.delete()
            }
        } catch (e: Exception) {
            Timber.w(e, "DjLogger : échec purge des anciens logs")
        }
    }

    /** Chemin du dossier de logs — affiché dans les réglages DJ IA. */
    fun logsDirectoryPath(): String = logsDir.absolutePath

    /** Fichier de la session en cours (celui où l'on écrit en ce moment). */
    fun currentLogFile(): File = sessionFile

    /**
     * Fichiers de log modifiés dans les [maxAgeMs] derniers millisecondes (par défaut : 3 jours, fenêtre du rapport de
     * support), du plus ancien au plus récent. Le fichier en cours est inclus : il est vidé (flush) après chaque ligne.
     */
    fun recentLogFiles(maxAgeMs: Long = SUPPORT_WINDOW_MS): List<File> {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        return logsDir.listFiles { f -> f.isFile && f.name.startsWith("log-") && f.name.endsWith(".txt") && f.lastModified() >= cutoff }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    /**
     * Efface les journaux des sessions PRÉCÉDENTES (le fichier en cours reste : on y écrit encore). Retourne le nombre
     * de fichiers supprimés. Appelé par Préférences › Aide et diagnostic › Effacer les journaux.
     */
    @Synchronized
    fun deleteOtherSessions(): Int {
        var deleted = 0
        logsDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name != sessionFile.name && f.delete()) deleted++
        }
        log(Category.DIAGNOSTIC, "Journaux effacés par l'utilisateur : $deleted fichier(s) de sessions précédentes supprimé(s) (la session en cours est conservée).")
        return deleted
    }
}