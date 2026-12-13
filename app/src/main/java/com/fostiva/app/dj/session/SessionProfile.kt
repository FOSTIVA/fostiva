package com.fostiva.app.dj.session

import com.fostiva.app.dj.analysis.MusicalCompatibility
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Fostiva — DJ IA : caractéristiques d'UN morceau, déjà décodées (pur, testable).
 * [embedding] est normalisé (norme 1) pour que la moyenne donne à chaque morceau le même poids.
 */
class ParsedFeatures(
    val songId: Long,
    val embedding: FloatArray?,
    val mood: Map<String, Float>,
    val danceability: Float?,
    val bpm: Float,
    val energy: Float,
    val valence: Float,
    val topStyle: String?,
    /** v3 : tags d'instruments Jamendo (voice, bass, drums, piano…) — vides si l'analyse profonde ne les a pas. Étaient écrits mais jamais lus. */
    val instruments: Map<String, Float> = emptyMap(),
    /** v3 : tonalité (fondamentale + mode), pour préférer des enchaînements harmoniquement compatibles (donc mixables). */
    val key: String? = null,
    val mode: String? = null,
) {
    /** Probabilité « voix » du modèle d'instruments (null si inconnue). */
    val voice: Float? get() = instruments["voice"]
}

/**
 * Fostiva — DJ IA : PROFIL MOYEN de la fenêtre roulante de séance (pur, testable).
 * Les prédictions sont faites PAR RAPPORT À CE PROFIL (la tendance de la séance).
 * [size] = nombre de morceaux de la fenêtre (1…7), jouées ET prédites.
 * v2 : [styleShare] = part (pondérée) de la fenêtre portant chaque style (était un simple compte).
 */
class SessionProfile(
    val songIds: List<Long>,
    val meanEmbedding: FloatArray?,
    val embeddingCount: Int,
    val meanMood: Map<String, Float>,
    val meanDanceability: Float?,
    val meanBpm: Float?,
    val energy: Float,
    val valence: Float,
    val styleShare: Map<String, Float>,
    /** v3 : instruments moyens de la fenêtre. */
    val meanInstruments: Map<String, Float> = emptyMap(),
    /** v3 : tonalité / voix du DERNIER morceau connu de la fenêtre (celui avec lequel le suivant sera enchaîné). */
    val anchorKey: String? = null,
    val anchorMode: String? = null,
    val anchorVoice: Float? = null,
    /** v4 : nombre de morceaux du contexte de séance mélangé à la fenêtre (0 = séance courte, profil des derniers morceaux seul). */
    val contextSize: Int = 0,
    /** v4 : part du contexte de séance dans ce profil (0 si [contextSize] = 0). */
    val contextWeight: Float = 0f,
) {
    val size: Int get() = songIds.size

    fun describe(): String =
        "fenêtre=${songIds.size} morceaux" +
                (if (contextSize > 0) " + contexte de séance ${contextSize} morceaux (poids ${"%.0f".format(contextWeight * 100)} %)" else " (séance courte : pas de contexte élargi)") +
                " (embeddings=$embeddingCount) énergie=${"%.2f".format(energy)} valence=${"%.2f".format(valence)} " +
                "danceability=${meanDanceability?.let { "%.2f".format(it) } ?: "n/a"} bpm=${meanBpm?.let { "%.0f".format(it) } ?: "n/a"} " +
                "styles=${styleShare.mapValues { "%.2f".format(it.value) }} topMood=${meanMood.entries.sortedByDescending { it.value }.take(3).joinToString { "${it.key}:${"%.2f".format(it.value)}" }}"
}

/** Composantes BRUTES (avant normalisation sur le pool) du rapprochement candidat ↔ profil. null = donnée indisponible. */
class RawAffinity(
    val emb: Float?, val mood: Float?, val dance: Float?, val bpm: Float?, val style: Float?,
    /** v3 : proximité des instruments (cosinus des tags Jamendo) — continuité de timbre. */
    val inst: Float? = null,
    /** v3 : compatibilité harmonique avec le dernier morceau, atténuée si deux morceaux très vocaux se suivent. */
    val key: Float? = null,
)

/** Décomposition NORMALISÉE du score d'affinité (pour les logs RANKING). */
class Affinity(
    val total: Float, val embedding: Float, val mood: Float, val danceability: Float, val bpm: Float, val style: Float,
    val inst: Float = 0.5f, val key: Float = 0.5f,
) {
    fun describe(): String =
        "aff=${"%.3f".format(total)}(emb=${"%.2f".format(embedding)} mood=${"%.2f".format(mood)} dance=${"%.2f".format(danceability)} " +
                "bpm=${"%.2f".format(bpm)} style=${"%.2f".format(style)} inst=${"%.2f".format(inst)} key=${"%.2f".format(key)})"
}

/**
 * Normalisation de l'affinité SUR LE POOL de candidats d'une passe (voir [SessionProfiles.normalizePool]).
 *
 * POURQUOI (analyse du log du 08/10) : les composantes brutes étaient écrasées (embedding 0.96–0.98, mood 0.94–0.99,
 * danceability 1.00 partout) → les scores se jouaient à 0.001 près, le choix était du bruit. Chaque composante est
 * donc exprimée relativement au pool (z-score → tanh) : un candidat nettement plus proche que les autres obtient
 * ~0.9, un nettement plus éloigné ~0.1. Une composante dont l'écart-type sur le pool est quasi nul est déclarée
 * MORTE (aucune information) et son poids est redistribué — c'est le cas de la danceability saturée du jeu de données actuel.
 */
class PoolNormalization(
    private val stats: Map<String, Stat>,
) {
    class Stat(val mean: Float, val std: Float, val count: Int, val alive: Boolean)

    fun score(raw: RawAffinity): Affinity {
        val parts = HashMap<String, Float>()
        var num = 0f; var den = 0f
        fun comp(name: String, v: Float?, w: Float) {
            val st = stats[name]
            val n = if (st != null && st.alive && v != null) 0.5f + 0.5f * tanh(((v - st.mean) / st.std) / 2f) else 0.5f
            parts[name] = n
            if (st != null && st.alive) { num += w * n; den += w }
        }
        comp("emb", raw.emb, SessionProfiles.W_EMB)
        comp("mood", raw.mood, SessionProfiles.W_MOOD)
        comp("dance", raw.dance, SessionProfiles.W_DANCE)
        comp("bpm", raw.bpm, SessionProfiles.W_BPM)
        comp("style", raw.style, SessionProfiles.W_STYLE)
        comp("inst", raw.inst, SessionProfiles.W_INST)
        comp("key", raw.key, SessionProfiles.W_KEY)
        val total = if (den > 0f) num / den else 0.5f
        return Affinity(total, parts["emb"]!!, parts["mood"]!!, parts["dance"]!!, parts["bpm"]!!, parts["style"]!!, parts["inst"]!!, parts["key"]!!)
    }

    /** Santé des critères sur ce pool : σ et état (VIVANT / MORT). */
    fun describe(): String = listOf("emb", "mood", "dance", "bpm", "style", "inst", "key").joinToString(" ") { k ->
        val s = stats[k]
        if (s == null) "$k=∅" else "$k:σ=${"%.3f".format(s.std)}${if (s.alive) "" else "(MORT)"}"
    }

    fun deadComponents(): List<String> = stats.filter { !it.value.alive }.keys.toList()
}

object SessionProfiles {

    private const val NEUTRAL = 0.5f

    // Pondérations des composantes (renormalisées sur les composantes vivantes)
    // v3 : deux composantes « mixabilité » ajoutées (instruments, tonalité) ; somme toujours = 1,00.
    const val W_EMB = 0.45f
    const val W_MOOD = 0.22f
    const val W_DANCE = 0.06f
    const val W_BPM = 0.12f
    /** Le style "top" actuel est peu fiable (Speedcore attribué à de la pop, voir analyse) et s'auto-renforce : poids réduit. */
    const val W_STYLE = 0.04f
    /** Continuité de timbre : tags d'instruments Jamendo (jusqu'ici écrits en base mais jamais lus). */
    const val W_INST = 0.05f
    /** Compatibilité harmonique avec le dernier morceau (enchaînement mixable sans cacophonie), malus si deux morceaux très vocaux. */
    const val W_KEY = 0.06f
    /** Atténuation maximale de la composante tonalité quand le dernier morceau ET le candidat sont tous deux très vocaux (voix contre voix). */
    private const val VOICE_CLASH_MAX_PENALTY = 0.35f

    /** Écart-type minimal sur le pool pour qu'une composante soit considérée informative. */
    private const val MIN_STD = 0.02f
    private const val MIN_SAMPLES = 5
    private const val STD_FLOOR = 0.005f

    /**
     * v4 — Profil « CONTEXTE DE SÉANCE > récent » : mélange le profil de la séance entière ([contextIds], décroissance lente) avec celui
     * des derniers morceaux ([windowIds], forte récence), au poids [DjLookaheadConfig.SESSION_CONTEXT_WEIGHT] pour le contexte.
     *  - Mélangés : embedding, mood, énergie, valence, danceability, styles, instruments (ce qu'est la séance).
     *  - Gardés sur les DERNIERS morceaux : le BPM moyen (douceur de l'enchaînement et mix) et l'ancre tonalité/voix (le dernier morceau).
     * Séance courte (contexte ≤ fenêtre) : renvoie le profil des derniers morceaux, comme avant.
     */
    fun aggregateWithContext(
        windowIds: List<Long>,
        contextIds: List<Long>,
        features: Map<Long, ParsedFeatures>,
        contextWeight: Float = DjLookaheadConfig.SESSION_CONTEXT_WEIGHT,
    ): SessionProfile {
        val recent = aggregate(windowIds, features, DjLookaheadConfig.RECENCY_DECAY)
        if (contextIds.size <= windowIds.size) return recent
        val context = aggregate(contextIds, features, DjLookaheadConfig.SESSION_CONTEXT_DECAY)
        return blend(context, recent, contextWeight, contextIds.size)
    }

    internal fun blend(context: SessionProfile, recent: SessionProfile, contextWeight: Float, contextSize: Int): SessionProfile {
        val wc = contextWeight.coerceIn(0f, 1f)
        val wr = 1f - wc
        fun mix(a: Float?, b: Float?): Float? = if (a != null && b != null) wc * a + wr * b else a ?: b
        fun mixMap(a: Map<String, Float>, b: Map<String, Float>): Map<String, Float> {
            if (a.isEmpty()) return b
            if (b.isEmpty()) return a
            return (a.keys + b.keys).associateWith { wc * (a[it] ?: 0f) + wr * (b[it] ?: 0f) }
        }
        val ce = context.meanEmbedding
        val re = recent.meanEmbedding
        val emb = if (ce != null && re != null && ce.size == re.size) normalize(FloatArray(ce.size) { wc * ce[it] + wr * re[it] }) else ce ?: re
        return SessionProfile(
            songIds = recent.songIds,
            meanEmbedding = emb,
            embeddingCount = context.embeddingCount,
            meanMood = mixMap(context.meanMood, recent.meanMood),
            meanDanceability = mix(context.meanDanceability, recent.meanDanceability),
            meanBpm = recent.meanBpm ?: context.meanBpm,
            energy = wc * context.energy + wr * recent.energy,
            valence = wc * context.valence + wr * recent.valence,
            styleShare = mixMap(context.styleShare, recent.styleShare),
            meanInstruments = mixMap(context.meanInstruments, recent.meanInstruments),
            anchorKey = recent.anchorKey, anchorMode = recent.anchorMode, anchorVoice = recent.anchorVoice,
            contextSize = contextSize, contextWeight = wc,
        )
    }

    /**
     * Moyenne des caractéristiques de [windowIds] (ordre chronologique, doublons comptés). Morceaux sans features :
     * comptés dans la taille, sans contribution. [recencyDecay] : le plus ancien pèse decay^(n-1) × le plus récent (1.0 = moyenne simple).
     */
    fun aggregate(
        windowIds: List<Long>,
        features: Map<Long, ParsedFeatures>,
        recencyDecay: Float = DjLookaheadConfig.RECENCY_DECAY,
    ): SessionProfile {
        var embSum: FloatArray? = null
        var embCount = 0
        val moodSum = HashMap<String, Float>()
        var moodW = 0f
        var danceSum = 0f; var danceW = 0f
        var bpmSum = 0f; var bpmW = 0f
        var energySum = 0f; var valenceSum = 0f; var evW = 0f
        val styleW = HashMap<String, Float>()
        val instSum = HashMap<String, Float>()
        var instW = 0f
        var totalW = 0f
        val n = windowIds.size

        for ((i, id) in windowIds.withIndex()) {
            val w = recencyDecay.toDouble().pow((n - 1 - i).toDouble()).toFloat()
            totalW += w
            val f = features[id] ?: continue
            val e = f.embedding
            if (e != null) {
                var acc = embSum
                if (acc == null) {
                    acc = FloatArray(e.size)
                    embSum = acc
                }
                if (acc.size == e.size) {
                    for (k in e.indices) acc[k] = acc[k] + w * e[k]
                    embCount++
                }
            }
            if (f.mood.isNotEmpty()) {
                moodW += w
                for ((k, v) in f.mood) moodSum[k] = (moodSum[k] ?: 0f) + w * v
            }
            f.danceability?.let { danceSum += w * it; danceW += w }
            if (f.bpm > 0f) { bpmSum += w * f.bpm; bpmW += w }
            energySum += w * f.energy; valenceSum += w * f.valence; evW += w
            f.topStyle?.let { styleW[it] = (styleW[it] ?: 0f) + w }
            if (f.instruments.isNotEmpty()) {
                instW += w
                for ((k, v) in f.instruments) instSum[k] = (instSum[k] ?: 0f) + w * v
            }
        }
        // Ancre : le dernier morceau de la fenêtre dont on connaît la tonalité (c'est avec lui que le suivant sera enchaîné).
        var anchorKey: String? = null; var anchorMode: String? = null; var anchorVoice: Float? = null
        for (id in windowIds.asReversed()) {
            val f = features[id] ?: continue
            if (f.key != null) { anchorKey = f.key; anchorMode = f.mode; anchorVoice = f.voice; break }
        }
        return SessionProfile(
            songIds = windowIds,
            meanEmbedding = embSum.let { sumVec -> if (sumVec != null) normalize(sumVec) else null },
            embeddingCount = embCount,
            meanMood = if (moodW > 0f) moodSum.mapValues { it.value / moodW } else emptyMap(),
            meanDanceability = if (danceW > 0f) danceSum / danceW else null,
            meanBpm = if (bpmW > 0f) bpmSum / bpmW else null,
            energy = if (evW > 0f) energySum / evW else NEUTRAL,
            valence = if (evW > 0f) valenceSum / evW else NEUTRAL,
            styleShare = if (totalW > 0f) styleW.mapValues { it.value / totalW } else emptyMap(),
            meanInstruments = if (instW > 0f) instSum.mapValues { it.value / instW } else emptyMap(),
            anchorKey = anchorKey, anchorMode = anchorMode, anchorVoice = anchorVoice,
        )
    }

    /**
     * Centre des embeddings du pool (moyenne de vecteurs normalisés). Les embeddings EffNet sont tous positifs :
     * leurs cosinus sont écrasés vers 0.9+ et les morceaux "génériques" (proches de tout, effet de hub) gagnent.
     * Comparer APRÈS soustraction de ce centre (cosinus centré) restaure le pouvoir de discrimination.
     */
    fun poolCenter(candidates: Collection<ParsedFeatures>): FloatArray? {
        // Écriture volontairement explicite (variable locale non capturée, pas de `also`, pas de `/=` indexé) :
        // la version précédente ne compilait pas ("No set method providing array access").
        var sum: FloatArray? = null
        var count = 0
        for (c in candidates) {
            val e = c.embedding ?: continue
            var acc = sum
            if (acc == null) {
                acc = FloatArray(e.size)
                sum = acc
            }
            if (acc.size != e.size) continue
            for (k in e.indices) acc[k] = acc[k] + e[k]
            count++
        }
        val result = sum
        if (result == null || count == 0) return null
        val inv = 1f / count.toFloat()
        for (k in result.indices) result[k] = result[k] * inv
        return result
    }

    /** Composantes brutes du rapprochement [cand] ↔ [profile]. [center] = [poolCenter] (null → cosinus non centré). */
    fun raw(profile: SessionProfile, cand: ParsedFeatures?, center: FloatArray?): RawAffinity {
        if (cand == null) return RawAffinity(null, null, null, null, null, null, null)
        val pe = profile.meanEmbedding
        val ce = cand.embedding
        val emb = if (pe != null && ce != null && pe.size == ce.size) centeredCosine(pe, ce, center) else null
        val mood = if (profile.meanMood.isNotEmpty() && cand.mood.isNotEmpty()) moodCosine(profile.meanMood, cand.mood) else null
        val dance = if (profile.meanDanceability != null && cand.danceability != null)
            (1f - abs(profile.meanDanceability - cand.danceability)).coerceIn(0f, 1f) else null
        val bpm = if (profile.meanBpm != null && cand.bpm > 0f) MusicalCompatibility.bpmSimilarity(profile.meanBpm, cand.bpm) else null
        val style = if (cand.topStyle != null && profile.styleShare.isNotEmpty()) (profile.styleShare[cand.topStyle] ?: 0f) else null
        val inst = if (profile.meanInstruments.isNotEmpty() && cand.instruments.isNotEmpty()) moodCosine(profile.meanInstruments, cand.instruments) else null
        val key = harmonic(profile, cand)
        return RawAffinity(emb, mood, dance, bpm, style, inst, key)
    }

    /** Statistiques par composante sur le pool + détection des composantes MORTES. */
    fun normalizePool(raws: List<RawAffinity>): PoolNormalization {
        fun stat(values: List<Float>): PoolNormalization.Stat {
            if (values.size < MIN_SAMPLES) return PoolNormalization.Stat(NEUTRAL, 1f, values.size, false)
            val mean = values.average().toFloat()
            var v = 0f
            for (x in values) v += (x - mean) * (x - mean)
            val std = sqrt(v / values.size)
            return PoolNormalization.Stat(mean, std.coerceAtLeast(STD_FLOOR), values.size, std >= MIN_STD)
        }
        return PoolNormalization(
            mapOf(
                "emb" to stat(raws.mapNotNull { it.emb }),
                "mood" to stat(raws.mapNotNull { it.mood }),
                "dance" to stat(raws.mapNotNull { it.dance }),
                "bpm" to stat(raws.mapNotNull { it.bpm }),
                "style" to stat(raws.mapNotNull { it.style }),
                "inst" to stat(raws.mapNotNull { it.inst }),
                "key" to stat(raws.mapNotNull { it.key }),
            ),
        )
    }

    /**
     * Compatibilité harmonique du candidat avec le dernier morceau de la fenêtre (null si une tonalité est inconnue), atténuée jusqu'à
     * [VOICE_CLASH_MAX_PENALTY] quand les deux morceaux sont très vocaux (deux voix superposées = cacophonie à l'enchaînement).
     * Roue de Camelot ([MusicalCompatibility.camelotSimilarity]) : même règle que le planificateur F-Mix.
     */
    private fun harmonic(profile: SessionProfile, cand: ParsedFeatures): Float? {
        val ak = profile.anchorKey ?: return null
        val ck = cand.key ?: return null
        val sim = MusicalCompatibility.camelotSimilarity(ak, profile.anchorMode, ck, cand.mode)
        val av = profile.anchorVoice
        val cv = cand.voice
        val clash = if (av != null && cv != null) minOf(av, cv).coerceIn(0f, 1f) else 0f
        return (sim * (1f - VOICE_CLASH_MAX_PENALTY * clash)).coerceIn(0f, 1f)
    }

    fun normalize(v: FloatArray): FloatArray {
        var n = 0f
        for (x in v) n += x * x
        val norm = sqrt(n)
        if (norm < 1e-9f) return v
        return FloatArray(v.size) { v[it] / norm }
    }

    private fun centeredCosine(a: FloatArray, b: FloatArray, center: FloatArray?): Float {
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) {
            val x = a[i] - (center?.getOrNull(i) ?: 0f)
            val y = b[i] - (center?.getOrNull(i) ?: 0f)
            dot += x * y; na += x * x; nb += y * y
        }
        val d = sqrt(na) * sqrt(nb)
        return if (d < 1e-9f) 0f else (dot / d).coerceIn(-1f, 1f)
    }

    /** Cosinus sur l'union des tags (tag absent = 0). */
    private fun moodCosine(a: Map<String, Float>, b: Map<String, Float>): Float {
        var dot = 0f; var na = 0f; var nb = 0f
        for ((k, v) in a) { na += v * v; dot += v * (b[k] ?: 0f) }
        for ((_, v) in b) nb += v * v
        val denom = sqrt(na) * sqrt(nb)
        return if (denom < 1e-6f) NEUTRAL else (dot / denom).coerceIn(0f, 1f)
    }
}