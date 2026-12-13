import java.io.FileInputStream
import java.util.Properties

// Fostiva — build.gradle.kts (module :app)
// ─────────────────────────────────────────────────────────────────────────────
// Dépendances centralisées dans gradle/libs.versions.toml (Version Catalog)
// Version de l'app centralisée dans AppVersion.kt (voir plus bas)
// ─────────────────────────────────────────────────────────────────────────────

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    id("kotlin-kapt")          // ← NOUVEAU
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.licensee)
}

// ── VERSION CENTRALISÉE ──────────────────────────────────────────────────────
// versionName / versionCode sont LUS dans le code source : un seul endroit à modifier.
//   → app/src/main/java/com/fostiva/app/util/AppVersion.kt  (NAME, CODE, versions d'analyse…)
// providers.fileContents : Gradle relit le fichier (et invalide son cache) dès qu'il change.
val appVersionSource: String = providers
    .fileContents(layout.projectDirectory.file("src/main/java/com/fostiva/app/util/AppVersion.kt"))
    .asText
    .get()

fun appVersionConst(name: String): String =
    Regex("""const val $name\s*=\s*"?([^"\r\n/]+)"?""")
        .find(appVersionSource)?.groupValues?.get(1)?.trim()
        ?: throw GradleException("AppVersion.kt : constante '$name' introuvable (une ligne 'const val $name = ...' est attendue)")

android {
    namespace = "com.fostiva.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fostiva.app"
        minSdk        = 26          // Android 8.0 — AudioEffect, foreground service
        targetSdk     = 35
        versionCode   = appVersionConst("CODE").toInt()   // ← AppVersion.CODE
        versionName   = appVersionConst("NAME")           // ← AppVersion.NAME

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // ── Outils externes : lien OPTIONNEL vers un site tiers (voir externaltools/ExternalTools.kt) ─────────────
        // DRAPEAU DE COMPILATION, désactivé par défaut. Pour l'inclure dans l'APK, dans local.properties (non versionné,
        // donc absent du dépôt public) ou gradle.properties :
        //     fostiva.externalTools=true
        //     fostiva.externalToolsUrl=https://…
        // Pour le RETIRER du fichier d'installation : supprimer (ou passer à false) la ligne « fostiva.externalTools ».
        // L'adresse doit être en https, sans « ? » ni « # » (aucune donnée dans le lien) ; sinon la fonction reste désactivée.
        // Désactivée, l'adresse n'est pas écrite dans l'APK.
        val extProps = Properties()
        rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { extProps.load(it) }
        fun extProp(name: String): String = (extProps.getProperty(name) ?: (project.findProperty(name) as String?) ?: "").trim()
        val extRequested = extProp("fostiva.externalTools").equals("true", ignoreCase = true)
        val extUrl = extProp("fostiva.externalToolsUrl")
        val extUrlValid = extUrl.startsWith("https://") && listOf('?', '#', '"', '\\', ' ').none { extUrl.contains(it) }
        if (extRequested && !extUrlValid) {
            logger.warn("Outils externes : fostiva.externalTools=true ignoré — fostiva.externalToolsUrl doit être une adresse https sans « ? », « # », espace ni guillemet.")
        }
        val extEnabled = extRequested && extUrlValid
        buildConfigField("boolean", "EXTERNAL_TOOLS_ENABLED", extEnabled.toString())
        buildConfigField("String", "EXTERNAL_TOOLS_URL", "\"${if (extEnabled) extUrl else ""}\"")
    }

    val keystoreProperties = Properties()
    val keystorePropertiesFile = rootProject.file("keystore.properties")
    if (keystorePropertiesFile.exists()) {
        FileInputStream(keystorePropertiesFile).use { keystoreProperties.load(it) }
    }

    signingConfigs {
        // Signature « release » seulement si keystore.properties existe (absent du dépôt public).
        // Sans lui, la variante release est construite non signée.
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        debug {
            isDebuggable      = true
            applicationIdSuffix = ".debug"
            versionNameSuffix   = "-debug"
        }
        release {
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled   = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview",
        )
    }

    buildFeatures {
        compose     = true
        buildConfig = true
    }

    packaging {
        resources {
            // Évite les conflits de fichiers META-INF entre Cling/JUPnP et OkHttp
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/DEPENDENCIES"
            excludes += "META-INF/LICENSE*"
            excludes += "META-INF/NOTICE*"
        }
    }
}

// Room : exporter le schéma pour les tests de migration
// FIX : ce bloc doit être au niveau RACINE du fichier (extension du plugin KSP),
// pas à l'intérieur de android{} ou android.defaultConfig{} — imbriqué ici,
// Gradle levait "Suspicious receiver type ... ApplicationDefaultConfig".
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental",    "true")
}

dependencies {

    // ── Kotlin ────────────────────────────────────────────────────────
    implementation(libs.kotlin.stdlib)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // ── AndroidX Core ─────────────────────────────────────────────────
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.datastore.preferences)

    // ── Material3 (XML themes: Theme.Material3.*, SplashScreen, widgets) ──
    // REQUIRED: provides Theme.Material3.DayNight.NoActionBar used in themes.xml
    // and Theme.SplashScreen used in Theme.Fostiva.Splash.
    // Compose material3 alone does NOT ship these XML resources.
    implementation("com.google.android.material:material:1.12.0")

    // ── Compose ───────────────────────────────────────────────────────
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    // ── Compose extras ────────────────────────────────────────────────
    implementation(libs.accompanist.permissions)

    // ── Room ──────────────────────────────────────────────────────────
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // ── Hilt ──────────────────────────────────────────────────────────
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    // ── WorkManager + Hilt-Work ───────────────────────────────────────
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.hilt:hilt-work:1.2.0")
    kapt("androidx.hilt:hilt-compiler:1.2.0")   // ← CHANGÉ : ksp(...) devient kapt(...)

    // ── Media3 / ExoPlayer ───────────────────────────────────────────
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.ui)

    // ── Media Compat (MediaBrowserServiceCompat, MediaSessionCompat) ──
    // Requis par FostivaAutoMusicService et MediaSessionManager
    implementation("androidx.media:media:1.7.0")

    // ── Glance (Widget) ───────────────────────────────────────────────
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)

    // ── Coil 2 (Artwork) ─────────────────────────────────────────────
    implementation(libs.coil.compose)

    // Partage de musique : génération du QR code (ZXing core, open source, sans Google Play Services).
    // La LECTURE du QR est faite par l'appareil photo du téléphone : ni CameraX ni permission CAMERA.
    implementation("com.google.zxing:core:3.5.3")

    // ── Palette API (ArtworkPaletteExtractor -> androidx.palette.graphics.Palette)
    implementation("androidx.palette:palette-ktx:1.0.0")

    // SUPPRIMÉ — ML Kit (détection de visage des avatars d'artiste) : composant Google pouvant contacter ses serveurs
    // et envoyer des métriques d'usage. Les avatars utilisent désormais un recadrage carré centré classique
    // (util/CenteredArtwork.kt) : rien d'autre à configurer, aucune donnée ne sort de l'appareil.

    // ── JAudioTagger (MetadataReader + ArtworkExtractor -> AudioFileIO, FieldKey)
    implementation("net.jthink:jaudiotagger:3.0.1")

    // ── Gson (sérialisation SpeakerStateCache) ───────────────────────
    implementation(libs.gson)

    // ── OkHttp (pilotage des enceintes en UPnP/SOAP sur le réseau LOCAL uniquement) ──
    // SUPPRIMÉ avec Sonos Cloud : Retrofit, converter-gson, logging-interceptor (plus aucun appel vers Internet).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // ── libVLC (moteur audio VlcMediaPlayer + EqualizerManager) ──────
    // Dépôt : https://code.videolan.org/videolan/libvlc-android-sdk
    // Décommentez quand le dépôt est configuré dans settings.gradle.kts :
    // implementation("org.videolan.android:libvlc-all:3.6.0")

    // ── NanoHTTPD (LocalHttpServer — streaming audio vers enceintes) ──
    // Requis par LocalHttpServer qui étend NanoHTTPD
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // SUPPRIMÉ — JUPnP : aucun import dans le code (la découverte SSDP/DLNA est faite par SpeakerDiscoveryService).

    // ── TarsosDSP (Smart Shuffle — analyse BPM / MFCC) ───────────────
    // TarsosDSP n'est disponible sur aucun dépôt Maven standard pour Android.
    // La v2.4 est la dernière avec support Android complet (v2.5 l'a supprimé).
    // → Télécharger TarsosDSP-Android-2.4.jar et le placer dans app/libs/
    //   (fourni avec ce correctif), puis référencer avec :
    implementation(files("libs/TarsosDSP-Android-2.4.jar"))

    // ── TensorFlow Lite (DJ IA — EffNet-Discogs) ────────────────────────
    // Inférence 100% locale/hors-ligne (aucune requête réseau). Le modèle
    // .tflite est dans app/src/main/assets/models/ — voir IA_DJ_SETUP.md
    // pour l'obtenir/convertir (converti depuis le SavedModel officiel bs64).
    implementation("org.tensorflow:tensorflow-lite:2.17.0")

    // ── ONNX Runtime (DJ IA — MusiCNN) ──────────────────────────────────
    // MusiCNN utilise le fichier .onnx OFFICIEL d'Essentia (téléchargement
    // direct, aucune conversion) — voir IA_DJ_SETUP.md et OnnxModelRunner.kt.
    // Inférence 100% locale, comme TensorFlow Lite ci-dessus.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.27.0")

    // ── Timber (logging) ──────────────────────────────────────────────
    implementation(libs.timber)

    // SUPPRIMÉ — androidx.security-crypto : ne servait qu'à stocker les jetons Sonos Cloud.

    // ── Guava (ListenableFuture pour Media3) ──────────────────────────
    implementation(libs.guava)

    // ── Tests ─────────────────────────────────────────────────────────
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)           // Flow testing
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.room.testing)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// Licences : la tâche licenseeRelease échoue si une dépendance porte une licence non listée ici.
licensee {
    allow("Apache-2.0")
    allow("MIT")
    allow("BSD-3-Clause")
    // JAudioTagger : licence déclarée « LGPL » sans identifiant ; l'en-tête de sa fiche POM indique LGPL 2.1 ou ultérieure (vérifié).
    allowDependency("net.jthink", "jaudiotagger", "3.0.1")
}