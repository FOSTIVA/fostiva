package com.fostiva.app.viewmodel

import androidx.lifecycle.ViewModel
import com.fostiva.app.ui.tutorial.TutorialCatalog
import com.fostiva.app.ui.tutorial.TutorialChapter
import com.fostiva.app.ui.tutorial.TutorialController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Fostiva — ViewModel des tutoriels : simple façade du [TutorialController] (singleton) pour les écrans Compose
 * (hôte du tutoriel, bannière « nouveaux guides », page Préférences › Tutoriels). Aucune logique propre.
 */
@HiltViewModel
class TutorialViewModel @Inject constructor(
    private val controller: TutorialController,
) : ViewModel() {

    val session: StateFlow<TutorialController.Session?> = controller.session
    val chaptersVisible: StateFlow<Boolean> = controller.chaptersVisible
    val onboardingDone: StateFlow<Boolean?> = controller.onboardingDone
    val seen: StateFlow<Map<String, Int>?> = controller.seen
    val resume: StateFlow<TutorialController.ResumePoint?> = controller.resume
    val bannerChapters: StateFlow<List<TutorialChapter>> = controller.bannerChapters
    val libraryActivity: StateFlow<TutorialController.LibraryActivity> = controller.libraryActivity

    val chapters: List<TutorialChapter> get() = TutorialCatalog.chapters

    // Offre du premier lancement
    fun logOfferShown(activity: TutorialController.LibraryActivity) = controller.logOfferShown(activity)
    fun onOfferQuick() = controller.onOfferQuick()
    fun onOfferFull() = controller.onOfferFull()
    fun onOfferLater() = controller.onOfferLater()

    // Démarrages
    fun startQuick(source: String) = controller.startQuick(source)
    fun startFull(source: String) = controller.startFull(source)
    fun startChapter(id: String, source: String) = controller.startChapter(id, source)
    fun startNews() = controller.startNews()
    fun resumeLast() = controller.resumeLast()

    // Navigation
    fun next() = controller.next()
    fun previous() = controller.previous()
    fun jumpToChapter(id: String) = controller.jumpToChapter(id)
    fun switchToFull() = controller.switchToFull()
    fun showChapters(visible: Boolean) = controller.showChapters(visible)
    fun close() = controller.close()

    // Bannière
    fun logBannerShown(chapters: List<TutorialChapter>) = controller.logBannerShown(chapters)
    fun snoozeBanner() = controller.snoozeBanner()
    fun ignoreBanner() = controller.ignoreBanner()
}