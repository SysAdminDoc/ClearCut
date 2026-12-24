package com.novacut.editor.engine

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Which ABI the installed APK was built for. Every per-ABI APK and the
 * universal APK share one BuildConfig, so the only reliable answer is the set
 * of `lib/<abi>/` folders packaged inside the installed APK files.
 */
object InstalledBuildAbi {

    sealed interface Kind {
        /** A per-ABI APK carrying native code for [abi] only. */
        data class Single(val abi: String) : Kind

        /** The universal APK, carrying every ABI in [abis]. */
        data class Universal(val abis: List<String>) : Kind

        /** The APK couldn't be read, or it carries no native code. */
        data object Unknown : Kind
    }

    fun fromEntryNames(names: Sequence<String>): Kind {
        val abis = names
            .filter { it.startsWith(LIB_PREFIX) }
            .mapNotNull { name ->
                val rest = name.removePrefix(LIB_PREFIX)
                val slash = rest.indexOf('/')
                // Only a file inside lib/<abi>/ counts; a bare "lib/<abi>/" directory entry does not.
                if (slash <= 0 || slash == rest.lastIndex) null else rest.substring(0, slash)
            }
            .toSortedSet()
        return when (abis.size) {
            0 -> Kind.Unknown
            1 -> Kind.Single(abis.first())
            else -> Kind.Universal(abis.toList())
        }
    }

    /**
     * Reads the base APK plus any split APKs (an install from an app bundle
     * keeps native code in a config split). Blocking: call it off the main thread.
     */
    fun read(apkPaths: List<String>): Kind {
        val names = mutableListOf<String>()
        for (path in apkPaths) {
            if (path.isBlank() || !File(path).isFile) continue
            try {
                ZipFile(path).use { zip -> zip.entries().asSequence().mapTo(names) { it.name } }
            } catch (e: IOException) {
                AppLog.w(TAG, "Couldn't read an installed APK to find its ABI: ${e.javaClass.simpleName}")
            } catch (e: SecurityException) {
                AppLog.w(TAG, "Couldn't open an installed APK to find its ABI: ${e.javaClass.simpleName}")
            }
        }
        return fromEntryNames(names.asSequence())
    }

    private const val LIB_PREFIX = "lib/"
    private const val TAG = "InstalledBuildAbi"
}
