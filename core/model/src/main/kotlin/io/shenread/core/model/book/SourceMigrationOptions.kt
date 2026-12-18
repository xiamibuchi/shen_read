package io.shenread.core.model.book

/** Explicit fields used by both single and batch source replacement. */
data class SourceMigrationOptions(
    val migrateChapters: Boolean = true,
    val migrateProgress: Boolean = true,
    val migrateGroup: Boolean = true,
    val migrateCover: Boolean = true,
    val migrateAuthor: Boolean = true,
    val migrateName: Boolean = true,
    val migrateIntro: Boolean = true,
    /** Compatibility names used by the conflict and batch flows. */
    val migrateCategory: Boolean = true,
    val migrateRemark: Boolean = true,
    val migrateReadConfig: Boolean = true,
    val deleteDownloadedChapters: Boolean = false,
)
