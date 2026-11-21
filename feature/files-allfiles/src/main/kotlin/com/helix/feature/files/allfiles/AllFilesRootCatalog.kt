package com.helix.feature.files.allfiles

/** A stable scope key, localized label and Android public directory type. */
data class AllFilesRoot(
    val key: String,
    val labelRes: Int,
    val directoryType: String,
)

/**
 * The fixed catalog of all-files roots (HXA-045). Bounded and closed: the agent can address ONLY
 * these roots (each as a distinct scope), so granting `MANAGE_EXTERNAL_STORAGE` never turns the
 * whole filesystem into an agent scope.
 */
object AllFilesRootCatalog {
    /** The all-files scope-id prefix (see [scopeId]). */
    const val SCOPE_ID_PREFIX: String = "af-"

    /** Public directories addressable whenever the system grant is present. */
    val ROOTS: List<AllFilesRoot> =
        listOf(
            AllFilesRoot("download", R.string.allfiles_root_download, "Download"),
            AllFilesRoot("documents", R.string.allfiles_root_documents, "Documents"),
            AllFilesRoot("pictures", R.string.allfiles_root_pictures, "Pictures"),
            AllFilesRoot("music", R.string.allfiles_root_music, "Music"),
            AllFilesRoot("movies", R.string.allfiles_root_movies, "Movies"),
            AllFilesRoot("podcasts", R.string.allfiles_root_podcasts, "Podcasts"),
            AllFilesRoot("dcim", R.string.allfiles_root_dcim, "DCIM"),
        )

    /**
     * The model-visible scope id of a root: `af-<key>`. Deterministic, opaque, and always a legal
     * [com.helix.core.workspace.FileScopePath] scope id.
     */
    fun scopeId(key: String): String = SCOPE_ID_PREFIX + key
}
