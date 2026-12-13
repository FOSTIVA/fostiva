# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# Regles generees par R8 (classes de bureau Java referencees par JAudioTagger)
# Please add these rules to your existing keep rules in order to suppress warnings.
# This is generated automatically by the Android Gradle plugin.
-dontwarn java.awt.image.BufferedImage
-dontwarn javax.imageio.ImageIO
-dontwarn javax.imageio.stream.ImageInputStream

# ── ONNX Runtime (MusiCNN du DJ IA) ───────────────────────────────────────────────────────────────────────────
# Règle OFFICIELLE d'ONNX Runtime pour Android (https://onnxruntime.ai/docs/build/android) : le code natif retrouve ses
# classes Java par leur NOM (JNI). Sans cette règle, R8 les renomme/supprime en build release et le chargement du modèle
# fait ABANDONNER le processus entier (plantage natif SIGABRT, aucune exception Kotlin attrapable).
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# ── JAudioTagger (lecture / ÉCRITURE des tags ID3, Vorbis, MP4… — éditeur de métadonnées et pochettes) ─────────────────────
# CORRECTIF (logs du 10-11/12 : « ClassCastException: y8.C cannot be cast to y8.f » et « Field with key of:TPE1:does not accept
# cannot parse data » à CHAQUE écriture de tags en build release, jamais en debug) : JAudioTagger instancie ses classes par RÉFLEXION
# (corps de trames ID3 « FrameBodyTPE1 »… retrouvés par leur nom, lecteurs / écrivains par format, énumérations). R8 les renommait,
# fusionnait ou supprimait : l'écriture échouait (fichier d'origine intact grâce à la sauvegarde, mais aucun tag modifié).
-keep class org.jaudiotagger.** { *; }
-keepclassmembers enum org.jaudiotagger.** { *; }
-dontwarn org.jaudiotagger.**