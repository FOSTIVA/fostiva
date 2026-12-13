package com.fostiva.app.shuffle

import com.fostiva.app.ai.AiDjConstants
import com.fostiva.app.data.model.SongFeatures
import com.fostiva.app.data.model.cosineSimArray
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Fostiva — Smart Shuffle DJ IA : Calcul de similarité v4
 *
 * ═══════════════════════════════════════════════════════════════════════
 * POURQUOI LES VERSIONS PRÉCÉDENTES ÉCHOUAIENT
 * ═══════════════════════════════════════════════════════════════════════
 *
 * Reggaeton (Con Calma) ↔ Afrobeats (Babatchaï) :
 *   → BPM proches (98-108), voix masculines, énergie forte, mode majeur
 *   → MFCC seul ne discrimine pas assez : les deux ont des basses lourdes
 *     et un spectral centroid similaire.
 *   → Notre seuil de 0.50 était trop bas.
 *
 * Noël (Rockin' Around) dans un flux Afro :
 *   → Après plusieurs pistes, le vecteur de contexte de session dérive
 *     vers des valeurs neutres → n'importe quelle piste "énergique-majeure"
 *     peut franchir le seuil.
 *   → Il manquait un veto dur sur la distance MFCC absolue.
 *
 * ═══════════════════════════════════════════════════════════════════════
 * SOLUTIONS IMPLÉMENTÉES
 * ═══════════════════════════════════════════════════════════════════════
 *
 * 1. VETO MFCC ABSOLU (styleVeto)
 *    Distance cosinus MFCC > MFCC_HARD_VETO → score = 0.0, candidat éliminé.
 *    Le timbre spectral est le discriminant de "famille stylistique" le plus
 *    fiable sans ML embarqué. Reggaeton/Afro/Noël ont des MFCC très distincts
 *    sur des catalogues de 50+ pistes.
 *
 * 2. RHYTHM FINGERPRINT (rhythmFingerprint)
 *    - Densité d'onsets normalisée : mesure l'intensité rythmique globale
 *    - Ratio basse fréquence : proportion d'énergie sous 200 Hz (kick heavy)
 *    - Syncopation proxy : variance du ZCR sur fenêtres (rythmes syncopés = ZCR
 *      très variable vs musique pop régulière = ZCR stable)
 *    Afrobeats = haute densité + kick dominant + haute syncopation
 *    Reggaeton  = densité moyenne + kick moyen + syncopation modérée
 *    Noël Pop   = densité faible + peu de kick + syncopation faible
 *    → Poids 20% dans le score final.
 *
 * 3. ANCRAGE DE SESSION RENFORCÉ (dans SmartShuffleEngine)
 *    Score = 0.65 × sim(piste_courante, candidat) + 0.35 × sim(contexte_session, candidat)
 *    Seuil minimum relevé à 0.62 (vs 0.50 avant).
 *    → Le vecteur de session ancre le style global depuis la première piste.
 *
 * 4. LOOK-AHEAD ENRICHI
 *    Vérifie que les 3 meilleurs successeurs du candidat ont un score > 0.58.
 *    Si aucun successeur viable → candidat éliminé.
 *    Évite les culs-de-sac stylistiques (piste qui "passe" mais qui mène vers
 *    une zone musicale incompatible avec la suite).
 *
 * 5. PÉNALITÉ DOUBLE-DISTANCE
 *    Nouveauté : pénalité additionnelle si dist_mfcc(a, b) > 0.35 ET
 *    dist_mfcc(context, b) > 0.35 simultanément.
 *    Les deux conditions ensemble = rupture stylistique certaine.
 *
 * Fonctions pures — testables sans Android.
 *
 * AJOUT v5 — DJ IA (EffNet-Discogs + MusiCNN) :
 *   Voir la section "DJ IA" plus bas. [bestSimilarity] est le nouveau point
 *   d'entrée à utiliser côté SmartShuffleEngine : il choisit automatiquement
 *   entre le pipeline IA (si les deux pistes ont des embeddings) et le
 *   pipeline mathématique v4 ci-dessus (repli).
 */
object SimilarityCalculator {

    // ── Seuils de veto ────────────────────────────────────────────────

    /**
     * Distance MFCC cosinus au-delà de laquelle un candidat est bloqué.
     * Réglé empiriquement pour séparer Afro/Reggaeton/Pop/Noël.
     * 0 = identique, 1 = complètement différent.
     */
    const val MFCC_HARD_VETO = 0.42f

    /**
     * Pénalité appliquée quand dist_mfcc(a,b) ET dist_mfcc(context,b) > 0.35.
     * Rupture stylistique confirmée par double divergence.
     */
    private const val DOUBLE_DIVERGENCE_THRESHOLD = 0.35f
    private const val DOUBLE_DIVERGENCE_PENALTY   = 0.25f

    // ── Poids par famille ─────────────────────────────────────────────

    data class Weights(
        val mfcc           : Float = 0.24f,   // timbre — proxy embedding principal
        val rhythm         : Float = 0.20f,   // fingerprint rythmique (nouveau)
        val chroma         : Float = 0.14f,   // harmonie
        val mood           : Float = 0.12f,   // valence + arousal
        val spectrum       : Float = 0.08f,   // spectre (centroïde, rolloff, flux, ZCR)
        val energy         : Float = 0.08f,   // dynamique (RMS, loudness, harmonic)
        val key            : Float = 0.06f,   // tonalité Camelot
        val bpm            : Float = 0.04f,   // tempo (aide secondaire seulement)
        val vocals         : Float = 0.04f,   // présence de voix
    ) {
        val total get() = mfcc + rhythm + chroma + mood + spectrum + energy + key + bpm + vocals
        fun isValid() = total in 0.98f..1.02f
    }

    val DEFAULT_WEIGHTS = Weights()

    // ── Score principal ───────────────────────────────────────────────

    /**
     * Score de similarité DJ entre [a] et [b], avec contexte de session [sessionContext].
     *
     * Retourne 0.0 immédiatement si le veto MFCC est déclenché.
     *
     * @param a             Piste courante
     * @param b             Candidat
     * @param sessionContext Vecteur moyen de la session (null = utilise a seul)
     * @param weights       Poids personnalisables
     */
    fun similarity(
        a              : SongFeatures,
        b              : SongFeatures,
        sessionContext : SongFeatures? = null,
        weights        : Weights       = DEFAULT_WEIGHTS,
    ): Float {

        // ── 1. Veto MFCC absolu ───────────────────────────────────────
        val mfccDist = 1f - a.cosineSimilarityMfcc(b)
        if (mfccDist > MFCC_HARD_VETO) return 0f

        // ── 2. Veto double-divergence (session + piste courante) ──────
        val sessionMfccDist = if (sessionContext != null)
            1f - sessionContext.cosineSimilarityMfcc(b) else 0f

        if (mfccDist > DOUBLE_DIVERGENCE_THRESHOLD && sessionMfccDist > DOUBLE_DIVERGENCE_THRESHOLD)
            return 0f  // Rupture stylistique confirmée → veto

        // ── 3. Calcul des similarités individuelles ───────────────────
        val simMfcc    = 1f - mfccDist
        val simRhythm  = rhythmSimilarity(a, b)
        val simChroma  = a.cosineSimilarityChroma(b)
        val simMood    = moodSimilarity(a, b)
        val simSpectrum= spectrumSimilarity(a, b)
        val simEnergy  = energySimilarity(a, b)
        val simKey     = keySimilarity(a.musicalKey, a.mode, b.musicalKey, b.mode)
        val simBpm     = bpmSimilarity(a.bpm, b.bpm, a.tempoConfidence, b.tempoConfidence)
        val simVocals  = vocalsSimilarity(a.hasVocals, b.hasVocals)

        // ── 4. Formule log-bayésienne ─────────────────────────────────
        fun logSim(s: Float): Float = ln(s.coerceIn(1e-4f, 1f) + 1f)

        val score = (weights.mfcc    * logSim(simMfcc)   +
                weights.rhythm  * logSim(simRhythm)  +
                weights.chroma  * logSim(simChroma)  +
                weights.mood    * logSim(simMood)    +
                weights.spectrum* logSim(simSpectrum)+
                weights.energy  * logSim(simEnergy)  +
                weights.key     * logSim(simKey)     +
                weights.bpm     * logSim(simBpm)     +
                weights.vocals  * logSim(simVocals)) /
                (weights.total   * logSim(1f))

        // ── 5. Pénalité double-divergence partielle ───────────────────
        val penalty = if (mfccDist > DOUBLE_DIVERGENCE_THRESHOLD &&
            sessionMfccDist > DOUBLE_DIVERGENCE_THRESHOLD * 0.75f)
            DOUBLE_DIVERGENCE_PENALTY else 0f

        return (score - penalty).coerceIn(0f, 1f)
    }

    /** Overload de compatibilité sans contexte de session. */
    fun similarity(a: SongFeatures, b: SongFeatures, weights: Weights): Float =
        similarity(a, b, null, weights)

    fun distance(a: SongFeatures, b: SongFeatures,
                 sessionContext: SongFeatures? = null,
                 weights: Weights = DEFAULT_WEIGHTS): Float =
        1f - similarity(a, b, sessionContext, weights)

    // ═══════════════════════════════════════════════════════════════════
    // DJ IA — EffNet-Discogs (filtrage style) + MusiCNN (ambiance/énergie)
    // ═══════════════════════════════════════════════════════════════════
    //
    // Remplace le pipeline mathématique ci-dessus quand les deux pistes ont
    // été analysées par l'IA (voir AiDjEmbeddingExtractor / AiDjAnalysisWorker).
    // Architecture "travail d'équipe" (et non 40/40/20 arithmétique) :
    //
    //   1. FILTRAGE (EffNet-Discogs) : similarité cosinus entre embeddings de
    //      style. En dessous du seuil → veto dur, candidat écarté (même logique
    //      que le veto MFCC ci-dessus, mais sur un embedding appris — bien plus
    //      fiable pour discriminer les sous-genres).
    //
    //   2. ÉVOLUTION (MusiCNN) : parmi les survivants du filtre EffNet, on
    //      classe par cohérence d'ambiance (similarité cosinus des 50 tags
    //      mood/genre) + un léger bonus si l'énergie dérivée progresse
    //      doucement (jamais un saut brutal, jamais plate non plus).
    //
    //   3. AJUSTEMENT FIN (BPM + tonalité) : les embeddings ne capturent pas
    //      la compatibilité de mixage pur (tempo, gamme). On garde le calcul
    //      maison existant (bpmSimilarity / keySimilarity) comme correcteur
    //      final à faible poids — c'est un signal fiable et peu coûteux que
    //      ni EffNet ni MusiCNN ne modélisent explicitement.
    //
    // Si l'une des deux pistes n'a pas d'embedding IA (modèles pas installés,
    // ou piste pas encore analysée), on retombe intégralement sur similarity()
    // (pipeline mathématique v4 ci-dessus) — voir [bestSimilarity].

    /** true si les DEUX pistes ont au moins un embedding IA exploitable. */
    fun hasAiFeatures(a: SongFeatures, b: SongFeatures): Boolean =
        (a.effnetEmbedding != null || a.musicnnTags != null) &&
                (b.effnetEmbedding != null || b.musicnnTags != null)

    /**
     * Point d'entrée unique du DJ : bascule automatiquement entre le pipeline
     * IA (EffNet + MusiCNN) et le pipeline mathématique v4 selon la
     * disponibilité des embeddings. C'est CETTE fonction que
     * [SmartShuffleEngine] doit appeler — jamais [similarity] ou [aiSimilarity]
     * directement.
     */
    /**
     * FIX v6 (2026-07-22) — auparavant un pur switch : IA à 100% dès que
     * disponible, math à 100% sinon. Problème : si le pipeline IA produit
     * des embeddings de qualité imparfaite (jamais validés — voir
     * IA_DJ_SETUP.md), TOUTE la décision reposait sur un signal potentiellement
     * mauvais, sans filet de sécurité — d'où des transitions "sans aucune
     * cohérence musicale" rapportées.
     *
     * Maintenant : quand les deux pistes ont des embeddings IA, on calcule
     * TOUJOURS le score mathématique EN PLUS, et on mélange les deux selon
     * [aiTrust] (70% IA / 30% math par défaut). Le calcul maison agit comme
     * un plancher de cohérence — même si l'IA se trompe sur un candidat, le
     * score final ne s'effondre jamais complètement dans l'absurde. Ajuste
     * `ai_trust` dans smart_shuffle_weights.json (0.0 = 100% maison, 1.0 =
     * 100% IA) pendant que tu valides la qualité des embeddings.
     */
    fun bestSimilarity(
        a              : SongFeatures,
        b              : SongFeatures,
        sessionContext : SongFeatures? = null,
        mathWeights    : Weights       = DEFAULT_WEIGHTS,
        aiWeights      : AiWeights     = DEFAULT_AI_WEIGHTS,
        effnetVeto     : Float         = EFFNET_HARD_VETO_COS_SIM,
        aiTrust        : Float         = DEFAULT_AI_TRUST,
    ): Float {
        val mathScore = similarity(a, b, sessionContext, mathWeights)
        if (!hasAiFeatures(a, b)) return mathScore

        val aiScore = aiSimilarity(a, b, sessionContext, aiWeights, effnetVeto)
        return (aiTrust * aiScore + (1f - aiTrust) * mathScore).coerceIn(0f, 1f)
    }

    /** Poids par défaut de l'IA dans le blend IA/math — voir [bestSimilarity]. */
    const val DEFAULT_AI_TRUST = 0.70f

    /** Seuil de similarité cosinus EffNet en dessous duquel un candidat est pénalisé. */
    const val EFFNET_HARD_VETO_COS_SIM = 0.35f

    data class AiWeights(
        val effnet  : Float = 0.55f,  // filtrage stylistique — le plus déterminant
        val musicnn : Float = 0.30f,  // cohérence d'ambiance / progression d'énergie
        val bpmKey  : Float = 0.15f,  // ajustement fin mixage (tempo/tonalité)
    ) {
        val total get() = effnet + musicnn + bpmKey
        fun isValid() = total in 0.98f..1.02f
    }

    val DEFAULT_AI_WEIGHTS = AiWeights()

    /**
     * Score de similarité DJ basé sur EffNet-Discogs + MusiCNN.
     * Retourne 0.0 si le veto de style EffNet est déclenché.
     */
    fun aiSimilarity(
        a              : SongFeatures,
        b              : SongFeatures,
        sessionContext : SongFeatures? = null,
        weights        : AiWeights     = DEFAULT_AI_WEIGHTS,
        effnetVeto     : Float         = EFFNET_HARD_VETO_COS_SIM,
    ): Float {
        // ── 1. Filtrage EffNet (famille stylistique) ────────────────────
        // FIX v6 (2026-07-22) — le veto était un COUPERET (return 0f) : en
        // dessous du seuil, TOUS les candidats tombaient exactement à 0,
        // indiscernables les uns des autres. Si les embeddings sont même
        // légèrement mal calibrés (pipeline mel-spectrogram/modèle non
        // validé, cf. IA_DJ_SETUP.md étape de validation), la quasi-totalité
        // des paires de morceaux se retrouve sous le seuil → le "choix" du
        // DJ devient un tirage au sort parmi des scores tous identiques à 0.
        // C'est très probablement la cause du comportement "aléatoire" observé.
        //
        // Maintenant : pénalité forte (÷ 6) mais GRADUÉE — un candidat sous
        // le seuil reste nettement désavantagé, mais l'ordre relatif entre
        // plusieurs "mauvais" candidats est préservé au lieu de s'effondrer
        // tous à zéro. Combiné au blend avec le calcul maison (voir
        // [bestSimilarity]), ça évite l'effondrement en choix aléatoire même
        // si les embeddings IA sont de qualité imparfaite.
        val effnetA = a.effnetEmbedding
        val effnetB = b.effnetEmbedding
        val effnetSim: Float? = if (effnetA != null && effnetB != null) {
            val sim = cosineSimArray(effnetA, effnetB)
            if (sim < effnetVeto) sim / 6f else sim
        } else null

        // Pénalité de session (même esprit que le veto MFCC, transposé) —
        // graduée elle aussi, plus de "return 0f" sec.
        val sessionEffnet = sessionContext?.effnetEmbedding
        val sessionPenalty: Float = if (effnetSim != null && sessionEffnet != null && effnetB != null) {
            val sessionSim = cosineSimArray(sessionEffnet, effnetB)
            if (effnetSim < effnetVeto * 1.2f && sessionSim < effnetVeto * 1.2f) 0.4f else 1f
        } else 1f

        // ── 2. Évolution MusiCNN (ambiance + progression d'énergie douce) ─
        val musicnnA = a.musicnnTags
        val musicnnB = b.musicnnTags
        val musicnnScore: Float? = if (musicnnA != null && musicnnB != null) {
            val tagSim = cosineSimArray(musicnnA, musicnnB)
            val energyA = musicnnEnergyScore(musicnnA)
            val energyB = musicnnEnergyScore(musicnnB)
            val delta   = energyB - energyA
            // Bonus maximal pour une légère progression (+0.03 à +0.15) — jamais un
            // saut brutal, jamais complètement plat. Symétrique mais atténué en
            // cas de baisse (une descente d'énergie douce reste acceptable pour
            // "reposer" la session, contrairement à une remontée cassée).
            val trendBonus = when {
                delta in 0.03f..0.15f  -> 0.10f
                delta in -0.10f..0.03f -> 0.04f
                else                    -> -0.06f * (abs(delta) - 0.15f).coerceAtLeast(0f)
            }
            (tagSim + trendBonus).coerceIn(0f, 1f)
        } else null

        // ── 3. Ajustement fin BPM + tonalité (calcul maison, poids réduit) ─
        val bpmSim = bpmSimilarity(a.bpm, b.bpm, a.tempoConfidence, b.tempoConfidence)
        val keySim = keySimilarity(a.musicalKey, a.mode, b.musicalKey, b.mode)
        val mixSim = bpmSim * 0.5f + keySim * 0.5f

        // ── 4. Composition pondérée — ne renormalise que sur les signaux
        // effectivement disponibles (ex: MusiCNN pas encore analysé → on
        // redistribue son poids sur EffNet + mix, plutôt que de pénaliser
        // artificiellement le candidat).
        var weightedSum = 0f
        var weightTotal = 0f
        if (effnetSim != null) { weightedSum += weights.effnet * effnetSim; weightTotal += weights.effnet }
        if (musicnnScore != null) { weightedSum += weights.musicnn * musicnnScore; weightTotal += weights.musicnn }
        weightedSum += weights.bpmKey * mixSim
        weightTotal += weights.bpmKey

        if (weightTotal <= 0f) return similarity(a, b, sessionContext) // filet de sécurité

        return ((weightedSum / weightTotal) * sessionPenalty).coerceIn(0f, 1f)
    }

    /**
     * Score d'énergie/ambiance festive ∈ [0,1] dérivé des 50 tags MusiCNN
     * (moyenne pondérée des tags "haute énergie" moins les tags "basse énergie").
     */
    fun musicnnEnergyScore(tags: FloatArray): Float {
        var high = 0f
        var low  = 0f
        AiDjConstants.MUSICNN_TAG_LABELS.forEachIndexed { i, label ->
            if (i >= tags.size) return@forEachIndexed
            when (label) {
                in AiDjConstants.HIGH_ENERGY_TAGS -> high += tags[i]
                in AiDjConstants.LOW_ENERGY_TAGS  -> low  += tags[i]
            }
        }
        return ((high - low + 1f) / 2f).coerceIn(0f, 1f)
    }

    fun aiDistance(a: SongFeatures, b: SongFeatures,
                   sessionContext: SongFeatures? = null,
                   weights: AiWeights = DEFAULT_AI_WEIGHTS): Float =
        1f - aiSimilarity(a, b, sessionContext, weights)

    // ── Rhythm Fingerprint (NOUVEAU — clé de la discrimination genre) ─

    /**
     * Similarité rythmique basée sur 3 marqueurs discriminants :
     *
     *  a) Densité d'onsets normalisée (spectralFlux proxy)
     *     Afrobeats = très dense (0.7+), Noël pop = modéré (0.4-0.5)
     *
     *  b) Dominance basse fréquence (harmonicRatio inverse)
     *     Reggaeton/Afro = kick très dominant (harmonicRatio bas < 0.45)
     *     Pop/Rock = plus équilibré (harmonicRatio > 0.55)
     *     Noël = orchestral, harmonicRatio élevé (0.65+)
     *
     *  c) Syncopation proxy (ZCR variance — encodée via zeroCrossingRate)
     *     Syncopation forte (Afro, Reggaeton) = ZCR élevé et variable
     *     Musique régulière (Noël, Pop) = ZCR faible et stable
     *
     * Ces trois combinés créent un fingerprint rythmique qui sépare bien
     * les familles stylistiques sans nécessiter de ML.
     */
    fun rhythmSimilarity(a: SongFeatures, b: SongFeatures): Float {
        // a) Densité d'onsets (via spectralFlux — corrélé aux onsets)
        val densitySim = 1f - abs(a.spectralFlux - b.spectralFlux).coerceIn(0f, 1f)

        // b) Dominance basse fréquence (kick heaviness)
        //    harmonicRatio faible = percussion dominante = kick heavy
        val kickA = 1f - a.harmonicRatio   // 0=harmonique, 1=percussif
        val kickB = 1f - b.harmonicRatio
        val kickSim = 1f - abs(kickA - kickB).coerceIn(0f, 1f)

        // c) Syncopation proxy (ZCR élevé = rythme irrégulier/syncopé)
        val syncSim = 1f - abs(a.zeroCrossingRate - b.zeroCrossingRate).coerceIn(0f, 1f)

        // d) BPM pattern : pistes à tempo double/moitié = patterns différents
        //    (Afro 100 BPM ≠ Noël 120 BPM, même si "proches")
        val bpmDiff = if (a.bpm > 0f && b.bpm > 0f) abs(a.bpm - b.bpm) else 30f
        val bpmPatternSim = (1f - (bpmDiff / 40f)).coerceIn(0f, 1f)

        // Pondération : kick heaviness est le meilleur discriminant genre
        return (densitySim   * 0.25f +
                kickSim      * 0.35f +
                syncSim      * 0.25f +
                bpmPatternSim* 0.15f).coerceIn(0f, 1f)
    }

    // ── Similarités individuelles ─────────────────────────────────────

    fun bpmSimilarity(
        bpmA: Float, bpmB: Float,
        confA: Float = 0.5f, confB: Float = 0.5f,
    ): Float {
        if (bpmA <= 0f || bpmB <= 0f) return 0.5f
        val conf   = ((confA + confB) / 2f).coerceIn(0.1f, 1f)
        val direct = abs(bpmA - bpmB)
        val rawSim = when {
            direct < 5f  -> 1.0f
            direct < 20f -> 1f - direct / 20f
            direct < 40f -> 0.2f
            else -> {
                val ratio = if (bpmA > bpmB) bpmA / bpmB else bpmB / bpmA
                when {
                    abs(ratio - 2f)   < 0.1f -> 0.5f
                    abs(ratio - 1.5f) < 0.1f -> 0.3f
                    else -> 0f
                }
            }
        }
        return 0.5f + (rawSim - 0.5f) * conf
    }

    fun spectrumSimilarity(a: SongFeatures, b: SongFeatures): Float {
        val simCentroid = 1f - abs(a.spectralCentroid - b.spectralCentroid)
        val simRolloff  = 1f - abs(a.spectralRolloff  - b.spectralRolloff)
        val simFlux     = 1f - abs(a.spectralFlux     - b.spectralFlux)
        val simZcr      = 1f - abs(a.zeroCrossingRate - b.zeroCrossingRate)
        return (simCentroid * 0.35f + simRolloff * 0.25f +
                simFlux * 0.25f + simZcr * 0.15f).coerceIn(0f, 1f)
    }

    fun energySimilarity(a: SongFeatures, b: SongFeatures): Float {
        val simRms      = 1f - abs(a.energyRms     - b.energyRms).coerceIn(0f, 1f)
        val simLoudness = 1f - abs(a.loudnessLufs  - b.loudnessLufs).coerceIn(0f, 1f)
        val simHarmonic = 1f - abs(a.harmonicRatio - b.harmonicRatio).coerceIn(0f, 1f)
        return (simRms * 0.45f + simLoudness * 0.30f + simHarmonic * 0.25f).coerceIn(0f, 1f)
    }

    fun moodSimilarity(a: SongFeatures, b: SongFeatures): Float {
        val simValence = 1f - abs(a.valence - b.valence).coerceIn(0f, 1f)
        val simArousal = 1f - abs(a.arousal - b.arousal).coerceIn(0f, 1f)
        return (simValence * 0.60f + simArousal * 0.40f).coerceIn(0f, 1f)
    }

    fun vocalsSimilarity(vocalsA: Boolean, vocalsB: Boolean): Float =
        if (vocalsA == vocalsB) 1.0f else 0.25f  // Pénalité plus forte que v3

    fun keySimilarity(
        keyA: String?, modeA: String?,
        keyB: String?, modeB: String?,
    ): Float {
        if (keyA == null || keyB == null) return 0.5f
        if (keyA == keyB && modeA == modeB) return 1.0f
        val semisA = keyToSemitones(keyA)
        val semisB = keyToSemitones(keyB)
        if (semisA < 0 || semisB < 0) return 0.5f
        val interval = circularDistance(semisA, semisB, 12)
        return when {
            interval == 0               -> 1.0f
            interval == 3 && modeA != modeB -> 0.78f
            interval == 7 || interval == 5  -> 0.82f
            interval == 2 || interval == 10 -> 0.52f
            interval == 4 || interval == 8  -> 0.35f
            else                            -> 0.08f
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────

    private val KEY_SEMITONES = mapOf(
        "C" to 0, "C#" to 1, "D" to 2, "D#" to 3, "E" to 4,
        "F" to 5, "F#" to 6, "G" to 7, "G#" to 8, "A" to 9,
        "A#" to 10, "B" to 11,
        "Db" to 1, "Eb" to 3, "Gb" to 6, "Ab" to 8, "Bb" to 10,
    )

    private fun keyToSemitones(key: String): Int = KEY_SEMITONES[key] ?: -1

    private fun circularDistance(a: Int, b: Int, modulus: Int): Int {
        val diff = abs(a - b) % modulus
        return minOf(diff, modulus - diff)
    }
}