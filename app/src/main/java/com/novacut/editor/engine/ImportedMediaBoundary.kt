package com.novacut.editor.engine

import android.content.Context
import java.io.File

/**
 * Where a timeline file from somewhere else may point ClearCut. An OTIO, FCPXML or EDL can
 * name any path, so a `file:` source inside the app's own storage (its database, settings,
 * caches) and a `content:` source on the app's own providers are refused before anything
 * probes or plays them. Managed media is the exception: a project ClearCut exported and
 * brings back on the same phone names those files, and they're media ClearCut already reads.
 */
internal class ImportedMediaBoundary(
    privateRoots: List<File>,
    allowedRoots: List<File>,
    private val ownPackage: String,
) {
    private val privateRoots = privateRoots.mapNotNull(::canonicalOrNull).distinct()
    private val allowedRoots = allowedRoots.mapNotNull(::canonicalOrNull).distinct()

    /** True when a source with this decoded [scheme], [authority] and [path] must not be opened. */
    fun refuses(scheme: String?, authority: String?, path: String?): Boolean = when (scheme?.lowercase()) {
        "file" -> refusesFile(path)
        "content" -> ownPackage.isNotEmpty() && authority != null &&
            (authority == ownPackage || authority.startsWith("$ownPackage."))
        else -> false
    }

    private fun refusesFile(path: String?): Boolean {
        if (path.isNullOrBlank()) return true
        val file = canonicalOrNull(File(path))?.toPath() ?: return true
        if (allowedRoots.any { file.startsWith(it.toPath()) }) return false
        return privateRoots.any { file.startsWith(it.toPath()) }
    }

    private fun canonicalOrNull(file: File): File? = runCatching { file.canonicalFile }.getOrNull()

    companion object {
        fun forContext(context: Context): ImportedMediaBoundary {
            val pkg: String? = runCatching { context.packageName }.getOrNull()
            fun dir(block: () -> File?): File? = runCatching(block).getOrNull()
            return ImportedMediaBoundary(
                privateRoots = listOfNotNull(
                    dir { context.dataDir },
                    dir { context.applicationInfo?.dataDir?.let(::File) },
                    pkg?.let { File("/data/data/$it") },
                    dir { context.createDeviceProtectedStorageContext()?.dataDir },
                    dir { context.getExternalFilesDir(null)?.parentFile },
                ),
                allowedRoots = listOfNotNull(dir { context.filesDir?.let { managedMediaDir(context) } }),
                ownPackage = pkg.orEmpty(),
            )
        }
    }
}
