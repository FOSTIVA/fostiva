package com.fostiva.app.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.i18n.quantityString
import com.fostiva.app.timer.formatTimerHm
import com.fostiva.app.ui.stats.statusBarsPaddingAlways
import com.fostiva.app.ui.theme.NeutralDark700
import com.fostiva.app.ui.theme.NeutralDark900

/**
 * Fostiva — Page « Minuteur » : configure (ou consulte) l'arrêt automatique de la musique.
 *
 * Overlay plein écran ouvert depuis le bouton minuteur de l'écran Lecture (même principe que la
 * page Statistiques : simple `if (showSleepTimer) { … }` dans PlayerScreen, fermeture par ✕ ou
 * par le bouton Retour système).
 *
 * ════════════════════════════════════════════════════════════════════
 * DEUX CRITÈRES D'ARRÊT (v2), combinables
 * ════════════════════════════════════════════════════════════════════
 *   - NOMBRE DE MORCEAUX À SUIVRE (00 à 99, deux molettes dizaines / unités collées pour se lire comme
 *     UN seul nombre) : la musique s'arrête à la fin du N-ième morceau qui suit celui en cours.
 *   - DURÉE (heures / minutes).
 * Le premier critère atteint coupe la musique (même fondu de 3 s dans les deux cas).
 *
 * Règle de lecture des molettes (voir SleepTimerViewModel.start) : durée 0:00 + morceaux 00 = arrêt à la
 * fin du morceau en cours (le texte sous le titre le dit en clair) ; durée > 0 + morceaux 00 = durée seule ;
 * durée 0:00 + morceaux > 0 = morceaux seuls ; les deux > 0 = le premier atteint.
 * Rien ne démarre avant l'appui sur « Démarrer » : ce bouton déclenche le minuteur, quel que soit le critère.
 *
 * ════════════════════════════════════════════════════════════════════
 * DEUX MODES, choisis automatiquement par [isRunning] (voir discussion)
 * ════════════════════════════════════════════════════════════════════
 *
 * ── MODE RÉGLAGE (aucun minuteur en cours) ──
 *   [✕]  Minuteur                          ← seul élément ancré en haut
 *
 *              ( 🌙 )                      ← pastille (masquée sur petit écran)
 *        (phrase dynamique qui résume ce qui va se passer)
 *        … tout ce qui suit forme UN groupe centré verticalement (légèrement au-dessus du milieu) …
 *
 *          morceaux à suivre
 *            ┌────────────┐
 *               0  0               ← dizaines | unités, deux molettes qui forment un seul nombre
 *            └────────────┘
 *             heures      minutes
 *            ┌────────────────────┐
 *              00     :     00     ← durée (0 h 00 par défaut, comme les morceaux)
 *            └────────────────────┘
 *
 *             [   Démarrer le minuteur   ]
 *
 *     [ 10 min ]  [ 30 min ]  [ 1 heure ]   ← calent les molettes de durée, NE démarrent PAS
 *
 * ── MODE DÉCOMPTE (un minuteur court : on arrive ici en touchant le bouton du minuteur) ──
 *   [✕]  Minuteur
 *
 *              Il reste environ
 *                   1:25                 ← à la place des molettes (durée)
 *               ou à la fin du 3e morceau suivant   (si les deux critères sont actifs)
 *
 *             [   Arrêter le minuteur   ]   ← à la place de « Démarrer » (pas de propositions)
 *
 *   « Arrêter » ne ferme PAS la page : le minuteur s'annule et la page repasse d'elle-même en MODE RÉGLAGE.
 *
 * Les deux modes ont exactement la même hauteur de bloc central, la même position du gros bouton
 * et la même place réservée aux propositions → rien ne « saute » au passage de l'un à l'autre
 * (fondu de 300 ms). Les molettes affichent 3 lignes (et non 5) pour que deux blocs de molettes tiennent.
 *
 * CORRECTIF (titre « Minuteur » caché par la barre d'état) : FostivaApp déclare la marge du haut comme CONSOMMÉE
 * (consumeWindowInsets) pour que le fond de la page Lecture monte jusqu'en haut de l'écran. Or cette page est un
 * overlay de l'écran Lecture : le `statusBarsPadding()` standard y retournait 0 et la barre du haut (✕ + titre)
 * passait SOUS la barre d'état. On utilise maintenant `statusBarsPaddingAlways()` (déjà employé par la page
 * Statistiques, même situation) : la marge de la barre d'état est toujours appliquée, quoi qu'ait consommé le parent.
 *
 * TON : sobre et rassurant. Jamais de secondes, jamais de compte à rebours dramatique, et le texte
 * dit « il reste environ » (le décompte est arrondi à la minute supérieure).
 *
 * Couleurs : fond NeutralDark900 + bande de sélection / puces NeutralDark700 (neutres du thème Fostiva),
 * texte blanc, et l'accent de la POCHETTE ([accentColor], le même que le bouton ▶/⏸) pour l'action
 * principale « Démarrer ». « Arrêter » est volontairement neutre (NeutralDark700) : une action de
 * retrait, pas un appel à l'action.
 *
 * @param isRunning               un minuteur est en cours (mode décompte)
 * @param runningRemainingMinutes minutes restantes du critère durée en cours, ou null s'il n'y a pas de critère durée
 * @param runningSongsLeft        morceaux restant à suivre du critère morceaux en cours, ou null s'il n'y a pas de critère morceaux
 * @param onStart  (heures, minutes, morceaux, source) — source = "molettes" ou "proposition_Xmin+molettes", pour le log
 * @param onLog    (tag, message) → fichier de log commun, catégorie TIMER
 */
@Composable
fun SleepTimerScreen(
    accentColor: Color,
    isRunning: Boolean,
    runningRemainingMinutes: Int?,
    runningSongsLeft: Int?,
    onStart: (hours: Int, minutes: Int, songs: Int, source: String) -> Unit,
    onCancelTimer: () -> Unit,
    onClose: () -> Unit,
    onLog: (tag: String, message: String) -> Unit,
) {
    // Les molettes sont l'UNIQUE source de la durée. Valeur de départ : 0 h 00 (et 0 morceau) → un « Démarrer »
    // immédiat arrête la musique à la fin du morceau en cours (voir SleepTimerViewModel.start).
    var hours by remember { mutableIntStateOf(0) }
    var minutes by remember { mutableIntStateOf(0) }

    // Nombre de morceaux à suivre : deux molettes (dizaines, unités) = UN nombre de 00 à 99. Départ : 00.
    var tens by remember { mutableIntStateOf(0) }
    var units by remember { mutableIntStateOf(0) }
    val songs = tens * 10 + units

    // Dernière proposition touchée (en minutes) — sert UNIQUEMENT au log (origine de la durée) et à
    // la mise en valeur de la puce correspondante tant que les molettes affichent exactement cette durée.
    var lastPresetTapped by remember { mutableStateOf<Int?>(null) }

    val totalMinutes = hours * 60 + minutes

    // Dernier temps affiché en mode décompte : pendant le fondu de SORTIE (arrêt du minuteur),
    // runningRemainingMinutes est déjà null alors que le décompte est encore visible → sans ça
    // il afficherait brièvement « 0:00 ».
    val lastRunning = remember { intArrayOf(-1, -1) }   // [minutes, morceaux], -1 = aucun
    if (isRunning) {
        lastRunning[0] = runningRemainingMinutes ?: -1
        lastRunning[1] = runningSongsLeft ?: -1
    }

    fun hm(h: Int, m: Int) = "${h}h${m.toString().padStart(2, '0')}"

    LaunchedEffect(Unit) {
        onLog("Page", "page Minuteur ouverte — molettes initiales : durée=${hm(hours, minutes)} morceaux=$songs (défaut 0h00 / 0 morceau : « Démarrer » sans toucher aux molettes = arrêt à la fin du morceau en cours)")
    }
    LaunchedEffect(isRunning) {
        onLog(
            "Page",
            if (isRunning) "mode d'affichage → DÉCOMPTE (durée=${runningRemainingMinutes?.let { formatTimerHm(it) } ?: "aucune"}, morceaux à suivre=${runningSongsLeft ?: "aucun"}) : valeurs restantes + bouton Arrêter, pas de propositions"
            else "mode d'affichage → RÉGLAGE : molettes + bouton Démarrer + propositions (durée=${hm(hours, minutes)}, morceaux=$songs)",
        )
    }

    fun close(how: String) {
        onLog("Page", "page Minuteur fermée ($how)")
        onClose()
    }

    fun applyPreset(label: String, presetHours: Int, presetMinutes: Int) {
        lastPresetTapped = presetHours * 60 + presetMinutes
        hours = presetHours
        minutes = presetMinutes
        onLog(
            "Page",
            "proposition « $label » touchée → molettes de durée calées sur ${hm(presetHours, presetMinutes)} " +
                    "(minuteur NON démarré — il faut toucher « Démarrer »)",
        )
    }

    BackHandler(enabled = true) { close("bouton retour") }

    Surface(modifier = Modifier.fillMaxSize(), color = NeutralDark900) {
        // MISE EN PAGE (retouche) : avant, un Spacer(weight 1) poussait tout le réglage vers le bas et la
        // phrase restait collée sous le titre → vide au milieu, blocs aux extrémités. Maintenant : barre du
        // haut seule en haut, et TOUT le reste forme UN groupe centré (pastille, phrase, molettes, bouton,
        // propositions), légèrement au-dessus du milieu (pondération 1 / 1,2). Sur petit écran
        // (hauteur utile < 700 dp) la pastille disparaît et les espaces se resserrent pour que tout tienne.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPaddingAlways()
                .navigationBarsPadding(),
        ) {
            val compact = maxHeight < COMPACT_HEIGHT
            val gapLarge = if (compact) 16.dp else 28.dp
            val gapSmall = if (compact) 12.dp else 18.dp
            LaunchedEffect(compact) {
                onLog("Page", "mise en page : hauteur utile=${maxHeight.value.toInt()}dp (barre d'état déduite, marge haute toujours appliquée) → mode ${if (compact) "compact (sans pastille, espaces réduits)" else "confortable (groupe centré avec pastille)"}")
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
            ) {
                // ── Barre du haut ────────────────────────────────────────
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    IconButton(onClick = { close("bouton ✕") }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.sleep_timer_close_cd),
                            tint = Color.White.copy(alpha = 0.8f),
                        )
                    }
                    Text(
                        text = stringResource(R.string.sleep_timer_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                // ── Groupe centré ────────────────────────────────────────
                if (!compact) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(NeutralDark700),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bedtime,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(gapSmall))
                }

                // Phrase dynamique (2 lignes réservées → pas de saut de mise en page quand elle change).
                Text(
                    text = if (isRunning) runningSubtitle(runningRemainingMinutes != null, runningSongsLeft)
                    else setupSubtitle(hm(hours, minutes), totalMinutes, songs),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                )

                Spacer(modifier = Modifier.height(gapLarge))

                // ── Bloc central : molettes (réglage) OU temps restant (décompte) ──
                // Hauteur FIXE et identique dans les deux modes → pas de saut de mise en page.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(CENTER_BLOCK_HEIGHT),
                ) {
                    Crossfade(
                        targetState = isRunning,
                        animationSpec = tween(300),
                        label = "SleepTimerMode",
                    ) { running ->
                        if (running) {
                            RunningDisplay(
                                minutes = runningRemainingMinutes ?: lastRunning[0].takeIf { it >= 0 },
                                songs = runningSongsLeft ?: lastRunning[1].takeIf { it >= 0 },
                            )
                        } else {
                            WheelsBlock(
                                tens = tens,
                                units = units,
                                onTensChange = {
                                    tens = it
                                    onLog("Page", "molette dizaines (morceaux) → $it (nombre=${tens * 10 + units})")
                                },
                                onUnitsChange = {
                                    units = it
                                    onLog("Page", "molette unités (morceaux) → $it (nombre=${tens * 10 + units})")
                                },
                                hours = hours,
                                minutes = minutes,
                                onHoursChange = {
                                    hours = it
                                    if (lastPresetTapped != null && lastPresetTapped != hours * 60 + minutes) lastPresetTapped = null
                                    onLog("Page", "molette heures → $it (molettes=${hm(hours, minutes)})")
                                },
                                onMinutesChange = {
                                    minutes = it
                                    if (lastPresetTapped != null && lastPresetTapped != hours * 60 + minutes) lastPresetTapped = null
                                    onLog("Page", "molette minutes → $it (molettes=${hm(hours, minutes)})")
                                },
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(gapLarge))

                // ── Bouton principal : Démarrer (réglage) / Arrêter (décompte) ──
                // Même position dans les deux modes.
                Button(
                    onClick = {
                        if (isRunning) {
                            onLog(
                                "Page",
                                "bouton « Arrêter le minuteur » touché (durée=${runningRemainingMinutes?.let { formatTimerHm(it) } ?: "aucune"}, " +
                                        "morceaux à suivre=${runningSongsLeft ?: "aucun"}) → retour au mode réglage",
                            )
                            onCancelTimer()
                        } else {
                            val source = if (lastPresetTapped == totalMinutes) "proposition_${totalMinutes}min+molettes" else "molettes"
                            onLog("Page", "bouton « Démarrer le minuteur » touché — durée=${hm(hours, minutes)} morceaux=$songs source=$source")
                            onStart(hours, minutes, songs, source)
                        }
                    },
                    // Toujours actif : durée 0:00 + morceaux 00 = arrêt à la fin du morceau en cours (voir SleepTimerViewModel.start).
                    enabled = true,
                    shape = RoundedCornerShape(26.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRunning) NeutralDark700 else accentColor,
                        contentColor = if (isRunning) Color.White else Color.Black,
                        disabledContainerColor = NeutralDark700,
                        disabledContentColor = Color.White.copy(alpha = 0.35f),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text(
                        text = stringResource(if (isRunning) R.string.sleep_timer_stop else R.string.sleep_timer_start),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }


                Spacer(modifier = Modifier.height(gapSmall))

                // ── Propositions : calent les molettes (réglage uniquement) ──
                // La place est RÉSERVÉE en mode décompte (Box de hauteur fixe) pour que le bouton
                // principal ne bouge pas.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(PRESET_HEIGHT),
                ) {
                    if (!isRunning) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            QuickPresetChip(
                                label = stringResource(R.string.sleep_timer_chip_10_min),
                                selected = totalMinutes == 10,
                                accentColor = accentColor,
                                modifier = Modifier.weight(1f),
                            ) { applyPreset("10 min", 0, 10) }
                            QuickPresetChip(
                                label = stringResource(R.string.sleep_timer_chip_30_min),
                                selected = totalMinutes == 30,
                                accentColor = accentColor,
                                modifier = Modifier.weight(1f),
                            ) { applyPreset("30 min", 0, 30) }
                            QuickPresetChip(
                                label = stringResource(R.string.sleep_timer_chip_1_hour),
                                selected = totalMinutes == 60,
                                accentColor = accentColor,
                                modifier = Modifier.weight(1f),
                            ) { applyPreset("1 heure", 1, 0) }
                        }
                    }
                }

                // Un peu plus de vide en bas qu'en haut : le groupe se lit légèrement au-dessus du milieu.
                Spacer(modifier = Modifier.weight(1.2f))
            }
        }
    }
}

// ─── Textes dynamiques ───────────────────────────────────────────────────────

/** « à la fin du morceau en cours », « à la fin du morceau suivant », « à la fin du 3e morceau suivant ». */
@Composable
private fun songsEndText(n: Int): String = when (n) {
    0 -> stringResource(R.string.sleep_timer_end_current)
    1 -> stringResource(R.string.sleep_timer_end_next)
    else -> quantityString(R.plurals.sleep_timer_end_after, n + 1, n + 1)
}

@Composable
private fun setupSubtitle(timeLabel: String, totalMinutes: Int, songs: Int): String = when {
    totalMinutes == 0 && songs == 0 -> stringResource(R.string.sleep_timer_summary_songs, songsEndText(0))
    totalMinutes == 0 -> stringResource(R.string.sleep_timer_summary_songs, songsEndText(songs))
    songs == 0 -> stringResource(R.string.sleep_timer_summary_time, timeLabel)
    else -> stringResource(R.string.sleep_timer_summary_both, timeLabel, songsEndText(songs))
}

@Composable
private fun runningSubtitle(hasTime: Boolean, songsLeft: Int?): String = when {
    hasTime && songsLeft != null -> stringResource(R.string.sleep_timer_summary_first_of_two)
    songsLeft != null -> stringResource(R.string.sleep_timer_summary_songs, songsEndText(songsLeft))
    else -> stringResource(R.string.sleep_timer_summary_end)
}

// ─── Mode réglage : morceaux à suivre (2 molettes collées) + durée (2 molettes) ───

@Composable
private fun WheelsBlock(
    tens: Int,
    units: Int,
    onTensChange: (Int) -> Unit,
    onUnitsChange: (Int) -> Unit,
    hours: Int,
    minutes: Int,
    onHoursChange: (Int) -> Unit,
    onMinutesChange: (Int) -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {

        // ── Morceaux à suivre : dizaines + unités, SANS espace entre elles → un seul nombre ──
        Text(
            text = stringResource(R.string.sleep_timer_wheel_songs_label),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.5f),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(8.dp))
        WheelBand {
            NumberWheelPicker(
                value = tens,
                range = 0..9,
                width = DIGIT_WHEEL_WIDTH,
                itemHeight = WHEEL_ITEM_HEIGHT,
                visibleItems = WHEEL_VISIBLE_ITEMS,
                formatter = { it.toString() },
                textStyle = MaterialTheme.typography.headlineLarge,
                onValueChange = onTensChange,
            )
            NumberWheelPicker(
                value = units,
                range = 0..9,
                width = DIGIT_WHEEL_WIDTH,
                itemHeight = WHEEL_ITEM_HEIGHT,
                visibleItems = WHEEL_VISIBLE_ITEMS,
                formatter = { it.toString() },
                textStyle = MaterialTheme.typography.headlineLarge,
                onValueChange = onUnitsChange,
            )
        }

        Spacer(modifier = Modifier.height(BLOCK_GAP))

        // ── Durée : heures + minutes ──
        // En-têtes (mêmes largeurs que les molettes → alignés)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "heures",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.5f),
                textAlign = TextAlign.Center,
                modifier = Modifier.width(WHEEL_WIDTH),
            )
            Spacer(modifier = Modifier.width(COLON_WIDTH))
            Text(
                text = "minutes",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.5f),
                textAlign = TextAlign.Center,
                modifier = Modifier.width(WHEEL_WIDTH),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        WheelBand {
            NumberWheelPicker(
                value = hours,
                range = 0..23,
                width = WHEEL_WIDTH,
                itemHeight = WHEEL_ITEM_HEIGHT,
                visibleItems = WHEEL_VISIBLE_ITEMS,
                textStyle = MaterialTheme.typography.headlineLarge,
                onValueChange = onHoursChange,
            )
            Text(
                text = ":",
                style = MaterialTheme.typography.headlineLarge,
                color = Color.White.copy(alpha = 0.6f),
                textAlign = TextAlign.Center,
                modifier = Modifier.width(COLON_WIDTH),
            )
            NumberWheelPicker(
                value = minutes,
                range = 0..59,
                width = WHEEL_WIDTH,
                itemHeight = WHEEL_ITEM_HEIGHT,
                visibleItems = WHEEL_VISIBLE_ITEMS,
                textStyle = MaterialTheme.typography.headlineLarge,
                onValueChange = onMinutesChange,
            )
        }
    }
}

/** Bande de sélection (NeutralDark700) derrière la ligne centrale d'un groupe de molettes. */
@Composable
private fun WheelBand(wheels: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(WHEEL_ITEM_HEIGHT)
                .clip(RoundedCornerShape(16.dp))
                .background(NeutralDark700),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            wheels()
        }
    }
}

// ─── Mode décompte : valeurs restantes à la place des molettes ───────────────

@Composable
private fun RunningDisplay(minutes: Int?, songs: Int?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (minutes != null) {
            Text(
                text = stringResource(R.string.sleep_timer_remaining_about),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.6f),
            )
            Spacer(modifier = Modifier.height(8.dp))
            // Grand mais sobre : blanc légèrement atténué, pas de couleur d'accent, pas de gras ;
            // chiffres à chasse fixe pour que le texte ne « saute » pas quand la minute change.
            Text(
                text = formatTimerHm(minutes),
                style = MaterialTheme.typography.displayLarge.merge(TextStyle(fontFeatureSettings = "tnum")),
                color = Color.White.copy(alpha = 0.9f),
            )
            if (songs != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.sleep_timer_or_songs, songsEndText(songs)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center,
                )
            }
        } else if (songs != null) {
            Text(
                text = stringResource(R.string.sleep_timer_remaining),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.6f),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = songs.toString(),
                style = MaterialTheme.typography.displayLarge.merge(TextStyle(fontFeatureSettings = "tnum")),
                color = Color.White.copy(alpha = 0.9f),
            )
            Text(
                text = quantityString(R.plurals.sleep_timer_running_songs_label, songs, songs),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.6f),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = songsEndText(songs).replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.6f),
                textAlign = TextAlign.Center,
            )
        }
    }
}

// ─── Puce de proposition ──────────────────────────────────────────────────────

@Composable
private fun QuickPresetChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .background(NeutralDark700)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            // Mise en valeur discrète : le texte prend l'accent tant que les molettes affichent
            // exactement cette durée (aucun verrouillage : les molettes restent modifiables).
            color = if (selected) accentColor else Color.White,
        )
    }
}

private val WHEEL_WIDTH = 96.dp
private val DIGIT_WHEEL_WIDTH = 56.dp   // dizaines / unités : étroites et collées → lues comme UN nombre
private val COLON_WIDTH = 28.dp
private val WHEEL_ITEM_HEIGHT = 42.dp
private const val WHEEL_VISIBLE_ITEMS = 3
private val BLOCK_GAP = 14.dp

/**
 * 2 × [en-tête ~16 + espace 8 + 3 lignes de molette 126 = 150] + [BLOCK_GAP] 14, arrondi :
 * même hauteur pour les deux modes.
 */
private val CENTER_BLOCK_HEIGHT = 316.dp
private val PRESET_HEIGHT = 48.dp

/** En dessous de cette hauteur utile, la pastille disparaît et les espaces se resserrent (petits écrans). */
private val COMPACT_HEIGHT = 700.dp