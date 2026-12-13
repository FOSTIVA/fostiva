package com.fostiva.app.ui.tutorial

import com.fostiva.app.data.model.ScanResult
import com.fostiva.app.data.prefs.UserPreferences
import com.fostiva.app.dj.util.DjProgressTracker
import com.fostiva.app.scanner.LibraryScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fostiva — CHEF D'ORCHESTRE DES TUTORIELS (singleton : une seule session à la fois, visible de tout l'écran).
 *
 * Responsabilités :
 *  - démarrer un parcours : tour RAPIDE, tour COMPLET, un CHAPITRE (rejeu depuis les Préférences), les NOUVEAUTÉS
 *    (chapitres jamais vus) ou la REPRISE d'un parcours interrompu ;
 *  - avancer / reculer / sauter de chapitre, passer du tour rapide au tour complet sans perdre sa place ;
 *  - mémoriser ce qui a été vu (identifiant + révision : voir [TutorialChapter.revision]) et la position d'un parcours abandonné ;
 *  - gérer l'OFFRE du premier lancement (réponse unique, mémorisée dans le drapeau historique `onboarding_done`) ;
 *  - exposer l'état RÉEL du scan et de l'analyse DJ (rien de simulé) pour le bandeau affiché pendant le tour ;
 *  - dire à MainActivity si les demandes système suivantes (batterie, accès aux fichiers) doivent attendre ([promptsBlocked]) :
 *    les fenêtres ne s'empilent pas, l'offre du tour passe d'abord.
 *
 * Tout passe par [TutorialLog] (catégorie TUTORIAL du fichier de logs commun).
 */
@Singleton
class TutorialController @Inject constructor(
    private val prefs: UserPreferences,
    private val scanner: LibraryScanner,
    djProgressTracker: DjProgressTracker,
    private val log: TutorialLog,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────
    // Modèle de session
    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────

    /** Parcours en cours : liste de chapitres (dans l'ordre), position, et indicateur « premier lancement ». */
    data class Session(
        val level: TourLevel,
        val chapterIds: List<String>,
        val chapterIndex: Int = 0,
        val stepIndex: Int = 0,
        val firstLaunch: Boolean = false,
    ) {
        val chapter: TutorialChapter get() = TutorialCatalog.chapter(chapterIds[chapterIndex])
        val steps: List<TutorialStep> get() = TutorialCatalog.stepsFor(chapter, level)
        val step: TutorialStep get() = steps[stepIndex.coerceIn(0, steps.lastIndex)]
        val isFirstStep: Boolean get() = chapterIndex == 0 && stepIndex == 0
        val isLastStep: Boolean get() = stepIndex >= steps.lastIndex
        val isLastChapter: Boolean get() = chapterIndex >= chapterIds.lastIndex

        /** Libellé français « Chapitre 3/7 · Étape 2/3 » pour les logs. */
        fun position(): String =
            "chapitre ${chapterIndex + 1}/${chapterIds.size} '${chapter.label}' · étape ${stepIndex + 1}/${steps.size} '${step.label}'"
    }

    /** Parcours interrompu, mémorisé pour « Reprendre là où j'en étais ». */
    data class ResumePoint(val level: TourLevel, val chapterIds: List<String>, val chapterIndex: Int, val stepIndex: Int) {
        val chapter: TutorialChapter get() = TutorialCatalog.chapter(chapterIds[chapterIndex])
    }

    /** État réel du scan de la bibliothèque et de l'analyse DJ (affiché pendant le tour du premier lancement). */
    data class LibraryActivity(
        val scanning: Boolean = false,
        val scanned: Int = 0,
        val total: Int = 0,
        val tracksFound: Int = 0,
        val analyzing: Boolean = false,
        val analysisPercent: Int = 0,
    ) {
        val visible: Boolean get() = scanning || tracksFound > 0
    }

    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────
    // États exposés
    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────

    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session.asStateFlow()

    /** Page « Chapitres » affichée à la place de la carte courante. */
    private val _chaptersVisible = MutableStateFlow(false)
    val chaptersVisible: StateFlow<Boolean> = _chaptersVisible.asStateFlow()

    /** null tant que la lecture des préférences n'est pas terminée : évite tout clignotement au démarrage. */
    val onboardingDone: StateFlow<Boolean?> = prefs.onboardingDone
        .map<Boolean, Boolean?> { it }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Révision vue de chaque chapitre (absent = jamais vu). null tant que non chargé. */
    val seen: StateFlow<Map<String, Int>?> = prefs.tutorialSeen
        .map<String, Map<String, Int>?> { decodeSeen(it) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    val resume: StateFlow<ResumePoint?> = prefs.tutorialResume
        .map { decodeResume(it) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * Vrai tant que les demandes système suivantes (exemption batterie, accès aux fichiers) doivent attendre :
     * l'offre du premier lancement n'a pas encore reçu de réponse, ou un parcours est en cours.
     */
    val promptsBlocked: StateFlow<Boolean> = combine(onboardingDone, _session) { done, s -> done != true || s != null }
        .stateIn(scope, SharingStarted.Eagerly, true)

    private val bannerSnoozed = MutableStateFlow(false)

    /** Chapitres jamais vus (ou dont la révision a augmenté) : alimentent la bannière « nouveaux guides ». */
    val bannerChapters: StateFlow<List<TutorialChapter>> =
        combine(onboardingDone, seen, _session, bannerSnoozed) { done, seenMap, s, snoozed ->
            if (done != true || seenMap == null || s != null || snoozed) emptyList()
            else TutorialCatalog.chapters.filter { (seenMap[it.id] ?: 0) < it.revision }
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val scanState: StateFlow<ScanResult?> = scanner.scanResults.stateIn(scope, SharingStarted.Eagerly, null)

    val libraryActivity: StateFlow<LibraryActivity> = combine(scanState, djProgressTracker.progress) { scan, dj ->
        LibraryActivity(
            scanning = scan is ScanResult.Started || scan is ScanResult.Progress,
            scanned = (scan as? ScanResult.Progress)?.scanned ?: 0,
            total = (scan as? ScanResult.Progress)?.total ?: 0,
            tracksFound = (scan as? ScanResult.Completed)?.totalSongs ?: dj.librarySize,
            analyzing = dj.isRunning && dj.librarySize > 0,
            analysisPercent = (dj.fraction * 100f).toInt().coerceIn(0, 100),
        )
    }.stateIn(scope, SharingStarted.Eagerly, LibraryActivity())

    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────
    // Offre du premier lancement
    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────

    fun logOfferShown(activity: LibraryActivity) {
        log.i("Offre", "Offre du tour affichée (premier lancement) — scan en cours=${activity.scanning} " +
                "(${activity.scanned}/${activity.total}), morceaux trouvés=${activity.tracksFound}, " +
                "analyse DJ en cours=${activity.analyzing} (${activity.analysisPercent} %).")
    }

    fun onOfferQuick() {
        log.i("Offre", "Réponse : TOUR RAPIDE.")
        scope.launch { prefs.setOnboardingDone() }
        start(TourLevel.QUICK, TutorialCatalog.quickChapterIds, firstLaunch = true, source = "offre du premier lancement")
    }

    fun onOfferFull() {
        log.i("Offre", "Réponse : TOUR COMPLET.")
        scope.launch { prefs.setOnboardingDone() }
        start(TourLevel.FULL, TutorialCatalog.allChapterIds, firstLaunch = true, source = "offre du premier lancement")
    }

    /**
     * « Plus tard » : l'offre est considérée comme présentée. Tous les chapitres actuels sont alors marqués comme vus pour ne pas
     * harceler l'utilisateur d'une bannière dès le premier écran ; seuls les chapitres AJOUTÉS plus tard (ou dont la révision
     * augmente) seront proposés. Tout reste rejouable dans Préférences › Tutoriels.
     */
    fun onOfferLater() {
        log.i("Offre", "Réponse : PLUS TARD — tous les chapitres actuels marqués comme présentés (rejouables dans Préférences › Tutoriels).")
        scope.launch {
            prefs.setOnboardingDone()
            prefs.updateTutorialSeen { encodeSeen(TutorialCatalog.chapters.associate { c -> c.id to c.revision }) }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────
    // Démarrages
    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────

    fun startQuick(source: String) = start(
        TourLevel.QUICK,
        TutorialCatalog.quickChapterIds, false, source)

    fun startFull(source: String) = start(
        TourLevel.FULL,
        TutorialCatalog.allChapterIds, false, source)

    fun startChapter(chapterId: String, source: String) {
        if (TutorialCatalog.chapterOrNull(chapterId) == null) { log.w("Parcours", "Chapitre inconnu '$chapterId' (démarrage ignoré)."); return }
        start(TourLevel.CHAPTER, listOf(chapterId), false, source)
    }

    /** Démarre les chapitres de la bannière « nouveaux guides ». */
    fun startNews() {
        val ids = bannerChapters.value.map { it.id }
        if (ids.isEmpty()) { log.w("Parcours", "Nouveautés demandées mais aucun chapitre non vu."); return }
        start(TourLevel.NEWS, ids, false, "bannière « nouveaux guides »")
    }

    fun resumeLast() {
        val r = resume.value
        if (r == null) { log.w("Parcours", "Reprise demandée sans position mémorisée."); return }
        val s = Session(r.level, r.chapterIds, r.chapterIndex, r.stepIndex)
        log.i("Parcours", "REPRISE du parcours ${r.level} : ${s.position()}.")
        open(s)
    }

    private fun start(level: TourLevel, ids: List<String>, firstLaunch: Boolean, source: String) {
        val s = Session(level, ids, 0, 0, firstLaunch)
        log.i("Parcours", "DÉMARRAGE $level (source : $source) — ${ids.size} chapitre(s) : ${ids.joinToString { TutorialCatalog.chapter(
            it
        ).label }}.")
        scope.launch { prefs.setTutorialResume("") }
        open(s)
    }

    private fun open(s: Session) {
        _chaptersVisible.value = false
        _session.value = s
        onArrived(s)
    }

    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────
    // Navigation dans le parcours
    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────

    fun next() {
        val s = _session.value ?: return
        when {
            !s.isLastStep -> go(s.copy(stepIndex = s.stepIndex + 1), "Suivant")
            !s.isLastChapter -> go(s.copy(chapterIndex = s.chapterIndex + 1, stepIndex = 0), "Chapitre suivant")
            else -> finish()
        }
    }

    fun previous() {
        val s = _session.value ?: return
        when {
            s.stepIndex > 0 -> go(s.copy(stepIndex = s.stepIndex - 1), "Précédent")
            s.chapterIndex > 0 -> {
                val prev = s.copy(chapterIndex = s.chapterIndex - 1, stepIndex = 0)
                go(prev.copy(stepIndex = prev.steps.lastIndex), "Chapitre précédent")
            }
        }
    }

    fun jumpToChapter(chapterId: String) {
        val s = _session.value ?: return
        val idx = s.chapterIds.indexOf(chapterId)
        if (idx < 0) { log.w("Parcours", "Saut vers '$chapterId' impossible : absent du parcours ${s.level}."); return }
        _chaptersVisible.value = false
        go(s.copy(chapterIndex = idx, stepIndex = 0), "Saut depuis la liste des chapitres")
    }

    /** Du tour rapide au tour complet, en restant sur le chapitre courant. */
    fun switchToFull() {
        val s = _session.value ?: return
        val currentId = s.chapter.id
        val ids = TutorialCatalog.allChapterIds
        log.i("Parcours", "Passage du tour ${s.level} au tour COMPLET depuis '${s.chapter.label}'.")
        _chaptersVisible.value = false
        go(Session(TourLevel.FULL, ids, ids.indexOf(currentId).coerceAtLeast(0), 0, s.firstLaunch), "Tour complet")
    }

    fun showChapters(visible: Boolean) {
        _chaptersVisible.value = visible
        val s = _session.value
        log.i("Parcours", "Liste des chapitres ${if (visible) "ouverte" else "fermée"}${if (s != null) " (" + s.position() + ")" else ""}.")
    }

    /** Fermeture avant la fin (croix, bouton retour) : la position est mémorisée pour la reprise. */
    fun close() {
        val s = _session.value ?: return
        log.i("Parcours", "ABANDON — position mémorisée pour la reprise : ${s.position()} (niveau ${s.level}).")
        scope.launch { prefs.setTutorialResume(encodeResume(ResumePoint(s.level, s.chapterIds, s.chapterIndex, s.stepIndex))) }
        _chaptersVisible.value = false
        _session.value = null
    }

    fun finish() {
        val s = _session.value ?: return
        log.i("Parcours", "FIN du parcours ${s.level} (${s.chapterIds.size} chapitre(s)) — position de reprise effacée.")
        scope.launch { prefs.setTutorialResume("") }
        _chaptersVisible.value = false
        _session.value = null
    }

    private fun go(next: Session, why: String) {
        _session.value = next
        log.i("Parcours", "$why → ${next.position()}.")
        onArrived(next)
    }

    /** Arrivée sur une étape : à la dernière étape d'un chapitre COMPLET (toutes ses étapes montrées), le chapitre est marqué comme vu. */
    private fun onArrived(s: Session) {
        if (s.isLastStep && s.steps.size == s.chapter.steps.size) markSeen(s.chapter)
    }

    private fun markSeen(chapter: TutorialChapter) {
        scope.launch {
            prefs.updateTutorialSeen { current ->
                val map = decodeSeen(current).toMutableMap()
                if ((map[chapter.id] ?: 0) >= chapter.revision) current
                else { map[chapter.id] = chapter.revision; encodeSeen(map) }
            }
        }
        log.i("Vu", "Chapitre '${chapter.label}' marqué comme vu (révision ${chapter.revision}).")
    }

    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────
    // Bannière « nouveaux guides »
    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────

    fun logBannerShown(chapters: List<TutorialChapter>) =
        log.i("Bannière", "Bannière « nouveaux guides » affichée : ${chapters.joinToString { it.label }}.")

    /** « Plus tard » : la bannière revient au prochain lancement de l'app. */
    fun snoozeBanner() {
        log.i("Bannière", "« Plus tard » — la bannière reviendra au prochain lancement.")
        bannerSnoozed.value = true
    }

    /** « Masquer » : les chapitres de la bannière sont marqués comme vus (rejouables dans Préférences › Tutoriels). */
    fun ignoreBanner() {
        val chapters = bannerChapters.value
        log.i("Bannière", "« Masquer » — marqués comme vus sans lecture : ${chapters.joinToString { it.label }}.")
        scope.launch {
            prefs.updateTutorialSeen { current ->
                val map = decodeSeen(current).toMutableMap()
                chapters.forEach { map[it.id] = it.revision }
                encodeSeen(map)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────
    // Encodage compact des préférences (texte) — les identifiants inconnus sont ignorés (chapitre retiré du catalogue)
    // ─────────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun encodeSeen(map: Map<String, Int>): String = map.entries.joinToString(";") { "${it.key}=${it.value}" }

    private fun decodeSeen(raw: String): Map<String, Int> =
        raw.split(';').mapNotNull { part ->
            val kv = part.split('=')
            val rev = kv.getOrNull(1)?.toIntOrNull()
            if (kv.size == 2 && rev != null && TutorialCatalog.chapterOrNull(kv[0]) != null) kv[0] to rev else null
        }.toMap()

    private fun encodeResume(r: ResumePoint): String = "${r.level.name}|${r.chapterIds.joinToString(",")}|${r.chapterIndex}|${r.stepIndex}"

    private fun decodeResume(raw: String): ResumePoint? {
        if (raw.isBlank()) return null
        val p = raw.split('|')
        if (p.size != 4) return null
        val level = runCatching { TourLevel.valueOf(p[0]) }.getOrNull() ?: return null
        val ids = p[1].split(',').filter { TutorialCatalog.chapterOrNull(it) != null }
        val ci = p[2].toIntOrNull() ?: return null
        val si = p[3].toIntOrNull() ?: return null
        if (ids.isEmpty() || ci !in ids.indices) return null
        val steps = TutorialCatalog.stepsFor(TutorialCatalog.chapter(ids[ci]), level)
        if (steps.isEmpty()) return null
        return ResumePoint(level, ids, ci, si.coerceIn(0, steps.lastIndex))
    }
}