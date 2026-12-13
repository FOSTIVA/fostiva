package com.fostiva.app.dj.stats.catalog

import com.fostiva.app.data.model.Song
import kotlin.random.Random

/**
 * Fostiva — Page Statistiques : moteur de mise en page du Dashboard « patchwork ».
 *
 * Le Dashboard est un feed vertical INFINI fait de MODULES empilés ; chaque module est un petit
 * patchwork de 1 à 5 cadres de tailles différentes, dont les dimensions sont des PROPORTIONS de
 * l'écran (poids, jamais de dp fixes) — voir DashboardFeed. Un module occupe une fraction de la
 * hauteur visible : le module suivant dépasse toujours un peu en bas, ce qui invite à défiler.
 *
 * Les modules sont fabriqués PAR LOTS, à la demande, pendant que l'utilisateur défile (voir
 * StatsViewModel.loadMoreDashboard) — rien n'est précalculé. Chaque lot tire au sort ses modèles,
 * leurs miroirs (gauche↔droite, haut↔bas) et leurs hauteurs : la composition ne se répète jamais
 * à l'identique d'un module à l'autre.
 *
 * Logique pure (aucun Compose) : choisit les modèles et répartit les cartes dans les cadres, les
 * mieux notées dans les plus grands.
 */
sealed interface PatchNode {
    /** Un cadre — [index] = numéro de slot dans le modèle. */
    data class Slot(val index: Int) : PatchNode

    /** Enfants côte à côte (répartis horizontalement selon leur poids). */
    data class HSplit(val parts: List<PatchPart>) : PatchNode

    /** Enfants empilés (répartis verticalement selon leur poids). */
    data class VSplit(val parts: List<PatchPart>) : PatchNode
}

data class PatchPart(val weight: Float, val node: PatchNode)

data class PatchTemplate(
    val name: String,
    val slotCount: Int,
    /** Hauteur du module en fraction de la hauteur visible du feed. */
    val heightFraction: Float,
    val root: PatchNode,
    /** Indices de slots du plus grand au plus petit — la carte la mieux notée va dans le premier. */
    val slotsBySize: List<Int>,
) {
    /**
     * Variante miroir : [horizontal] inverse la gauche et la droite, [vertical] le haut et le bas.
     * Les numéros de slots et leur taille relative sont inchangés — seule leur position bouge.
     */
    fun mirrored(horizontal: Boolean, vertical: Boolean): PatchTemplate {
        if (!horizontal && !vertical) return this
        fun flip(node: PatchNode): PatchNode = when (node) {
            is PatchNode.Slot -> node
            is PatchNode.HSplit -> PatchNode.HSplit(
                (if (horizontal) node.parts.reversed() else node.parts).map { PatchPart(it.weight, flip(it.node)) },
            )
            is PatchNode.VSplit -> PatchNode.VSplit(
                (if (vertical) node.parts.reversed() else node.parts).map { PatchPart(it.weight, flip(it.node)) },
            )
        }
        val suffix = (if (horizontal) "|H" else "") + (if (vertical) "|V" else "")
        return copy(name = name + suffix, root = flip(root))
    }

    fun withHeight(fraction: Float): PatchTemplate = copy(heightFraction = fraction)
}

/** Un cadre prêt à afficher. [seed] fixe palette + style de fond (identique en plein écran et au partage). */
data class PatchTile(
    val slot: Int,
    val card: ScoredStatCard,
    val seed: Int,
    val chart: StatChart?,
    val cover: Song?,
    /** true si la pochette est celle du morceau de la carte elle-même (ex. « morceau n°1 »). */
    val coverIsOwn: Boolean,
)

data class PatchModule(val template: PatchTemplate, val tiles: List<PatchTile>)

object PatchworkLayoutEngine {

    private fun slot(i: Int) = PatchNode.Slot(i)
    private fun h(vararg p: Pair<Float, PatchNode>) = PatchNode.HSplit(p.map { PatchPart(it.first, it.second) })
    private fun v(vararg p: Pair<Float, PatchNode>) = PatchNode.VSplit(p.map { PatchPart(it.first, it.second) })

    // ── 1 cadre ────────────────────────────────────────────────────────────
    private val band1 = PatchTemplate("BAND_1", 1, 0.34f, slot(0), listOf(0))
    private val tall1 = PatchTemplate("TALL_1", 1, 0.50f, slot(0), listOf(0))

    // ── 2 cadres ───────────────────────────────────────────────────────────
    private val split2 = PatchTemplate("SPLIT_2", 2, 0.38f, h(0.58f to slot(0), 0.42f to slot(1)), listOf(0, 1))
    private val stack2 = PatchTemplate("STACK_2", 2, 0.58f, v(0.56f to slot(0), 0.44f to slot(1)), listOf(0, 1))
    private val even2 = PatchTemplate("EVEN_2", 2, 0.34f, h(0.5f to slot(0), 0.5f to slot(1)), listOf(0, 1))

    // ── 3 cadres ───────────────────────────────────────────────────────────
    private val heroSide3 = PatchTemplate(
        "HERO_SIDE_3", 3, 0.56f,
        h(0.58f to slot(0), 0.42f to v(0.5f to slot(1), 0.5f to slot(2))),
        listOf(0, 1, 2),
    )
    private val wideTop3 = PatchTemplate(
        "WIDE_TOP_3", 3, 0.55f,
        v(0.55f to slot(0), 0.45f to h(0.5f to slot(1), 0.5f to slot(2))),
        listOf(0, 1, 2),
    )
    private val columns3 = PatchTemplate(
        "COLUMNS_3", 3, 0.46f,
        h(0.4f to slot(0), 0.3f to slot(1), 0.3f to slot(2)),
        listOf(0, 1, 2),
    )
    private val rows3 = PatchTemplate(
        "ROWS_3", 3, 0.62f,
        v(0.42f to slot(0), 0.30f to slot(1), 0.28f to slot(2)),
        listOf(0, 1, 2),
    )

    // ── 4 cadres ───────────────────────────────────────────────────────────
    private val mosaic4 = PatchTemplate(
        "MOSAIC_4", 4, 0.64f,
        h(
            0.5f to v(0.62f to slot(0), 0.38f to slot(2)),
            0.5f to v(0.38f to slot(3), 0.62f to slot(1)),
        ),
        listOf(0, 1, 2, 3),
    )
    private val stairs4 = PatchTemplate(
        "STAIRS_4", 4, 0.66f,
        h(
            0.6f to v(0.5f to slot(0), 0.5f to slot(1)),
            0.4f to v(0.35f to slot(2), 0.65f to slot(3)),
        ),
        listOf(0, 1, 3, 2),
    )
    private val grid4 = PatchTemplate(
        "GRID_4", 4, 0.56f,
        v(0.5f to h(0.55f to slot(0), 0.45f to slot(1)), 0.5f to h(0.45f to slot(2), 0.55f to slot(3))),
        listOf(0, 3, 1, 2),
    )
    private val banner4 = PatchTemplate(
        "BANNER_4", 4, 0.60f,
        v(0.5f to slot(0), 0.5f to h(0.34f to slot(1), 0.33f to slot(2), 0.33f to slot(3))),
        listOf(0, 1, 2, 3),
    )

    // ── 5 cadres ───────────────────────────────────────────────────────────
    private val hero5 = PatchTemplate(
        "HERO_5", 5, 0.64f,
        h(
            0.5f to slot(0),
            0.5f to v(0.5f to h(0.5f to slot(1), 0.5f to slot(2)), 0.5f to h(0.5f to slot(3), 0.5f to slot(4))),
        ),
        listOf(0, 1, 2, 3, 4),
    )

    private val templatesByCount: Map<Int, List<PatchTemplate>> = mapOf(
        1 to listOf(band1, tall1),
        2 to listOf(split2, stack2, even2),
        3 to listOf(heroSide3, wideTop3, columns3, rows3),
        4 to listOf(mosaic4, stairs4, grid4, banner4),
        5 to listOf(hero5),
    )

    /** Bonus de tri interne au module : un graphe a besoin de place, il vise les grands cadres. */
    private const val CHART_SIZE_BONUS = 0.6f
    private const val COVER_SIZE_BONUS = 0.2f

    /**
     * Tire au sort le nombre de cadres du prochain module (jamais deux fois d'affilée le même nombre
     * quand c'est évitable) puis le modèle, son miroir et une légère variation de hauteur.
     */
    private fun pickTemplate(count: Int, random: Random, previousName: String?): PatchTemplate {
        val options = templatesByCount.getValue(count)
        val base = options.filter { previousName == null || !previousName.startsWith(it.name) }
            .ifEmpty { options }
            .random(random)
        val mirrored = base.mirrored(horizontal = random.nextBoolean(), vertical = random.nextBoolean())
        val jitter = (random.nextFloat() - 0.5f) * 0.08f   // ±4 % de la hauteur visible
        return mirrored.withHeight((mirrored.heightFraction + jitter).coerceIn(0.28f, 0.72f))
    }

    /** Nombre de cadres du prochain module : pondéré vers 3-4, avec de la place pour 2, 5 et 1. */
    private fun pickCount(random: Random, remaining: Int, previousCount: Int?): Int {
        val weighted = listOf(1 to 1, 2 to 3, 3 to 5, 4 to 4, 5 to 2)
            .filter { it.first != previousCount || remaining <= 1 }
        val total = weighted.sumOf { it.second }
        var roll = random.nextInt(total)
        var chosen = weighted.last().first
        for ((count, weight) in weighted) {
            if (roll < weight) { chosen = count; break }
            roll -= weight
        }
        return chosen
    }

    /**
     * Fabrique les modules d'UN LOT de cartes. [cards] est déjà ordonné (les mieux notées d'abord) ;
     * [firstTileIndex] = nombre de cadres déjà affichés avant ce lot (la graine de chaque cadre est
     * `seedBase + son rang global`, donc stable) ; [previousTemplateName] / [previousCount] évitent
     * de répéter le module précédent d'un lot à l'autre ; [random] fait varier la composition.
     */
    fun buildBatch(
        cards: List<ScoredStatCard>,
        charts: Map<String, StatChart?>,
        covers: Map<String, Song>,
        ownCoverIds: Set<String>,
        seedBase: Int,
        firstTileIndex: Int,
        random: Random,
        previousTemplateName: String? = null,
        previousCount: Int? = null,
    ): List<PatchModule> {
        val modules = ArrayList<PatchModule>()
        var index = 0
        var prevName = previousTemplateName
        var prevCount = previousCount

        while (index < cards.size) {
            val remaining = cards.size - index
            var want = pickCount(random, remaining, prevCount).coerceAtMost(remaining)
            // Évite une carte orpheline en fin de lot quand on peut l'absorber.
            if (remaining - want == 1 && want < 5) want += 1
            want = want.coerceIn(1, 5)

            val template = pickTemplate(want, random, prevName)
            val group = cards.subList(index, index + want)
            val withSeed = group.mapIndexed { i, card -> card to (seedBase + firstTileIndex + index + i) }
            val ordered = withSeed.sortedByDescending { (card, _) ->
                val id = card.content.id
                card.score +
                        (if (charts[id] != null) CHART_SIZE_BONUS else 0f) +
                        (if (covers[id] != null) COVER_SIZE_BONUS else 0f)
            }

            val tiles = ordered.mapIndexed { rank, (card, seed) ->
                val id = card.content.id
                PatchTile(
                    slot = template.slotsBySize[rank],
                    card = card,
                    seed = seed,
                    chart = charts[id],
                    cover = covers[id],
                    coverIsOwn = id in ownCoverIds,
                )
            }
            modules += PatchModule(template, tiles)
            prevName = template.name
            prevCount = want
            index += want
        }
        return modules
    }
}