package com.novacut.editor.engine

import android.content.Context
import android.net.Uri
import com.novacut.editor.BuildConfig
import com.novacut.editor.engine.AppLog
import com.novacut.editor.model.CaptionAccessibilityPreset
import com.novacut.editor.model.CaptionStyleTemplate
import com.novacut.editor.model.CaptionTemplateType
import com.novacut.editor.model.TextAnimation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class StylePack(
    val id: String,
    val name: String,
    val version: Int,
    val author: String,
    val license: String,
    val minAppVersion: String,
    val styles: List<CaptionStyleTemplate>,
    val schemaVersion: Int = DeclarativePackContract.LEGACY_SCHEMA_VERSION,
    val contentHash: String = "",
    val provenanceSource: String? = null,
    val requiredCapabilities: Set<String> = emptySet(),
)

data class StylePackImportResult(
    val pack: StylePack? = null,
    val failure: StylePackFailure = StylePackFailure.NONE,
    val warnings: List<String> = emptyList(),
    val reasonCode: String = failure.name,
)

enum class StylePackFailure {
    NONE,
    UNREADABLE,
    INVALID_JSON,
    MISSING_REQUIRED_FIELDS,
    INVALID_SCHEMA,
    WRONG_KIND,
    INCOMPATIBLE_VERSION,
    MISSING_MANIFEST_FIELDS,
    UNKNOWN_REQUIRED_CAPABILITY,
    INCOMPATIBLE_APP_VERSION,
    UNSAFE_CONTENT,
    INVALID_STYLE_ENTRY,
    MISSING_CONTENT_HASH,
    HASH_MISMATCH,
    EMPTY_STYLES,
    DUPLICATE_ID,
    OVERSIZED,
    WRITE_FAILED,
}

@Singleton
class StylePackManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "StylePackManager"
        private const val MAX_STYLE_PACK_BYTES = 1_000_000L
        private const val SCHEMA_VERSION = DeclarativePackContract.CURRENT_SCHEMA_VERSION
        private const val MAX_STYLES_PER_PACK = 50
        private const val MAX_PACK_ID_CHARS = 128
        private const val ROLLBACK_DIR_NAME = "rollback"
    }

    private val packsDir: File
        get() = File(context.filesDir, "style_packs").also { it.mkdirs() }

    private val rollbackDir: File
        get() = File(packsDir, ROLLBACK_DIR_NAME).also { it.mkdirs() }

    /**
     * Resolve the on-disk file for a pack id, returning null for any id that is
     * not strictly filename-safe. Untrusted `.stylepack` JSON supplies the id,
     * so an unsanitized value like "../../databases/room-projects" would escape
     * `style_packs/` and clobber app-private files.
     */
    private fun packFileForId(id: String): File? {
        val sanitized = id.asSequence()
            .filter { c -> c.isLetterOrDigit() || c == '_' || c == '-' }
            .take(MAX_PACK_ID_CHARS)
            .joinToString("")
        if (sanitized.isEmpty() || sanitized != id) {
            AppLog.w(TAG, "Rejected unsafe style pack id")
            return null
        }
        return File(packsDir, "$sanitized.json")
    }

    private fun rollbackFileForId(id: String): File? {
        val packFile = packFileForId(id) ?: return null
        return File(rollbackDir, packFile.name)
    }

    suspend fun importFromUri(uri: Uri): StylePackImportResult = withContext(Dispatchers.IO) {
        val json = readPackJson(uri) ?: return@withContext StylePackImportResult(failure = StylePackFailure.UNREADABLE)
        importFromJson(json)
    }

    /**
     * Read-only validation of a style pack document. Nothing is written to disk,
     * so this is safe to call from a preview surface and is idempotent.
     */
    suspend fun validateFromUri(uri: Uri): StylePackImportResult = withContext(Dispatchers.IO) {
        val json = readPackJson(uri) ?: return@withContext StylePackImportResult(failure = StylePackFailure.UNREADABLE)
        validateFromJson(json)
    }

    fun validateFromJson(json: String): StylePackImportResult {
        val root = parseRoot(json) ?: return StylePackImportResult(failure = StylePackFailure.INVALID_JSON)
        return validate(root).result
    }

    fun importFromJson(json: String): StylePackImportResult {
        val root = parseRoot(json) ?: return StylePackImportResult(failure = StylePackFailure.INVALID_JSON)
        val validation = validate(root)
        val validated = validation.validated ?: return validation.result
        return install(validated)
    }

    private fun readPackJson(uri: Uri): String? {
        val json = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                readUtf8WithByteLimit(stream, MAX_STYLE_PACK_BYTES)
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to read style pack", e)
            return null
        }
        return json?.takeIf { it.isNotBlank() }
    }

    private fun parseRoot(json: String): JSONObject? {
        return try {
            JSONObject(json)
        } catch (e: Exception) {
            AppLog.w(TAG, "Style pack is not valid JSON", e)
            null
        }
    }

    fun listInstalledPacks(): List<StylePack> {
        val dir = packsDir
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f -> f.extension == "json" }
            ?.mapNotNull { file ->
                try {
                    val root = JSONObject(file.readText())
                    val envelope = DeclarativePackContract.inspect(root, DeclarativePackKind.STYLE)
                    if (envelope.issue != DeclarativePackIssue.NONE) {
                        AppLog.w(TAG, "Skipping invalid installed pack: ${file.redacted()} (${envelope.issue})")
                        null
                    } else {
                        parsePack(root)
                    }
                } catch (e: Exception) {
                    AppLog.w(TAG, "Failed to read installed pack: ${file.redacted()}", e)
                    null
                }
            }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    }

    fun listInstalledStyles(): List<CaptionStyleTemplate> {
        return listInstalledPacks().flatMap { it.styles }
    }

    fun removePack(packId: String): Boolean {
        val file = packFileForId(packId) ?: return false
        if (!file.exists()) return false
        if (!backupForRollback(file, packId)) return false
        return file.delete().also { ok ->
            if (ok) AppLog.d(TAG, "Removed style pack with rollback available: $packId")
            else AppLog.w(TAG, "Failed to delete style pack file: $packId")
        }
    }

    fun isInstalled(packId: String): Boolean =
        packFileForId(packId)?.exists() == true

    fun canRollback(packId: String): Boolean =
        rollbackFileForId(packId)?.isFile == true

    /**
     * Every rollback copy [rollbackPack] could restore, with the time it was
     * saved. A copy that no longer passes the pack contract is left out, since
     * [rollbackPack] would refuse it too.
     */
    fun listRollbackPoints(): List<PackRollbackPoint<StylePack>> {
        val dir = rollbackDir
        return dir.listFiles { f -> f.isFile && f.extension == "json" }
            ?.mapNotNull { file ->
                try {
                    val root = JSONObject(file.readText(Charsets.UTF_8))
                    val envelope = DeclarativePackContract.inspect(root, DeclarativePackKind.STYLE)
                    val pack = if (envelope.issue == DeclarativePackIssue.NONE) parsePack(root) else null
                    pack?.takeIf { rollbackFileForId(it.id)?.name == file.name }
                        ?.let { PackRollbackPoint(it, file.lastModified()) }
                } catch (e: Exception) {
                    AppLog.w(TAG, "Skipping unreadable style pack rollback: ${file.redacted()}", e)
                    null
                }
            }
            .orEmpty()
    }

    /** Restore the most recent replaced or removed version of a pack. */
    fun rollbackPack(packId: String): Boolean {
        val targetFile = packFileForId(packId) ?: return false
        val rollbackFile = rollbackFileForId(packId) ?: return false
        if (!rollbackFile.isFile) return false
        return try {
            val root = JSONObject(rollbackFile.readText(Charsets.UTF_8))
            val envelope = DeclarativePackContract.inspect(root, DeclarativePackKind.STYLE)
            if (envelope.issue != DeclarativePackIssue.NONE) return false
            val pack = parsePack(root) ?: return false
            if (pack.id != packId) return false
            writeUtf8TextAtomically(targetFile, root.toString(2))
            rollbackFile.delete()
            AppLog.d(TAG, "Rolled back style pack: $packId")
            true
        } catch (e: Exception) {
            AppLog.e(TAG, "Failed to roll back style pack", e)
            false
        }
    }

    /** A pack that passed every validation rule and is ready for [install]. */
    private data class ValidatedPack(
        val pack: StylePack,
        val root: JSONObject,
        val targetFile: File,
        val warnings: List<String>,
    )

    private data class Validation(
        val result: StylePackImportResult,
        val validated: ValidatedPack? = null,
    )

    private fun validate(root: JSONObject): Validation {
        val envelope = DeclarativePackContract.inspect(root, DeclarativePackKind.STYLE)
        val contractFailure = when (envelope.issue) {
            DeclarativePackIssue.NONE -> null
            DeclarativePackIssue.INVALID_SCHEMA -> StylePackFailure.INVALID_SCHEMA
            DeclarativePackIssue.FUTURE_SCHEMA -> StylePackFailure.INCOMPATIBLE_VERSION
            DeclarativePackIssue.WRONG_KIND -> StylePackFailure.WRONG_KIND
            DeclarativePackIssue.MISSING_MANIFEST_FIELDS -> StylePackFailure.MISSING_MANIFEST_FIELDS
            DeclarativePackIssue.UNKNOWN_REQUIRED_CAPABILITY -> StylePackFailure.UNKNOWN_REQUIRED_CAPABILITY
            DeclarativePackIssue.INCOMPATIBLE_APP_VERSION -> StylePackFailure.INCOMPATIBLE_APP_VERSION
            DeclarativePackIssue.MISSING_CONTENT_HASH -> StylePackFailure.MISSING_CONTENT_HASH
            DeclarativePackIssue.HASH_MISMATCH -> StylePackFailure.HASH_MISMATCH
            DeclarativePackIssue.EXECUTABLE_CONTENT -> StylePackFailure.UNSAFE_CONTENT
        }
        if (contractFailure != null) {
            return Validation(
                StylePackImportResult(
                    failure = contractFailure,
                    reasonCode = envelope.reasonCode,
                    warnings = envelope.warnings,
                )
            )
        }

        val stylesArray = root.optJSONArray("styles")
            ?: return Validation(StylePackImportResult(failure = StylePackFailure.MISSING_REQUIRED_FIELDS))
        val parsedStyles = parseStyles(stylesArray)
        if (parsedStyles.invalidEntries > 0) {
            return Validation(
                StylePackImportResult(
                    failure = StylePackFailure.INVALID_STYLE_ENTRY,
                    warnings = listOf("Pack contains ${parsedStyles.invalidEntries} invalid style entr${if (parsedStyles.invalidEntries == 1) "y" else "ies"}.")
                )
            )
        }
        val pack = parsePack(root, parsedStyles.styles)
            ?: return Validation(StylePackImportResult(failure = StylePackFailure.MISSING_REQUIRED_FIELDS))

        if (pack.styles.isEmpty()) {
            return Validation(
                StylePackImportResult(
                    failure = StylePackFailure.EMPTY_STYLES,
                    warnings = envelope.warnings,
                )
            )
        }

        val warnings = envelope.warnings.toMutableList()
        if (pack.styles.size > MAX_STYLES_PER_PACK) {
            warnings.add("Pack contains ${pack.styles.size} styles; only the first $MAX_STYLES_PER_PACK will be imported.")
        }

        val styleIds = pack.styles.map { it.id }
        if (styleIds.size != styleIds.toSet().size) {
            return Validation(StylePackImportResult(failure = StylePackFailure.DUPLICATE_ID))
        }

        val file = packFileForId(pack.id)
            ?: return Validation(StylePackImportResult(failure = StylePackFailure.MISSING_REQUIRED_FIELDS))

        if (file.exists()) {
            warnings.add("Installing will replace the previously installed pack \"${pack.name}\".")
        }

        val incomingStyleIds = pack.styles.map { it.id }.toSet()
        listInstalledPacks()
            .filter { it.id != pack.id }
            .forEach { installed ->
                val conflicts = installed.styles.map { it.id }.filter(incomingStyleIds::contains).distinct()
                if (conflicts.isNotEmpty()) {
                    warnings.add(
                        "Conflict: style id(s) ${conflicts.joinToString()} are already supplied by pack " +
                            "\"${installed.name}\" (${installed.id})."
                    )
                }
            }

        val installedPack = listInstalledPacks().firstOrNull { it.id == pack.id }
        if (installedPack != null && installedPack.version > pack.version) {
            warnings.add(
                "Installing version ${pack.version} will downgrade the installed version ${installedPack.version}."
            )
        }

        return Validation(
            result = StylePackImportResult(
                pack = pack,
                warnings = warnings,
                reasonCode = envelope.reasonCode,
            ),
            validated = ValidatedPack(pack = pack, root = root, targetFile = file, warnings = warnings)
        )
    }

    private fun install(validated: ValidatedPack): StylePackImportResult {
        return try {
            val normalizedRoot = normalizeForInstall(validated.root)
            val installedPack = parsePack(normalizedRoot) ?: return StylePackImportResult(
                failure = StylePackFailure.WRITE_FAILED,
                warnings = validated.warnings,
            )
            if (validated.targetFile.exists() && !backupForRollback(validated.targetFile, validated.pack.id)) {
                return StylePackImportResult(
                    failure = StylePackFailure.WRITE_FAILED,
                    warnings = validated.warnings,
                )
            }
            // Atomic: a crash mid-write leaves the previously installed pack (or no
            // pack at all) rather than a truncated file the gallery would fail to load.
            writeUtf8TextAtomically(validated.targetFile, normalizedRoot.toString(2))
            AppLog.d(
                TAG,
                "Installed style pack: ${installedPack.id} " +
                    "(${installedPack.name}, ${installedPack.styles.size} styles, " +
                    "hash=${installedPack.contentHash.take(12)})"
            )
            StylePackImportResult(
                pack = installedPack,
                warnings = validated.warnings,
                reasonCode = "PACK_OK",
            )
        } catch (e: Exception) {
            AppLog.e(TAG, "Failed to write style pack", e)
            StylePackImportResult(failure = StylePackFailure.WRITE_FAILED)
        }
    }

    private fun parsePack(root: JSONObject, parsedStyles: List<CaptionStyleTemplate>? = null): StylePack? {
        val id = root.optString("id", "").takeIf { it.isNotBlank() } ?: return null
        val name = root.optString("name", "").takeIf { it.isNotBlank() } ?: return null
        val version = root.optInt("version", 1)
        val author = root.optString("author", "")
        val license = root.optString("license", "")
        val minAppVersion = root.optString("minAppVersion", "")
        val stylesArray = root.optJSONArray("styles") ?: return null
        val styles = (parsedStyles ?: parseStyles(stylesArray).styles).take(MAX_STYLES_PER_PACK)
        return StylePack(
            id = id,
            name = name,
            version = version,
            author = author,
            license = license,
            minAppVersion = minAppVersion,
            styles = styles,
            schemaVersion = root.optInt("schemaVersion", DeclarativePackContract.LEGACY_SCHEMA_VERSION),
            contentHash = root.optString("contentHash", "").trim(),
            provenanceSource = root.optJSONObject("provenance")
                ?.optString("source", "")
                ?.trim()
                ?.takeIf { it.isNotEmpty() },
            requiredCapabilities = root.optJSONArray("requiredCapabilities")
                ?.let { array ->
                    buildSet {
                        for (index in 0 until array.length()) {
                            (array.opt(index) as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }
                }
                .orEmpty(),
        )
    }

    private data class ParsedStyles(
        val styles: List<CaptionStyleTemplate>,
        val invalidEntries: Int,
    )

    private fun parseStyles(array: JSONArray): ParsedStyles {
        val result = mutableListOf<CaptionStyleTemplate>()
        var invalidEntries = 0
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i)
            if (obj == null) {
                invalidEntries++
                continue
            }
            val style = parseStyle(obj)
            if (style == null) {
                invalidEntries++
                continue
            }
            result.add(style)
        }
        return ParsedStyles(result, invalidEntries)
    }

    private fun normalizeForInstall(root: JSONObject): JSONObject {
        val normalized = JSONObject(root.toString())
        normalized.put("schemaVersion", SCHEMA_VERSION)
        normalized.put("packType", DeclarativePackKind.STYLE.wireName)
        val provenance = normalized.optJSONObject("provenance") ?: JSONObject().also {
            normalized.put("provenance", it)
        }
        if (provenance.optString("source", "").isBlank()) {
            provenance.put("source", "local import")
        }
        if (normalized.optString("minAppVersion", "").isBlank()) {
            normalized.put("minAppVersion", BuildConfig.VERSION_NAME)
        }
        val requiredCapabilities = normalized.optJSONArray("requiredCapabilities")
            ?: JSONArray().also { normalized.put("requiredCapabilities", it) }
        if (requiredCapabilities.length() == 0) {
            requiredCapabilities.put(DeclarativePackContract.STYLE_PACK_CAPABILITY)
        }
        normalized.put("installedAtEpochMs", System.currentTimeMillis())
        normalized.put("contentHash", DeclarativePackContract.contentHash(normalized))
        return normalized
    }

    private fun backupForRollback(file: File, packId: String): Boolean {
        val rollbackFile = rollbackFileForId(packId) ?: return false
        return try {
            writeUtf8TextAtomically(rollbackFile, file.readText(Charsets.UTF_8))
            true
        } catch (e: Exception) {
            AppLog.e(TAG, "Failed to preserve style pack for rollback", e)
            false
        }
    }

    private fun parseStyle(obj: JSONObject): CaptionStyleTemplate? {
        val typeStr = obj.optString("type", "").uppercase()
        val type = try {
            CaptionTemplateType.valueOf(typeStr)
        } catch (_: Exception) {
            CaptionTemplateType.CLASSIC
        }
        val animStr = obj.optString("animation", "FADE").uppercase()
        val animation = try {
            TextAnimation.valueOf(animStr)
        } catch (_: Exception) {
            TextAnimation.FADE
        }
        val accessStr = obj.optString("accessibilityPreset", "STANDARD").uppercase()
        val accessibility = try {
            CaptionAccessibilityPreset.valueOf(accessStr)
        } catch (_: Exception) {
            CaptionAccessibilityPreset.STANDARD
        }
        return CaptionStyleTemplate(
            id = obj.optString("id", "").takeIf { it.isNotBlank() } ?: return null,
            type = type,
            fontFamily = obj.optString("fontFamily", "sans-serif"),
            fontSize = obj.optDouble("fontSize", 24.0).toFloat().coerceIn(8f, 200f),
            textColor = parseColorLong(obj.optString("textColor", ""), 0xFFFFFFFF),
            backgroundColor = parseColorLong(obj.optString("backgroundColor", ""), 0x80000000),
            outlineColor = parseColorLong(obj.optString("outlineColor", ""), 0xFF000000),
            outlineWidth = obj.optDouble("outlineWidth", 0.0).toFloat().coerceIn(0f, 20f),
            shadowColor = parseColorLong(obj.optString("shadowColor", ""), 0x80000000),
            shadowOffsetX = obj.optDouble("shadowOffsetX", 2.0).toFloat().coerceIn(-20f, 20f),
            shadowOffsetY = obj.optDouble("shadowOffsetY", 2.0).toFloat().coerceIn(-20f, 20f),
            positionY = obj.optDouble("positionY", 0.85).toFloat().coerceIn(0f, 1f),
            animation = animation,
            highlightColor = parseColorLong(obj.optString("highlightColor", ""), 0xFFFFD700),
            wordByWord = obj.optBoolean("wordByWord", false),
            accessibilityPreset = accessibility,
        )
    }

    private fun parseColorLong(hex: String, default: Long): Long {
        if (hex.isBlank()) return default
        val digits = hex.removePrefix("#").removePrefix("0x")
        // Reject anything wider than 8 hex digits so a hostile pack cannot smuggle
        // 64-bit garbage that silently truncates to an unintended ARGB color.
        if (digits.length > 8) return default
        return try {
            java.lang.Long.parseUnsignedLong(digits, 16) and 0xFFFFFFFFL
        } catch (_: Exception) {
            default
        }
    }
}
