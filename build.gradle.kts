// Fostiva — build.gradle.kts (racine du projet)
plugins {
    alias(libs.plugins.android.application)  apply false
    alias(libs.plugins.kotlin.android)       apply false
    alias(libs.plugins.kotlin.compose)       apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.hilt)                 apply false
    alias(libs.plugins.ksp)                  apply false
    alias(libs.plugins.licensee)             apply false
}

// FIX : forcer la version de JavaPoet sur tout le classpath de build.
// Le plugin Hilt Gradle embarque une dépendance transitive sur JavaPoet
// dont la version peut être écrasée par d'autres plugins (AGP, KSP…).
// La méthode canonicalName() appelée par AggregateDepsTask n'existe que
// dans JavaPoet >= 1.13.0 — on force cette version minimale ici.
buildscript {
    configurations.all {
        resolutionStrategy.force("com.squareup:javapoet:1.13.0")
    }
}