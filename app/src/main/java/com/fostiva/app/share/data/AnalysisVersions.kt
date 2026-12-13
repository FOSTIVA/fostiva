package com.fostiva.app.share.data

import com.fostiva.app.util.AppVersion

/** Versions d'analyse locales, comparées à celles du pair avant d'importer ses analyses. */
object AnalysisVersions {
    val FEATURES: Int get() = AppVersion.FEATURES_ANALYSIS
    val DJ: Int get() = AppVersion.DJ_ANALYSIS
}