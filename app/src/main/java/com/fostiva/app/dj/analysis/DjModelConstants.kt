package com.fostiva.app.dj.analysis

/**
 * Fostiva — DJ IA : constantes du module.
 *
 * NE DUPLIQUE PAS com.fostiva.app.ai.AiDjConstants (EFFNET_MODEL_ASSET,
 * MUSICNN_MODEL_ASSET, tailles d'embedding...) — ce module réutilise ces constantes
 * directement depuis le package `ai` existant (voir DjDeepAnalysisWorker).
 *
 * Ici : uniquement ce qui est NOUVEAU et spécifique au module DJ IA (têtes de
 * classification pré-entraînées Essentia, à placer par l'utilisateur dans
 * assets/dj/ — voir chaque constante ASSET ci-dessous pour le nom de fichier exact
 * attendu).
 */
object DjModelConstants {

    // ── Fusionné depuis l'ancien ai/AiDjConstants.kt (supprimé — voir discussion) ──
    // Constantes du pipeline d'embedding EffNet-Discogs/MusiCNN, nécessaires à
    // DjEmbeddingExtractor (déplacé depuis ai/AiDjEmbeddingExtractor.kt). Chemins
    // d'assets INCHANGÉS (assets/models/, pas déplacés — déjà présents chez l'utilisateur).
    const val EFFNET_MODEL_ASSET = "models/discogs_effnet.tflite"
    const val MUSICNN_MODEL_ASSET = "models/msd_musicnn.onnx"
    const val EFFNET_PATCH_SIZE = 128
    const val EFFNET_EMBEDDING_SIZE = 1280
    const val MUSICNN_PATCH_SIZE = 187
    const val MUSICNN_TAG_COUNT = 50
    const val MEL_SAMPLE_RATE = 16000
    // NOTE : MUSICNN_TAG_LABELS/HIGH_ENERGY_TAGS/LOW_ENERGY_TAGS de l'ancien fichier
    // ne sont PAS repris — ils ne servaient qu'à l'ancien SimilarityCalculator
    // (supprimé). Le rôle "énergie/humeur" est repris par mtg_jamendo_moodtheme
    // (voir MoodThemeTags), plus riche (56 tags vs 50 tags MusiCNN génériques).

    // ── Têtes de classification pré-entraînées (Essentia model zoo) ────────
    // Convertties par l'utilisateur depuis le .pb officiel vers .tflite.
    // Entrée attendue : embedding EffNet-Discogs, [1, 1280] float32.
    // Sortie attendue : probabilités softmax, [1, N] float32.
    // Si le fichier est absent des assets, la tête correspondante est simplement
    // ignorée (dégradation propre, jamais de plantage — voir PretrainedHeadsExtractor).

    // CORRECTIF (voir discussion — capture d'écran des assets) : tous les modèles
    // sont dans assets/models/ (pas assets/dj/) — même dossier que discogs_effnet.tflite
    // et msd_musicnn.onnx. Aligné ici pour que TFLiteHeadRunner les trouve enfin.
    const val ASSET_DIR = "models"

    const val GENRE_DISCOGS400_ASSET = "$ASSET_DIR/genre_discogs400.tflite"
    const val GENRE_DISCOGS400_LABELS_ASSET = "$ASSET_DIR/genre_discogs400_labels.json"
    const val GENRE_DISCOGS400_CLASS_COUNT = 400

    // ── Correction (voir discussion) : pas de têtes binaires séparées par humeur ni de
    // modèle danceability dédié dans le zoo officiel Essentia. Un seul modèle
    // multi-label (sortie Sigmoid, 56 tags) couvre l'humeur/thème, un autre les
    // instruments détectés. danceability reste indisponible — géré en valeur neutre
    // (voir MetadataFallback), rien à télécharger pour ça.
    const val MOOD_THEME_ASSET = "$ASSET_DIR/mtg_jamendo_moodtheme.tflite"
    const val MOOD_THEME_LABELS_ASSET = "$ASSET_DIR/mtg_jamendo_moodtheme_labels.json"
    const val MOOD_THEME_CLASS_COUNT = 56

    const val INSTRUMENT_ASSET = "$ASSET_DIR/mtg_jamendo_instrument.tflite"
    const val INSTRUMENT_LABELS_ASSET = "$ASSET_DIR/mtg_jamendo_instrument_labels.json"
    const val INSTRUMENT_CLASS_COUNT = 40

    /** Seuil au-delà duquel un tag mood/thème ou instrument est considéré "présent" (sortie Sigmoid, pas Softmax). */
    const val MULTI_LABEL_THRESHOLD = 0.15f
    const val MOOD_THEME_TOP_N = 15

    /**
     * Seuils de disponibilité du DJ IA — source unique : voir [DjReadiness] (DjPlaybackController, DjReadinessNotifier, worker, réglages).
     *
     * Règle : le DJ IA ne peut être ACTIVÉ que si la deep analysis a couvert au moins 70 % de la bibliothèque OU au moins 4 000 morceaux
     * (le plus petit des deux), et si l'index (graphe KNN) suit. Avant : 30 morceaux — le DJ choisissait alors parmi trop peu de
     * candidats et produisait des suites de morceaux de très faible qualité.
     */
    const val MIN_ANALYZED_FRACTION_FOR_READY = 0.70
    const val MIN_ANALYZED_ABSOLUTE_FOR_READY = 4_000
    /** L'index peut retarder l'analyse de quelques morceaux (reconstruction périodique) : on exige au moins cette part du seuil d'analyse. */
    const val MIN_INDEXED_FRACTION_OF_REQUIRED = 0.90
    /** Planchers pour les très petites bibliothèques (jamais plus que la bibliothèque entière) et seuil de rattrapage d'un index vide. */
    const val MIN_ANALYZED_SONGS_FOR_READY = 30
    const val MIN_INDEXED_SONGS_FOR_READY = 30

    // ── Danceability (trouvé par l'utilisateur — modèle réel, Softmax 2 classes) ──
    // Contrairement aux 3 modèles ci-dessus (Sigmoid, multi-label), celui-ci est un
    // Softmax classique à 2 classes complémentaires : ["danceable", "not_danceable"].
    // output[0] = P(danceable), output[1] = P(not_danceable) = 1 - output[0].
    const val DANCEABILITY_ASSET = "$ASSET_DIR/danceability.tflite"
    const val DANCEABILITY_CLASS_COUNT = 2
    const val INSTRUMENT_TOP_N = 10

    // ── Grille de battements / structure ────────────────────────────────────
    /** Nombre de décalages de phase testés lors de l'alignement de la grille de battements. */
    const val BEAT_PHASE_CANDIDATES = 20

    /** Taille de fenêtre (frames MFCC) pour la matrice d'auto-similarité structurelle. */
    const val STRUCTURE_FRAME_WINDOW = 6

    /** Fraction de la piste (début/fin) explorée pour trouver un point de mix sûr. */
    const val STRUCTURE_EDGE_SEARCH_FRACTION = 0.35f

    // ── Index / clustering ───────────────────────────────────────────────────
    /** Taille de cluster cible (voir PLAN_DJ_AI_Fostiva.md §4 pour la formule k = ceil(N / 200)). */
    const val TARGET_CLUSTER_SIZE = 200
    const val KNN_DIRECT_NEIGHBORS = 100
    const val KNN_SECOND_PASS_NEIGHBORS = 30
    const val CLUSTER_NEIGHBORS_QUERIED = 5
    const val KMEANS_SEED = 42L
    const val KMEANS_MAX_ITERATIONS = 25

    // ── Session / planificateur ──────────────────────────────────────────────
    // CORRECTIF (voir discussion — "remonte légèrement" après confirmation que le
    // garde anti-concurrence règle le vrai problème) : 1+3+9=13 appels au lieu de 7,
    // ~15-20s. Toujours largement sous la durée minimale d'un morceau (>30s).
    const val SESSION_PLANNER_BEAM_WIDTH = 4
    const val SESSION_PLANNER_DEPTH = 3

    // ── Personnalisation (bornée) ──────────────────────────────────────────
    /** v4 : 0,02 → 0,012. Les préférences apprises (skips / écoutes complètes) s'installent plus lentement : une série récente ne retourne plus le goût du DJ. */
    const val PERSONALIZATION_LEARNING_RATE = 0.012f
    const val PERSONALIZATION_L2_REGULARIZATION = 0.01f
    /**
     * Contribution maximale de la personnalisation, en fraction du score de base.
     * v5 : 0,12 → 0,10 (allègement léger : ne pas enfermer l'utilisateur dans ses habitudes quand il change de style).
     * v4 : 0,22 → 0,12 — les préférences de l'utilisateur nuancent le choix mais ne priment plus sur le CONTEXTE DE SÉANCE
     * (voir DjLookaheadConfig.SESSION_CONTEXT_WEIGHT).
     */
    const val PERSONALIZATION_MAX_RELATIVE_ADJUSTMENT = 0.10f

    // ── Transition ───────────────────────────────────────────────────────────
    /** Durées de fondu — volontairement courtes, priorité absolue anti-cacophonie. */
    const val CROSSFADE_BEATMATCH_MS = 4_000L
    const val CROSSFADE_TEMPO_ONLY_MS = 2_500L
    const val CROSSFADE_SIMPLE_MS = 1_500L

    /** Écart de tempo maximal acceptable pour un étirement temporel (Sonic/PlaybackParameters). */
    const val MAX_TEMPO_STRETCH_RATIO = 0.09f // ±9%

    // ── F-Mix : moteur de mixage à PCM exact (voir dj/transition/) ─────────────────────
    // Constat (logs de session) : l'écart entre la coupe planifiée et le temps réellement écouté variait de −1 004 à +618 ms
    // (moyenne ≈ 550 ms) parce que les temps du planificateur (MediaExtractor après seek MP3) et ceux d'ExoPlayer n'ont pas la
    // même origine → bégaiement rythmique aux raccords. Désormais : tout morceau mixé est décodé séquentiellement depuis 0 en
    // WAV PCM16 stéréo à fréquence unique ; tous les temps sont des numéros d'échantillons.
    /** Interrupteur général du moteur de mixage (false = fondu classique / enchaînement sans F-Mix). */
    const val MIX_ENGINE_ENABLED = true
    /** Fréquence UNIQUE du cache PCM : aucune reconfiguration de l'AudioTrack entre les éléments de lecture. */
    const val MIX_PCM_RATE = 44_100
    /**
     * ExoPlayer lit un WAV par blocs de 100 ms (4 410 frames à 44,1 kHz — mesuré dans les logs : « premier buffer 17640 octets »).
     * Les points de coupe / reprise des éléments de lecture sont des MULTIPLES de cette valeur : sinon la coupe se fait au bloc suivant.
     */
    const val MIX_SEAM_GRID_FRAMES = 4_410
    /** Fenêtres lues dans le WAV pour l'analyse locale : fin de A et début de B. */
    const val MIX_ANALYSIS_WINDOW_MS = 75_000L
    const val MIX_KEY_WINDOW_MS = 45_000L
    /** En dessous de cette durée, un morceau n'est pas mixé (fondu classique). */
    const val MIX_MIN_TRACK_MS = 90_000L
    /** Le point de coupe de A ne peut pas être plus tôt que cette fraction de sa durée. */
    const val MIX_MIN_CUT_FRACTION = 0.45
    const val MIX_DOWNBEAT_MIN_STRENGTH = 0.10f
    /** Entrée de B au-delà de ce délai (intro très longue) : repli sur un fondu court. */
    const val MIX_MAX_ENTRY_B_MS = 30_000.0
    const val MIX_BASS_CROSSOVER_HZ = 200.0
    const val MIX_HIGH_CROSSOVER_HZ = 2_500.0
    const val MIX_PEAK_CEILING = 0.97f
    /** Garde (ratio 1,0) conservée après le retour de B à sa vitesse naturelle, avant la reprise sur le WAV de B. */
    const val MIX_TAIL_GUARD_MS = 1_500L
    /** Alignement mesuré A/B (corrélation des attaques graves) : décalage max cherché et tolérance avant correction. */
    const val MIX_ALIGN_MAX_LAG_MS = 35.0
    const val MIX_ALIGN_TOLERANCE_MS = 6.0

    // Normalisation de volume : TOUS les morceaux F-Mix sont décodés avec un gain unique vers une loudness cible (homogénéité, plus de bosse de volume).
    const val MIX_TARGET_LOUDNESS_DB = -16.0
    const val MIX_GAIN_MIN_DB = -9.0
    const val MIX_GAIN_MAX_DB = 3.0
    /** En dessous de cet écart, le WAV n'est pas réécrit (économie d'une passe d'E/S). */
    const val MIX_GAIN_APPLY_THRESHOLD_DB = 0.5
    const val MIX_GAIN_PEAK_CEILING = 0.98f

    // Cache PCM temporaire (cacheDir/dj_mix) : un poids ponctuel, vidé au démarrage, à l'arrêt et au changement de mode.
    const val MIX_CACHE_DIR = "dj_mix"
    const val MIX_CACHE_BUDGET_BYTES = 150L * 1024 * 1024
    /** Un morceau dont le WAV dépasserait cette taille (~8,5 min) n'est pas mixé. */
    const val MIX_MAX_TRACK_BYTES = 90L * 1024 * 1024
    const val MIX_MIN_FREE_STORAGE_BYTES = 400L * 1024 * 1024

    // Ordonnancement du travail de fond.
    /** Après un changement de morceau (ou l'entrée dans un pont), aucun décodage/rendu n'est lancé pendant ce délai. */
    const val MIX_RENDER_QUIET_MS = 15_000L
    const val MIX_FAILURE_RETRY_MS = 10 * 60_000L
    /** Anti-rafale : après un skip, on attend ce délai avant de lancer de nouveaux décodages. */
    const val MIX_SKIP_DEBOUNCE_MS = 800L
    /** « Zone sacrée » : de X avant la coupe à Y après la sortie du pont, les tâches de fond (analyse profonde, préparations) sont en pause. */
    const val MIX_HOT_BEFORE_CUT_MS = 20_000L
    const val MIX_HOT_AFTER_BRIDGE_MS = 10_000L

    // Fondu classique (sans chevauchement : A baisse, puis B monte).
    const val CLASSIC_FADE_OUT_MS = 3_000L
    const val CLASSIC_FADE_IN_MS = 3_000L
    const val CLASSIC_SKIP_FADE_MS = 300L

    // Garde appareil F-Mix : si le téléphone ne tient pas, on désactive et on le dit (plutôt que cacophonie ou crash).
    /** Vitesse de décodage minimale (secondes d'audio par seconde) : en dessous, F-Mix est jugé impossible sur cet appareil. */
    const val MIX_GUARD_ABORT_DECODE_RT = 2.0
    /** En dessous : appareil « lent » (journalisé, préparations plus espacées). */
    const val MIX_GUARD_SLOW_DECODE_RT = 4.0
    /** Si X des Y dernières transitions n'étaient pas prêtes à temps, F-Mix est suspendu (repli en fondu classique). */
    const val MIX_GUARD_DEADLINE_WINDOW = 5
    const val MIX_GUARD_DEADLINE_MAX_MISSES = 3
    const val MIX_GUARD_MIN_MEMORY_CLASS_MB = 96
    /** Nombre de plantages en cours de décodage/rendu (marqueur) avant désactivation définitive de F-Mix. */
    const val MIX_GUARD_MAX_CRASHES = 2

    // ── Tonalité (KeyDetector) ──────────────────────────────────────────────────────
    /** Corrélation minimale (Krumhansl) pour retenir une tonalité ; la valeur obtenue est toujours journalisée pour ajuster ce seuil. */
    const val KEY_MIN_CORRELATION = 0.45f

    // ── Logging ──────────────────────────────────────────────────────────────
    const val LOG_RETENTION_MS = 7L * 24 * 3600 * 1000
}