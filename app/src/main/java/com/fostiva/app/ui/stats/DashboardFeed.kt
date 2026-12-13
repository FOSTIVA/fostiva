package com.fostiva.app.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.dj.stats.catalog.PatchModule
import com.fostiva.app.dj.stats.catalog.PatchNode
import com.fostiva.app.dj.stats.catalog.PatchTile
import com.fostiva.app.dj.stats.model.StatsPeriod
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
private fun periodLabel(period: StatsPeriod): String = stringResource(
    when (period) {
        StatsPeriod.TODAY -> R.string.stats_period_today
        StatsPeriod.WEEK -> R.string.stats_period_7_days
        StatsPeriod.MONTH -> R.string.stats_period_30_days
        StatsPeriod.YEAR -> R.string.stats_period_12_months
        StatsPeriod.LIFETIME -> R.string.stats_period_all_time
    },
)

/** Espace entre les cadres du patchwork (et marge latérale) — fond uni visible entre les cadres colorés. */
private val PATCH_GAP = 8.dp

/** Un nouveau lot est demandé quand l'écran approche à moins de ce nombre de modules de la fin du feed. */
private const val LOAD_MORE_THRESHOLD = 3

/**
 * Fostiva — Page Statistiques : mode Dashboard « patchwork ». Un feed vertical continu de
 * modules ; chaque module est un patchwork de 1 à 4 cadres colorés et animés, de tailles
 * différentes selon l'importance de l'information (voir PatchworkLayoutEngine). Les dimensions
 * sont des PROPORTIONS de la zone visible : le feed remplit toujours l'écran, et le module
 * suivant dépasse un peu en bas pour inviter à défiler. Un clic sur un cadre l'ouvre en plein
 * écran (voir ExpandedStatOverlay, géré par StatsScreen pour couvrir aussi la barre du haut).
 */
@Composable
fun DashboardFeed(
    selectedPeriod: StatsPeriod,
    onPeriodSelected: (StatsPeriod) -> Unit,
    modules: List<PatchModule>,
    clock: PatchworkClock,
    onCardShown: (String) -> Unit,
    onOpenCard: (PatchTile, Rect) -> Unit,
    /** Demande un lot de modules de plus (feed infini — voir StatsViewModel.loadMoreDashboard). */
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    // Changement de période : le feed repart de zéro, on remonte tout en haut.
    LaunchedEffect(selectedPeriod) { listState.scrollToItem(0) }

    // Feed infini : dès que le dernier module visible approche de la fin de la liste, on en demande
    // d'autres. Relancé à chaque ajout de modules (modules.size) pour re-vérifier si on est encore près
    // de la fin — l'écran se « nourrit » tant que l'utilisateur défile, sans rien précalculer.
    LaunchedEffect(listState, modules.size) {
        if (modules.isEmpty()) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                if (lastVisible >= modules.size - LOAD_MORE_THRESHOLD) onLoadMore()
            }
    }

    Column(modifier = modifier.fillMaxSize().background(PatchworkColors.Background)) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(StatsPeriod.values().toList()) { period ->
                FilterChip(
                    selected = period == selectedPeriod,
                    onClick = { onPeriodSelected(period) },
                    label = { Text(periodLabel(period)) },
                    colors = FilterChipDefaults.filterChipColors(
                        labelColor = PatchworkColors.Ink,
                        selectedContainerColor = PatchworkColors.Ink,
                        selectedLabelColor = PatchworkColors.Background,
                    ),
                )
            }
        }

        if (modules.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.stats_not_enough_data),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = PatchworkColors.Ink.copy(alpha = 0.65f),
                )
            }
            return@Column
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
            // Hauteur visible du feed : toutes les hauteurs de module en sont des fractions.
            val viewportHeight = maxHeight
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = PATCH_GAP, end = PATCH_GAP, top = 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(PATCH_GAP),
            ) {
                itemsIndexed(
                    items = modules,
                    key = { index, module -> "$index:${module.template.name}:${module.tiles.first().card.content.id}" },
                ) { _, module ->
                    PatchworkModuleView(
                        module = module,
                        height = viewportHeight * module.template.heightFraction,
                        clock = clock,
                        selectedPeriod = selectedPeriod,
                        onCardShown = onCardShown,
                        onOpenCard = onOpenCard,
                    )
                }
            }
        }
    }
}

@Composable
private fun PatchworkModuleView(
    module: PatchModule,
    height: Dp,
    clock: PatchworkClock,
    selectedPeriod: StatsPeriod,
    onCardShown: (String) -> Unit,
    onOpenCard: (PatchTile, Rect) -> Unit,
) {
    val tilesBySlot = module.tiles.associateBy { it.slot }
    Box(modifier = Modifier.fillMaxWidth().height(height)) {
        PatchNodeView(
            node = module.template.root,
            tilesBySlot = tilesBySlot,
            clock = clock,
            selectedPeriod = selectedPeriod,
            onCardShown = onCardShown,
            onOpenCard = onOpenCard,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun PatchNodeView(
    node: PatchNode,
    tilesBySlot: Map<Int, PatchTile>,
    clock: PatchworkClock,
    selectedPeriod: StatsPeriod,
    onCardShown: (String) -> Unit,
    onOpenCard: (PatchTile, Rect) -> Unit,
    modifier: Modifier,
) {
    when (node) {
        is PatchNode.Slot -> {
            val tile = tilesBySlot[node.index] ?: return
            // Marque la carte comme vue (pondération « nouveauté » du score) quand son cadre apparaît.
            LaunchedEffect(tile.card.content.id, selectedPeriod) { onCardShown(tile.card.content.id) }
            PatchTileView(
                tile = tile,
                clock = clock,
                onClick = { bounds -> onOpenCard(tile, bounds) },
                modifier = modifier,
            )
        }

        is PatchNode.HSplit -> Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(PATCH_GAP),
        ) {
            node.parts.forEach { part ->
                PatchNodeView(
                    node = part.node,
                    tilesBySlot = tilesBySlot,
                    clock = clock,
                    selectedPeriod = selectedPeriod,
                    onCardShown = onCardShown,
                    onOpenCard = onOpenCard,
                    modifier = Modifier.weight(part.weight).fillMaxHeight(),
                )
            }
        }

        is PatchNode.VSplit -> Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(PATCH_GAP),
        ) {
            node.parts.forEach { part ->
                PatchNodeView(
                    node = part.node,
                    tilesBySlot = tilesBySlot,
                    clock = clock,
                    selectedPeriod = selectedPeriod,
                    onCardShown = onCardShown,
                    onOpenCard = onOpenCard,
                    modifier = Modifier.weight(part.weight).fillMaxWidth(),
                )
            }
        }
    }
}