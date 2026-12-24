package com.novacut.editor.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** A copy an owning manager kept so a replaced or removed pack can come back. */
data class PackRollbackPoint<T>(
    val entry: T,
    val savedAtEpochMs: Long,
)

/** Display order of the control center's groups. */
enum class InstalledPackType {
    TEMPLATE,
    EFFECT,
    STYLE,
    LUT,
    FONT,
    STABILIZATION_PROFILE,
}

enum class InstalledPackState {
    /** Installed and offered to the editor. */
    ACTIVE,

    /** Gone from the editor, but the owning manager still holds a copy it can restore. */
    REMOVED,
}

enum class InstalledPackAction {
    REMOVE,

    /** Bring back the manager's rollback copy: a removed pack, or the version a reinstall replaced. */
    RESTORE,
}

/**
 * Read-only projection of one data pack, built from what its owning manager
 * already records. It never carries a file handle or executable payload;
 * [key] is the identifier the owning manager accepts for its own operations.
 */
data class InstalledPack(
    val type: InstalledPackType,
    val key: String,
    val name: String,
    /** The version the pack declares, or null when its format doesn't record one. */
    val version: String?,
    /** Provenance source as recorded by the manager, or null when it isn't recorded. */
    val origin: String?,
    /** SHA-256 hex of the stored payload, or null when none is recorded. */
    val contentHash: String?,
    val requiredCapabilities: List<String>,
    /** False when this build can't satisfy everything the pack requires. */
    val compatible: Boolean,
    val state: InstalledPackState,
    /** When the manager last saved a rollback copy for this pack, or null when it holds none. */
    val rollbackSavedAtEpochMs: Long?,
    val actions: Set<InstalledPackAction>,
) {
    val canRemove: Boolean get() = InstalledPackAction.REMOVE in actions
    val canRestore: Boolean get() = InstalledPackAction.RESTORE in actions
}

/**
 * One place to inspect every installed data pack. Listing asks each owning
 * manager for what it holds; remove and restore hand the call straight to
 * that manager's own atomic operation, one at a time, so the center never
 * writes pack files itself and adds no plugin surface.
 */
@Singleton
class InstalledPackCenter @Inject constructor(
    private val templateManager: TemplateManager,
    private val effectShareEngine: EffectShareEngine,
    private val stylePackManager: StylePackManager,
    private val lutRegistry: LutRegistry,
    private val fontRegistry: FontRegistry,
    private val stabilizationProfileManager: StabilizationProfileManager,
) {
    private val mutex = Mutex()

    suspend fun list(): List<InstalledPack> = withContext(Dispatchers.IO) {
        mutex.withLock { snapshot() }
    }

    /** Remove through the owning manager. False when the pack can't be removed or the manager refused. */
    suspend fun remove(pack: InstalledPack): Boolean = mutate(pack, InstalledPackAction.REMOVE) {
        when (pack.type) {
            InstalledPackType.TEMPLATE -> templateManager.deleteTemplate(pack.key)
            InstalledPackType.EFFECT -> effectShareEngine.listSavedEffects()
                .firstOrNull { it.name == pack.key }
                ?.let(effectShareEngine::deleteSavedEffects)
                ?: false
            InstalledPackType.STYLE -> stylePackManager.removePack(pack.key)
            InstalledPackType.LUT -> lutRegistry.deleteLut(pack.key)
            InstalledPackType.FONT -> fontRegistry.deleteFont(pack.key)
            InstalledPackType.STABILIZATION_PROFILE -> false
        }
    }

    /** Restore the owning manager's rollback copy. False when there is none or the manager refused. */
    suspend fun restore(pack: InstalledPack): Boolean = mutate(pack, InstalledPackAction.RESTORE) {
        when (pack.type) {
            InstalledPackType.TEMPLATE -> templateManager.restoreTemplate(pack.key)
            InstalledPackType.EFFECT -> effectShareEngine.restoreSavedEffects(pack.key)
            InstalledPackType.STYLE -> stylePackManager.rollbackPack(pack.key)
            InstalledPackType.LUT -> lutRegistry.rollbackLut(pack.key)
            InstalledPackType.FONT -> fontRegistry.rollbackFont(pack.key)
            InstalledPackType.STABILIZATION_PROFILE -> false
        }
    }

    private suspend fun mutate(
        pack: InstalledPack,
        action: InstalledPackAction,
        operation: () -> Boolean,
    ): Boolean {
        if (action !in supportedActions(pack.type)) return false
        // A started file operation finishes even if the screen that asked goes away.
        return withContext(NonCancellable + Dispatchers.IO) {
            mutex.withLock {
                runCatching(operation)
                    .onFailure { AppLog.w(TAG, "Pack ${action.name.lowercase()} failed for ${pack.type}", it) }
                    .getOrDefault(false)
            }
        }
    }

    internal fun snapshot(): List<InstalledPack> = buildList {
        addAll(collect(InstalledPackType.TEMPLATE, ::templates))
        addAll(collect(InstalledPackType.EFFECT, ::effects))
        addAll(collect(InstalledPackType.STYLE, ::styles))
        addAll(collect(InstalledPackType.LUT, ::luts))
        addAll(collect(InstalledPackType.FONT, ::fonts))
        addAll(collect(InstalledPackType.STABILIZATION_PROFILE, ::stabilizationProfiles))
    }

    /** One unreadable registry must not hide every other pack. */
    private fun collect(type: InstalledPackType, source: () -> List<InstalledPack>): List<InstalledPack> =
        runCatching(source)
            .onFailure { AppLog.w(TAG, "Could not list $type packs", it) }
            .getOrDefault(emptyList())
            .sortedWith(compareBy<InstalledPack> { it.state }.thenBy { it.name.lowercase() })

    private fun templates(): List<InstalledPack> {
        fun project(template: UserTemplate, state: InstalledPackState, savedAt: Long?) = InstalledPack(
            type = InstalledPackType.TEMPLATE,
            key = template.id,
            name = template.name,
            version = null,
            origin = null,
            contentHash = DeclarativePackContract.sha256Hex(template.stateJson.toByteArray(Charsets.UTF_8)),
            requiredCapabilities = template.compatibility.features
                .filter { it.required }
                .map { it.displayName }
                .distinct()
                .sorted(),
            compatible = templateManager.validateTemplateCompatibility(template).canImport,
            state = state,
            rollbackSavedAtEpochMs = savedAt,
            actions = actionsFor(InstalledPackType.TEMPLATE, state, savedAt != null),
        )
        val installed = templateManager.listTemplates()
        val installedIds = installed.mapTo(HashSet()) { it.id }
        return installed.map { project(it, InstalledPackState.ACTIVE, null) } +
            templateManager.listTrashedTemplates()
                .filter { it.entry.id !in installedIds }
                .map { project(it.entry, InstalledPackState.REMOVED, it.savedAtEpochMs) }
    }

    private fun effects(): List<InstalledPack> {
        fun project(file: File, state: InstalledPackState, savedAt: Long?): InstalledPack? {
            val root = runCatching {
                JSONObject(file.inputStream().use { readUtf8WithByteLimit(it, EffectShareEngine.MAX_EFFECT_SHARE_BYTES) })
            }.getOrNull() ?: return null
            val envelope = DeclarativePackContract.inspect(root, DeclarativePackKind.EFFECT)
            if (envelope.issue == DeclarativePackIssue.EXECUTABLE_CONTENT) return null
            return InstalledPack(
                type = InstalledPackType.EFFECT,
                key = file.name,
                name = root.optString("name", "").trim().ifEmpty { file.nameWithoutExtension },
                version = root.optInt("version", 0).takeIf { it > 0 }?.toString(),
                origin = envelope.source,
                contentHash = envelope.contentHash,
                requiredCapabilities = envelope.requiredCapabilities.sorted(),
                compatible = envelope.issue == DeclarativePackIssue.NONE,
                state = state,
                rollbackSavedAtEpochMs = savedAt,
                actions = actionsFor(InstalledPackType.EFFECT, state, savedAt != null),
            )
        }
        val saved = effectShareEngine.listSavedEffects()
        val savedNames = saved.mapTo(HashSet()) { it.name }
        return saved.mapNotNull { project(it, InstalledPackState.ACTIVE, null) } +
            effectShareEngine.listRemovedSavedEffects()
                .filter { it.entry.name !in savedNames }
                .mapNotNull { project(it.entry, InstalledPackState.REMOVED, it.savedAtEpochMs) }
    }

    private fun styles(): List<InstalledPack> {
        fun project(pack: StylePack, state: InstalledPackState, savedAt: Long?) = InstalledPack(
            type = InstalledPackType.STYLE,
            key = pack.id,
            name = pack.name,
            version = pack.version.toString(),
            origin = pack.provenanceSource,
            contentHash = pack.contentHash.ifBlank { null },
            requiredCapabilities = pack.requiredCapabilities.sorted(),
            compatible = pack.requiredCapabilities.all { it in DeclarativePackContract.supportedCapabilities },
            state = state,
            rollbackSavedAtEpochMs = savedAt,
            actions = actionsFor(InstalledPackType.STYLE, state, savedAt != null),
        )
        val rollbacks = stylePackManager.listRollbackPoints().associateBy { it.entry.id }
        val installed = stylePackManager.listInstalledPacks()
        val installedIds = installed.mapTo(HashSet()) { it.id }
        return installed.map { project(it, InstalledPackState.ACTIVE, rollbacks[it.id]?.savedAtEpochMs) } +
            rollbacks.values
                .filter { it.entry.id !in installedIds }
                .map { project(it.entry, InstalledPackState.REMOVED, it.savedAtEpochMs) }
    }

    private fun luts(): List<InstalledPack> {
        fun project(lut: LutRegistry.ImportedLut, state: InstalledPackState, savedAt: Long?) = InstalledPack(
            type = InstalledPackType.LUT,
            key = lut.fileName,
            name = lut.fileName,
            version = null,
            origin = lut.provenanceSource,
            contentHash = lut.contentHash.ifBlank { null },
            requiredCapabilities = listOf(DeclarativePackContract.LUT_PACK_CAPABILITY),
            compatible = true,
            state = state,
            rollbackSavedAtEpochMs = savedAt,
            actions = actionsFor(InstalledPackType.LUT, state, savedAt != null),
        )
        val rollbacks = lutRegistry.listRollbackPoints().associateBy { it.entry.fileName }
        val installed = lutRegistry.listImportedLuts()
        val installedNames = installed.mapTo(HashSet()) { it.fileName }
        return installed.map { project(it, InstalledPackState.ACTIVE, rollbacks[it.fileName]?.savedAtEpochMs) } +
            rollbacks.values
                .filter { it.entry.fileName !in installedNames }
                .map { project(it.entry, InstalledPackState.REMOVED, it.savedAtEpochMs) }
    }

    private fun fonts(): List<InstalledPack> {
        fun project(font: FontRegistry.ImportedFont, state: InstalledPackState, savedAt: Long?) = InstalledPack(
            type = InstalledPackType.FONT,
            key = font.fileName,
            name = font.displayName,
            version = null,
            origin = font.provenanceSource,
            contentHash = font.contentHash.ifBlank { null },
            requiredCapabilities = listOf(DeclarativePackContract.FONT_PACK_CAPABILITY),
            compatible = true,
            state = state,
            rollbackSavedAtEpochMs = savedAt,
            actions = actionsFor(InstalledPackType.FONT, state, savedAt != null),
        )
        val rollbacks = fontRegistry.listRollbackPoints().associateBy { it.entry.fileName }
        val installed = fontRegistry.listImportedFonts()
        val installedNames = installed.mapTo(HashSet()) { it.fileName }
        return installed.map { project(it, InstalledPackState.ACTIVE, rollbacks[it.fileName]?.savedAtEpochMs) } +
            rollbacks.values
                .filter { it.entry.fileName !in installedNames }
                .map { project(it.entry, InstalledPackState.REMOVED, it.savedAtEpochMs) }
    }

    private fun stabilizationProfiles(): List<InstalledPack> {
        val profile = stabilizationProfileManager.activeProfile() ?: return emptyList()
        val encoded = stabilizationProfileManager.encode(profile)
        val capabilities = encoded.optJSONArray("requiredCapabilities").strings()
        return listOf(
            InstalledPack(
                type = InstalledPackType.STABILIZATION_PROFILE,
                key = profile.id,
                name = profile.name,
                version = encoded.optInt("profileVersion", 0).takeIf { it > 0 }?.toString(),
                origin = encoded.optJSONObject("provenance")?.optString("source", "")?.trim()?.ifEmpty { null },
                contentHash = encoded.optString("contentHash", "").trim().ifEmpty { null },
                requiredCapabilities = capabilities,
                compatible = capabilities.all { it in DeclarativePackContract.supportedCapabilities },
                state = InstalledPackState.ACTIVE,
                rollbackSavedAtEpochMs = null,
                actions = emptySet(),
            )
        )
    }

    private fun JSONArray?.strings(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { index -> optString(index, "").trim().ifEmpty { null } }.sorted()
    }

    internal companion object {
        private const val TAG = "InstalledPackCenter"

        /**
         * What each owning manager can do today. Stabilization keeps a single
         * active profile with no removal or rollback, and no manager has a
         * disabled state, so neither is offered here.
         */
        fun supportedActions(type: InstalledPackType): Set<InstalledPackAction> = when (type) {
            InstalledPackType.STABILIZATION_PROFILE -> emptySet()
            else -> setOf(InstalledPackAction.REMOVE, InstalledPackAction.RESTORE)
        }

        /**
         * Templates and saved effects come back from a trash copy only after
         * removal. Styles, LUTs and fonts can also restore the version a
         * reinstall replaced, which is the same one-step rollback their
         * managers already keep.
         */
        fun actionsFor(
            type: InstalledPackType,
            state: InstalledPackState,
            hasRollback: Boolean,
        ): Set<InstalledPackAction> {
            val supported = supportedActions(type)
            val restoresReplacedVersion = type == InstalledPackType.STYLE ||
                type == InstalledPackType.LUT ||
                type == InstalledPackType.FONT
            return buildSet {
                if (state == InstalledPackState.ACTIVE && InstalledPackAction.REMOVE in supported) {
                    add(InstalledPackAction.REMOVE)
                }
                val canRestore = when (state) {
                    InstalledPackState.REMOVED -> true
                    InstalledPackState.ACTIVE -> hasRollback && restoresReplacedVersion
                }
                if (canRestore && InstalledPackAction.RESTORE in supported) add(InstalledPackAction.RESTORE)
            }
        }
    }
}
