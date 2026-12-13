package com.fostiva.app.ui.tutorial

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fostiva.app.R
import com.fostiva.app.ui.tutorial.TourLevel
import com.fostiva.app.ui.tutorial.TutorialCatalog
import com.fostiva.app.ui.tutorial.TutorialController
import com.fostiva.app.ui.tutorial.TutorialIcon
import com.fostiva.app.ui.tutorial.TutorialScreen
import com.fostiva.app.ui.tutorial.TutorialTargets
import com.fostiva.app.ui.theme.BrandPrimary
import com.fostiva.app.viewmodel.TutorialViewModel
import kotlinx.coroutines.delay

/**
 * Fostiva — HÔTE DES TUTORIELS (posé une fois à la racine de l'app, APRÈS le Scaffold : il recouvre tout, barre du bas comprise).
 *
 * Affiche :
 *  1. l'OFFRE du tour au premier lancement (après les autorisations système, avant les demandes batterie / fichiers) ;
 *  2. le PARCOURS en cours, directement SUR les vraies pages de l'app : pour chaque étape, l'app ouvre la page concernée
 *     ([onNavigate]), assombrit tout l'écran SAUF le ou les vrais éléments visés (cadre net + anneau d'accent) et affiche le
 *     texte, la progression et les boutons Précédent / Suivant sur la zone assombrie, du côté opposé à l'élément visé.
 *     La liste des chapitres reste accessible à tout moment (saut direct) ; croix ou retour = pause avec reprise possible.
 *
 * @param tourOfferReady vrai quand l'étape « autorisations » du premier lancement est terminée (voir MainActivity).
 * @param onNavigate     ouvre la page demandée par l'étape en cours (l'app revient seule où l'utilisateur était à la fin du tuto).
 */
@Composable
fun TutorialHost(viewModel: TutorialViewModel, tourOfferReady: Boolean, onNavigate: (TutorialScreen) -> Unit = {}) {
    val session by viewModel.session.collectAsState()
    val onboardingDone by viewModel.onboardingDone.collectAsState()
    val activity by viewModel.libraryActivity.collectAsState()
    val seen by viewModel.seen.collectAsState()
    val chaptersVisible by viewModel.chaptersVisible.collectAsState()

    if (onboardingDone == false && tourOfferReady && session == null) {
        TutorialOfferDialog(
            activity = activity,
            onShown = { viewModel.logOfferShown(activity) },
            onQuick = viewModel::onOfferQuick,
            onFull = viewModel::onOfferFull,
            onLater = viewModel::onOfferLater,
        )
    }

    session?.let { s ->
        // Retour système : ferme la liste des chapitres, sinon met le tour en pause (enregistré plus tard que celui de l'app : prioritaire).
        BackHandler { if (chaptersVisible) viewModel.showChapters(false) else viewModel.close() }
        if (chaptersVisible) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                ChaptersPage(session = s, seen = seen.orEmpty(), viewModel = viewModel)
            }
        } else {
            TutorialOverlay(session = s, activity = activity, viewModel = viewModel, onNavigate = onNavigate)
        }
    }
}

// ─── Calque du parcours : l'écran réel, assombri sauf l'élément visé ─────────────────────────────────────────

private val ScrimColor = Color.Black.copy(alpha = 0.78f)
private val OnScrim = Color.White
private val OnScrimMuted = Color.White.copy(alpha = 0.85f)

@Composable
private fun TutorialOverlay(
    session: TutorialController.Session,
    activity: TutorialController.LibraryActivity,
    viewModel: TutorialViewModel,
    onNavigate: (TutorialScreen) -> Unit,
) {
    val step = session.step
    val density = LocalDensity.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Rectangles des éléments visés, dans le repère du calque (vide = pas de cible ou cible absente de l'écran).
    var rects by remember(session.chapter.id, step.id) { mutableStateOf<List<Rect>>(emptyList()) }
    var searchedLongEnough by remember(session.chapter.id, step.id) { mutableStateOf(false) }

    // 1) Ouvre la vraie page de l'étape.
    LaunchedEffect(session.chapter.id, step.id) { onNavigate(step.screen) }

    // 2) Suit les éléments visés (la page vient de s'ouvrir, la liste peut défiler : on relit leur position en continu).
    LaunchedEffect(session.chapter.id, step.id, origin) {
        if (step.targets.isEmpty()) return@LaunchedEffect
        delay(280) // laisse la navigation se poser
        var scrolled = false
        val started = System.currentTimeMillis()
        while (true) {
            val found = step.targets.mapNotNull { TutorialTargets.boundsOf(it) }
                .map { Rect(it.left - origin.x, it.top - origin.y, it.right - origin.x, it.bottom - origin.y) }
            if (found != rects) rects = found
            if (found.isNotEmpty() && !scrolled) {
                scrolled = true
                val r = found.first()
                if (r.top < 0f || r.bottom > size.height) TutorialTargets.bringIntoView(step.targets.first())
            }
            if (!searchedLongEnough && System.currentTimeMillis() - started > 1000) searchedLongEnough = true
            delay(32)
        }
    }

    val union = rects.takeIf { it.isNotEmpty() }?.reduce { a, b ->
        Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))
    }
    // Le texte va du côté de l'écran où il y a le plus de place (opposé à l'élément visé).
    val panelAtTop = union != null && size.height > 0 && union.center.y > size.height / 2f
    val centered = step.targets.isEmpty() || (union == null && searchedLongEnough)
    val showIcons = step.icons.isNotEmpty() && (step.targets.isEmpty() || (union == null && searchedLongEnough))

    val pulse = rememberInfiniteTransition(label = "tutorialRing")
    val ringAlpha by pulse.animateFloat(
        initialValue = 0.55f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "ringAlpha",
    )
    val padPx = with(density) { 6.dp.toPx() }
    val strokePx = with(density) { 2.5.dp.toPx() }
    val cornerMax = with(density) { 18.dp.toPx() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow(); size = it.size }
            // Le calque absorbe les appuis : on explique, on ne déclenche pas les boutons éclairés par erreur.
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        // Voile + trou net autour des éléments visés (remplissage pair-impair : le trou reste transparent).
        Canvas(modifier = Modifier.fillMaxSize()) {
            val path = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, this@Canvas.size))
                rects.forEach { r ->
                    val rr = r.inflate(padPx)
                    addRoundRect(RoundRect(rr, CornerRadius(minOf(cornerMax, rr.height / 2f))))
                }
            }
            drawPath(path, ScrimColor)
            rects.forEach { r ->
                val rr = r.inflate(padPx)
                drawRoundRect(
                    color = BrandPrimary.copy(alpha = ringAlpha),
                    topLeft = rr.topLeft,
                    size = rr.size,
                    cornerRadius = CornerRadius(minOf(cornerMax, rr.height / 2f)),
                    style = Stroke(width = strokePx),
                )
            }
        }

        Column(
            modifier = Modifier
                .align(if (centered) Alignment.Center else if (panelAtTop) Alignment.TopCenter else Alignment.BottomCenter)
                .then(if (!centered && panelAtTop) Modifier.statusBarsPadding() else Modifier)
                .then(if (!centered && !panelAtTop) Modifier.navigationBarsPadding() else Modifier)
                .then(if (centered) Modifier.systemBarsPadding() else Modifier)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            StepPanel(session = session, activity = activity, showIcons = showIcons, viewModel = viewModel)
        }
    }
}

/** Texte, progression et boutons de navigation : affichés sur la zone assombrie. */
@Composable
private fun ColumnScope.StepPanel(
    session: TutorialController.Session,
    activity: TutorialController.LibraryActivity,
    showIcons: Boolean,
    viewModel: TutorialViewModel,
) {
    val step = session.step

    // ── En-tête : fermer · « Chapitre 3 sur 13 » + titre · liste des chapitres ──
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconButton(onClick = viewModel::close) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_close), tint = OnScrim)
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.tutorial_chapter_counter, session.chapterIndex + 1, session.chapterIds.size),
                style = MaterialTheme.typography.labelMedium,
                color = BrandPrimary,
            )
            Text(
                text = stringResource(session.chapter.titleRes),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = OnScrim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { viewModel.showChapters(true) }) {
            Icon(Icons.Rounded.FormatListBulleted, contentDescription = stringResource(R.string.tutorial_chapters_button_cd), tint = OnScrim)
        }
    }

    StepSegments(count = session.steps.size, current = session.stepIndex)
    Spacer(Modifier.height(14.dp))

    // ── Texte de l'étape ──
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        Text(
            text = stringResource(step.titleRes),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = OnScrim,
        )
        Spacer(Modifier.height(8.dp))
        val bodyArgs = step.bodyArgs.map { stringResource(it) }
        Text(
            text = stringResource(step.bodyRes, *bodyArgs.toTypedArray()),
            style = MaterialTheme.typography.bodyLarge,
            color = OnScrimMuted,
        )
        val extraRes = step.extraRes
        if (extraRes != null && step.extraVisible()) {
            Spacer(Modifier.height(10.dp))
            val extraArgs = step.extraArgs.map { stringResource(it) }
            Text(
                text = stringResource(extraRes, *extraArgs.toTypedArray()),
                style = MaterialTheme.typography.bodyMedium,
                color = OnScrimMuted,
            )
        }
        if (showIcons) {
            Spacer(Modifier.height(16.dp))
            IconsPanel(step.icons)
        }
    }

    // ── État réel du scan (premier lancement) ──
    if (session.firstLaunch && activity.visible) {
        Spacer(Modifier.height(10.dp))
        LibraryActivityStrip(activity)
    }

    // ── Navigation : toujours visible ──
    Spacer(Modifier.height(12.dp))
    if (session.level == TourLevel.QUICK && session.isLastStep && session.isLastChapter) {
        TextButton(onClick = viewModel::switchToFull, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(stringResource(R.string.tutorial_switch_to_full), color = OnScrim)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        if (!session.isFirstStep) {
            TextButton(onClick = viewModel::previous) { Text(stringResource(R.string.action_back), color = OnScrim) }
        }
        Spacer(Modifier.weight(1f))
        Button(
            onClick = viewModel::next,
            colors = ButtonDefaults.buttonColors(containerColor = BrandPrimary, contentColor = Color.Black),
        ) {
            Text(
                stringResource(
                    when {
                        session.isLastStep && session.isLastChapter -> R.string.action_done
                        session.isLastStep -> R.string.tutorial_next_chapter
                        else -> R.string.tutorial_next
                    },
                ),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** Une barre fine par étape du chapitre courant : celles déjà atteintes sont à l'accent. */
@Composable
private fun StepSegments(count: Int, current: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        repeat(count) { i ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(if (i <= current) BrandPrimary else Color.White.copy(alpha = 0.28f)),
            )
        }
    }
}

/** Icônes de REPLI (étape sans cible, ou cible absente de l'écran) : les vraies icônes des boutons, libellés déjà traduits. */
@Composable
private fun IconsPanel(icons: List<TutorialIcon>) {
    Surface(color = Color.White.copy(alpha = 0.10f), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 14.dp),
        ) {
            icons.forEach { item ->
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    val tint = if (item.accent) BrandPrimary else OnScrimMuted
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(48.dp).clip(CircleShape).background(tint.copy(alpha = 0.18f)),
                    ) {
                        Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
                    }
                    item.labelRes?.let { label ->
                        Text(
                            text = stringResource(label),
                            style = MaterialTheme.typography.labelSmall,
                            color = OnScrimMuted,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

// ─── Offre du premier lancement ──────────────────────────────────────────────────────────────────────────────

@Composable
private fun TutorialOfferDialog(
    activity: TutorialController.LibraryActivity,
    onShown: () -> Unit,
    onQuick: () -> Unit,
    onFull: () -> Unit,
    onLater: () -> Unit,
) {
    LaunchedEffect(Unit) { onShown() }
    val settingsPath = stringResource(R.string.nav_settings) + (if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) " ‹ " else " › ") + stringResource(R.string.settings_page_tutorials)

    Dialog(
        onDismissRequest = onLater, // bouton retour = « Plus tard »
        properties = DialogProperties(dismissOnClickOutside = false),
    ) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 6.dp) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
            ) {
                // Logo blanc posé sur une pastille d'accent (comme la pastille du widget) : lisible en thème clair comme sombre.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_fostiva_logo),
                        contentDescription = stringResource(R.string.splash_logo_description),
                        modifier = Modifier.width(150.dp).aspectRatio(888.11f / 415.31f),
                    )
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    text = stringResource(R.string.tutorial_offer_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.tutorial_offer_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.tutorial_offer_wait),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (activity.visible) {
                    Spacer(Modifier.height(12.dp))
                    LibraryActivityStrip(activity)
                }
                Spacer(Modifier.height(20.dp))
                Button(onClick = onQuick, modifier = Modifier.fillMaxWidth()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.tutorial_offer_quick), fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.tutorial_offer_quick_hint), style = MaterialTheme.typography.labelSmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = onFull, modifier = Modifier.fillMaxWidth()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.tutorial_offer_full), fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.tutorial_offer_full_hint), style = MaterialTheme.typography.labelSmall)
                    }
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onLater) { Text(stringResource(R.string.tutorial_offer_later)) }
                Text(
                    text = stringResource(R.string.tutorial_offer_replay_hint, settingsPath),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Bandeau d'état RÉEL du scan et de l'analyse DJ (aucune donnée simulée) : lu dans LibraryScanner et DjProgressTracker. */
@Composable
private fun LibraryActivityStrip(activity: TutorialController.LibraryActivity, modifier: Modifier = Modifier) {
    if (!activity.visible) return
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (activity.scanning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = when {
                        activity.scanning && activity.total > 0 -> stringResource(R.string.tutorial_activity_scanning_progress, activity.scanned, activity.total)
                        activity.scanning -> stringResource(R.string.tutorial_activity_scanning)
                        else -> stringResource(R.string.tutorial_activity_found, activity.tracksFound)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (activity.analyzing) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.tutorial_activity_analysis, activity.analysisPercent),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = activity.analysisPercent / 100f,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

// ─── Page « Chapitres » (remplace la carte : on saute d'un tuto à l'autre sans se perdre) ─────────────────────

@Composable
private fun ChaptersPage(session: TutorialController.Session, seen: Map<String, Int>, viewModel: TutorialViewModel) {
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            IconButton(onClick = { viewModel.showChapters(false) }) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
            }
            Text(
                text = stringResource(R.string.tutorial_chapters_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            session.chapterIds.forEachIndexed { index, id ->
                val chapter = TutorialCatalog.chapter(id)
                ChapterRow(
                    icon = chapter.icon,
                    title = stringResource(chapter.titleRes),
                    summary = stringResource(chapter.summaryRes),
                    current = index == session.chapterIndex,
                    seen = (seen[id] ?: 0) >= chapter.revision,
                    onClick = { viewModel.jumpToChapter(id) },
                )
            }
        }
        if (session.level == TourLevel.QUICK) {
            Button(
                onClick = viewModel::switchToFull,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            ) { Text(stringResource(R.string.tutorial_switch_to_full)) }
        }
    }
}

@Composable
private fun ChapterRow(icon: ImageVector, title: String, summary: String, current: Boolean, seen: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else androidx.compose.ui.graphics.Color.Transparent)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        when {
            current -> Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            seen -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
            else -> Text(
                text = stringResource(R.string.tutorial_chapter_new),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}