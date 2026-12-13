package com.fostiva.app.di

/**
 * Fostiva — Module Hilt : Repositories
 *
 * Tous les repositories ([SongRepository], [PlaylistRepository],
 * [PlayHistoryRepository], [CastRepository], [SettingsRepository],
 * [SongFeaturesRepository]) sont des classes concrètes annotées
 * [@Singleton] et [@Inject constructor].
 *
 * Hilt les résout automatiquement sans déclaration explicite ici.
 * Ce fichier est conservé comme marqueur architectural mais ne contient
 * aucun @Provides/@Binds.
 *
 * Si le projet évolue vers un pattern interface + implémentation, ajouter
 * ici les @Binds correspondants avec une classe abstraite @Module.
 */
// Intentionally empty — Hilt auto-resolves all @Singleton @Inject repositories.
