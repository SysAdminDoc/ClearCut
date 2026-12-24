package com.novacut.editor.engine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.novacut.editor.model.StabilizationProfile
import com.novacut.editor.model.TimelineTimebase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

enum class IncomingDocumentImportStatus {
    READY,
    BLOCKED,
    INVALID,
    IMPORTED,
}

data class IncomingDocumentImportPreview(
    val item: IncomingDocumentItem,
    val status: IncomingDocumentImportStatus,
    val title: String,
    val body: String,
    val details: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val canImportNow: Boolean = false,
    val captionImport: CaptionImportEngine.Preview? = null,
    /** For an EDL, the rate its timecode was read at, which the user can change and preview again. */
    val edlFrameRate: TimelineTimebase? = null,
)

@Singleton
class IncomingDocumentImportRouter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val templateManager: TemplateManager,
    private val effectShareEngine: EffectShareEngine,
    private val timelineImportEngine: TimelineImportEngine,
    private val stylePackManager: StylePackManager,
    private val stabilizationProfileManager: StabilizationProfileManager,
) {
    suspend fun preview(
        item: IncomingDocumentItem,
        edlTimebase: TimelineTimebase = TimelineTimebase(30),
    ): IncomingDocumentImportPreview = withContext(Dispatchers.IO) {
        // A picked bundle folder is a tree grant with no bytes of its own; its reader
        // applies the bundle's own listing and size limits instead.
        val isBundleFolder = item.kind == IncomingDocumentKind.TIMELINE_FCPXMLD &&
            item.uri.scheme == "content" &&
            DocumentsContract.isTreeUri(item.uri)
        val readability = if (isBundleFolder) null else validateReadable(item)
        if (readability != null) return@withContext readability

        when (item.kind) {
            IncomingDocumentKind.TEMPLATE -> previewTemplate(item)
            IncomingDocumentKind.EFFECT_PACK -> previewEffectPack(item)
            IncomingDocumentKind.STYLE_PACK -> previewStylePack(item)
            IncomingDocumentKind.LUT_CUBE -> previewLut(item) { LutEngine.parseCube(it) }
            IncomingDocumentKind.LUT_3DL -> previewLut(item) { LutEngine.parse3dl(it) }
            IncomingDocumentKind.OPENFX_DESCRIPTOR -> previewOpenFxDescriptor(item)
            IncomingDocumentKind.STABILIZATION_PROFILE -> previewStabilizationProfile(item)
            IncomingDocumentKind.PROJECT_ARCHIVE -> previewProjectArchive(item, edlTimebase)
            IncomingDocumentKind.TIMELINE_OTIO,
            IncomingDocumentKind.TIMELINE_FCPXML,
            IncomingDocumentKind.TIMELINE_FCPXMLD,
            IncomingDocumentKind.TIMELINE_EDL,
            IncomingDocumentKind.EDIT_DECISION_JSON -> previewTimelineImport(item, edlTimebase)
            IncomingDocumentKind.CAPTION_SRT,
            IncomingDocumentKind.CAPTION_WEBVTT -> previewCaptionImport(item)
        }
    }

    /**
     * Commit a previewed document. [preview] is read-only, so this is the only
     * entry point that writes anything, and it dispatches on the document's own
     * kind instead of assuming every confirmation is a template.
     *
     * Kinds whose preview reports `canImportNow = false` have no commit path and
     * are rejected here rather than silently routed to the wrong importer. A timeline
     * becomes a new project instead, through [timelineProject], so it never comes here.
     */
    suspend fun commit(item: IncomingDocumentItem): IncomingDocumentImportPreview {
        return when (item.kind) {
            IncomingDocumentKind.TEMPLATE -> importTemplate(item)
            IncomingDocumentKind.STYLE_PACK -> importStylePack(item)
            IncomingDocumentKind.STABILIZATION_PROFILE -> importStabilizationProfile(item)
            IncomingDocumentKind.EFFECT_PACK,
            IncomingDocumentKind.LUT_CUBE,
            IncomingDocumentKind.LUT_3DL,
            IncomingDocumentKind.OPENFX_DESCRIPTOR,
            IncomingDocumentKind.PROJECT_ARCHIVE,
            IncomingDocumentKind.TIMELINE_OTIO,
            IncomingDocumentKind.TIMELINE_FCPXML,
            IncomingDocumentKind.TIMELINE_FCPXMLD,
            IncomingDocumentKind.TIMELINE_EDL,
            IncomingDocumentKind.EDIT_DECISION_JSON,
            IncomingDocumentKind.CAPTION_SRT,
            IncomingDocumentKind.CAPTION_WEBVTT -> invalid(
                item = item,
                body = "${item.kind.displayName} files cannot be installed from the Projects screen. " +
                    "${item.kind.targetAction}.",
            )
        }
    }

    suspend fun importTemplate(item: IncomingDocumentItem): IncomingDocumentImportPreview = withContext(Dispatchers.IO) {
        if (item.kind != IncomingDocumentKind.TEMPLATE) {
            return@withContext invalid(item, "Only ClearCut template files can be imported from this preview.")
        }
        val readability = validateReadable(item)
        if (readability != null) return@withContext readability
        val result = templateManager.importTemplateFromUriDetailed(item.uri)
        val template = result.template
        if (template != null) {
            IncomingDocumentImportPreview(
                item = item,
                status = IncomingDocumentImportStatus.IMPORTED,
                title = "Template imported",
                body = "Saved \"${template.name}\" to Templates.",
                details = listOf(
                    "File kind: ${item.kind.displayName}",
                    "Target action: ${item.kind.targetAction}",
                    "Tracks: ${template.trackTypes.joinToString { it.name.lowercase() }}",
                    "Text overlays: ${template.textOverlayCount}",
                ),
                warnings = result.compatibilityReport?.issues.orEmpty().map { it.message } +
                    result.restoreReport.takeIf { it.isPartial }
                        ?.let { listOf("Template document was partially restored: ${it.summary()}.") }
                        .orEmpty(),
                canImportNow = false,
            )
        } else {
            invalid(
                item = item,
                body = templateImportFailureMessage(result.failure),
                warnings = result.compatibilityReport?.issues.orEmpty().map { it.message },
            )
        }
    }

    suspend fun importStylePack(item: IncomingDocumentItem): IncomingDocumentImportPreview = withContext(Dispatchers.IO) {
        if (item.kind != IncomingDocumentKind.STYLE_PACK) {
            return@withContext invalid(item, "Only .ncstyle files can be imported as style packs.")
        }
        val readability = validateReadable(item)
        if (readability != null) return@withContext readability
        val result = stylePackManager.importFromUri(item.uri)
        val pack = result.pack
        if (pack != null) {
            IncomingDocumentImportPreview(
                item = item,
                status = IncomingDocumentImportStatus.IMPORTED,
                title = "Style pack installed",
                body = "\"${pack.name}\" added ${pack.styles.size} styles to the caption gallery.",
                details = listOf(
                    "File kind: ${item.kind.displayName}",
                    "Target action: ${item.kind.targetAction}",
                    "Pack: ${pack.name} v${pack.version}",
                    "Author: ${pack.author.ifBlank { "Unknown" }}",
                    "Styles: ${pack.styles.size}",
                    "Schema: v${pack.schemaVersion}",
                    "Content hash: ${pack.contentHash.ifBlank { "not recorded" }}",
                    "Source: ${pack.provenanceSource ?: "not specified"}",
                    "Reason code: ${result.reasonCode}",
                    "Rollback available: ${stylePackManager.canRollback(pack.id)}",
                ),
                warnings = result.warnings,
                canImportNow = false,
            )
        } else {
            invalid(
                item = item,
                body = stylePackFailureMessage(result.failure),
                warnings = result.warnings,
                reasonCode = result.reasonCode,
            )
        }
    }

    private fun previewStylePack(item: IncomingDocumentItem): IncomingDocumentImportPreview {
        val json = readText(item) ?: return invalid(item, "ClearCut could not read this style-pack file.")
        // Validation only: preview must not install. Installing happens in commit().
        val result = stylePackManager.validateFromJson(json)
        val pack = result.pack
        if (pack == null) {
            return invalid(item, stylePackFailureMessage(result.failure), result.warnings, result.reasonCode)
        }
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.READY,
            title = "Style pack ready to install",
            body = "\"${pack.name}\" contains ${pack.styles.size} caption/text styles.",
            details = baseDetails(item) + listOf(
                "Pack: ${pack.name} v${pack.version}",
                "Author: ${pack.author.ifBlank { "Unknown" }}",
                "License: ${pack.license.ifBlank { "Not specified" }}",
                "Styles: ${pack.styles.size}",
                "Schema: v${pack.schemaVersion}",
                "Content hash: ${pack.contentHash.ifBlank { "computed on install" }}",
                "Source: ${pack.provenanceSource ?: "not specified; recorded as local import on install"}",
                "Reason code: ${result.reasonCode}",
                "Rollback available: ${stylePackManager.canRollback(pack.id)}",
            ),
            warnings = result.warnings + "Nothing was installed during preview; choose Import to install.",
            canImportNow = true,
        )
    }

    private fun previewTemplate(item: IncomingDocumentItem): IncomingDocumentImportPreview {
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.READY,
            title = "Template ready for review",
            body = "ClearCut can run the existing template compatibility checks before saving this file to Templates.",
            details = baseDetails(item),
            warnings = emptyList(),
            canImportNow = true,
        )
    }

    private suspend fun previewEffectPack(item: IncomingDocumentItem): IncomingDocumentImportPreview {
        val validation = effectShareEngine.validateEffects(item.uri)
        val imported = validation.imported
            ?: return invalid(
                item = item,
                body = effectPackFailureMessage(validation.failure),
                warnings = validation.warnings,
                reasonCode = validation.reasonCode,
            )
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.READY,
            title = "Effect pack validated",
            body = "Open an editor project, select a clip, and use Effect Library import to apply this pack.",
            details = baseDetails(item) + listOf(
                "Effect pack: ${imported.name}",
                "Video effects: ${imported.effects.size}",
                "Audio effects: ${imported.audioEffects.size}",
                "Color grade: ${if (imported.colorGrade != null) "included" else "not included"}",
                "LUT: ${when {
                    imported.embeddedLut != null -> "embedded"
                    imported.colorGrade?.lutPath != null -> "local reference"
                    else -> "not included"
                }}",
                "Schema: v${validation.schemaVersion}",
                "Content hash: ${validation.contentHash ?: "computed for legacy pack on export"}",
                "Source: ${validation.provenanceSource ?: "not specified"}",
                "Reason code: ${validation.reasonCode}",
            ),
            warnings = validation.warnings + "No clip was changed from the Projects screen.",
            canImportNow = false,
        )
    }

    private suspend fun previewStabilizationProfile(item: IncomingDocumentItem): IncomingDocumentImportPreview {
        val result = stabilizationProfileManager.validateUri(item.uri, item.displayName)
        val profile = result.profile
            ?: return invalid(
                item = item,
                body = stabilizationProfileFailureMessage(result.failure),
                warnings = result.warnings,
                reasonCode = result.reasonCode,
            )
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.READY,
            title = "Stabilization profile ready",
            body = "${profile.name} contains reusable offline lens, motion, crop, and sync assumptions.",
            details = baseDetails(item) + listOf(
                "Profile: ${profile.name}",
                "Lens: ${profile.lens.name}",
                "Motion: ${profile.motion.algorithm}",
                "Crop scale: ${"%.2f".format(profile.cropScale)}",
                "Sync offset: ${profile.syncOffsetMs} ms",
                "Smoothing: ${"%.2f".format(profile.motion.smoothingStrength)} over ${profile.motion.smoothingWindow} samples",
            ) + stabilizationSourceDetails(profile) + listOf(
                "Schema: v${result.schemaVersion}",
                "Content hash: ${result.contentHash ?: "not recorded"}",
                "Source: ${result.provenanceSource ?: "not specified"}",
                "Reason code: ${result.reasonCode}",
            ),
            warnings = result.warnings + "Nothing was activated during preview; choose Import to make this the active offline profile.",
            canImportNow = true,
        )
    }

    private suspend fun importStabilizationProfile(item: IncomingDocumentItem): IncomingDocumentImportPreview {
        val result = stabilizationProfileManager.importFromUri(item.uri, item.displayName)
        val profile = result.profile
            ?: return invalid(
                item = item,
                body = stabilizationProfileFailureMessage(result.failure),
                warnings = result.warnings,
                reasonCode = result.reasonCode,
            )
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.IMPORTED,
            title = "Stabilization profile activated",
            body = "${profile.name} will be used by the next offline stabilization analysis.",
            details = baseDetails(item) + listOf(
                "Profile: ${profile.name}",
                "Lens: ${profile.lens.name}",
                "Motion: ${profile.motion.algorithm}",
                "Crop scale: ${"%.2f".format(profile.cropScale)}",
                "Sync offset: ${profile.syncOffsetMs} ms",
            ) + stabilizationSourceDetails(profile) + listOf(
                "Reason code: ${result.reasonCode}",
            ),
            warnings = result.warnings,
            canImportNow = false,
        )
    }

    private fun previewLut(
        item: IncomingDocumentItem,
        parse: (File) -> LutEngine.Lut3D?,
    ): IncomingDocumentImportPreview {
        val tempFile = copyToPreviewFile(item) ?: return invalid(item, "ClearCut could not copy this LUT for validation.")
        return try {
            val lut = parse(tempFile)
                ?: return invalid(item, "This LUT is malformed or uses an unsupported table shape.")
            IncomingDocumentImportPreview(
                item = item,
                status = IncomingDocumentImportStatus.READY,
                title = "LUT validated",
                body = "Open Color Grading in an editor project to apply this LUT to a selected clip.",
                details = baseDetails(item) + listOf(
                    "LUT size: ${lut.size}x${lut.size}x${lut.size}",
                    "Entries: ${lut.data.size / 3}",
                ),
                warnings = listOf("No project color grade was changed from the Projects screen."),
                canImportNow = false,
            )
        } finally {
            tempFile.delete()
        }
    }

    private fun previewOpenFxDescriptor(item: IncomingDocumentItem): IncomingDocumentImportPreview {
        val json = readText(item) ?: return invalid(item, "ClearCut could not read this descriptor.")
        val descriptor = OpenFxDescriptor.fromJson(json)
            ?: return invalid(item, "This .ncfxd file did not match ClearCut's OpenFX descriptor schema.")
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.READY,
            title = "OpenFX descriptor validated",
            body = "ClearCut can carry this metadata alongside effect packs for future timeline interchange.",
            details = baseDetails(item) + listOf(
                "ClearCut effect: ${descriptor.novaCutEffectId}",
                "OpenFX effect: ${descriptor.openfxId}",
                "Parameters: ${descriptor.parameters.size}",
            ),
            warnings = listOf("Descriptors are metadata only; no runtime effect was installed."),
            canImportNow = false,
        )
    }

    private suspend fun previewProjectArchive(
        item: IncomingDocumentItem,
        edlTimebase: TimelineTimebase,
    ): IncomingDocumentImportPreview {
        val preview = ProjectArchive.previewArchive(context, item.uri)
        val report = preview.report
        if (!preview.valid) {
            // A Final Cut bundle sent as a plain .zip (renamed, or zipped by a cloud drive)
            // isn't a project archive. If the zip names an Info.fcpxml, preview it as the bundle.
            if (item.displayName.endsWith(".zip", ignoreCase = true)) {
                val bundle = timelineImportEngine.readFcpxmlBundle(item.uri)
                if (bundle is FcpxmlBundle.Result.Loaded || (bundle as? FcpxmlBundle.Result.Refused)?.isBundle == true) {
                    return previewTimelineImport(
                        item = item.copy(kind = IncomingDocumentKind.TIMELINE_FCPXMLD),
                        edlTimebase = edlTimebase,
                        alreadyRead = timelineImportEngine.importFcpxmlBundle(bundle),
                    )
                }
            }
            return invalid(
                item = item,
                body = preview.errorMessage ?: "This archive could not be validated.",
                warnings = report.warnings,
            )
        }
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.READY,
            title = "Project archive validated",
            body = "Open an editor project and use Archive Transfer import to restore this archive intentionally.",
            details = baseDetails(item) + listOf(
                "Archive report: ${report.summary}",
                "Packaged media declared: ${preview.packagedMedia}/${report.mediaTotal}",
                "Schema version: ${report.schemaVersion}",
            ),
            warnings = report.warnings + listOf(
                "Preview read bounded project metadata only; no archive media was extracted."
            ),
            canImportNow = false,
        )
    }

    private fun timelineFormat(kind: IncomingDocumentKind): TimelineImportEngine.Format? = when (kind) {
        IncomingDocumentKind.TIMELINE_OTIO -> TimelineImportEngine.Format.OTIO
        IncomingDocumentKind.TIMELINE_FCPXML,
        IncomingDocumentKind.TIMELINE_FCPXMLD -> TimelineImportEngine.Format.FCPXML
        IncomingDocumentKind.TIMELINE_EDL -> TimelineImportEngine.Format.EDL
        IncomingDocumentKind.EDIT_DECISION_JSON -> TimelineImportEngine.Format.EDIT_DECISION_JSON
        else -> null
    }

    private suspend fun readTimeline(
        item: IncomingDocumentItem,
        format: TimelineImportEngine.Format,
        edlTimebase: TimelineTimebase,
    ): TimelineImportEngine.ImportResult = if (item.kind == IncomingDocumentKind.TIMELINE_FCPXMLD) {
        timelineImportEngine.importFcpxmlBundle(item.uri)
    } else {
        timelineImportEngine.import(item.uri, format = format, edlTimebase = edlTimebase)
    }

    /**
     * Read a previewed timeline again and build it as a new project named [name]. Nothing is
     * saved here; the caller owns the save. Null when the file no longer reads as importable.
     */
    suspend fun timelineProject(
        item: IncomingDocumentItem,
        edlTimebase: TimelineTimebase,
        name: String,
        fallbackTimebase: TimelineTimebase,
    ): ProjectDocument? = withContext(Dispatchers.IO) {
        val format = timelineFormat(item.kind) ?: return@withContext null
        readTimeline(item, format, edlTimebase).toNewProjectDocument(name, fallbackTimebase)
    }

    private suspend fun previewTimelineImport(
        item: IncomingDocumentItem,
        edlTimebase: TimelineTimebase,
        alreadyRead: TimelineImportEngine.ImportResult? = null,
    ): IncomingDocumentImportPreview {
        val format = timelineFormat(item.kind) ?: return invalid(item, "Unknown timeline interchange format.")
        val fidelity = timelineImportEngine.roundTripFidelity(format)
        val result = alreadyRead ?: readTimeline(item, format, edlTimebase)
        val isEdl = format == TimelineImportEngine.Format.EDL
        val readRate = result.exchangeResult?.timebase
        val rateDetail = when {
            !isEdl || readRate == null -> null
            readRate != edlTimebase -> "Frame rate: ${readRate.frameRateLabel}, from the EDL's drop-frame timecode"
            else -> "Frame rate: ${readRate.frameRateLabel}, assumed because an EDL doesn't record one; pick another rate below if it was cut at a different one"
        }
        val label = if (item.kind == IncomingDocumentKind.TIMELINE_FCPXMLD) item.kind.displayName else format.displayName
        val report = result.fidelityReport
        val reportIssues = report?.issues.orEmpty().map { issue ->
            "${issue.severity.name.lowercase().replaceFirstChar { it.uppercase() }}: ${issue.message}"
        }
        val schemaTooNew = result.exchangeResult?.schemaTooNew == true
        val ready = result.readyForNewProject
        val status = if (ready) {
            IncomingDocumentImportStatus.READY
        } else {
            IncomingDocumentImportStatus.BLOCKED
        }
        val captionCount = result.exchangeResult?.tracks.orEmpty()
            .sumOf { track -> track.clips.sumOf { clip -> clip.captions.size } }
        return IncomingDocumentImportPreview(
            item = item,
            status = status,
            title = if (schemaTooNew) {
                "$label requires a newer ClearCut version"
            } else if (ready) {
                "$label import preview ready"
            } else {
                "$label import needs review"
            },
            body = if (schemaTooNew) {
                "This edit-decision file was rejected before any timeline state was created. Export it with a compatible ClearCut schema version."
            } else {
                if (ready) {
                    "Import makes a new project from this timeline. Your other projects aren't touched."
                } else {
                    "This timeline can't be imported until the problems below are fixed in the app that made it."
                }
            },
            details = baseDetails(item) + listOf(
                "Expected fidelity: ${fidelity.displayName}",
                fidelity.warningCopy,
                "Parsed tracks: ${result.exchangeResult?.tracks?.size ?: 0}",
                "Parsed clips: ${result.exchangeResult?.tracks.orEmpty().sumOf { it.clips.size }}",
                "Timeline markers: ${result.exchangeResult?.timelineMarkers?.size ?: 0}",
                "Captions: $captionCount",
                "Text overlays: ${result.exchangeResult?.textOverlays?.size ?: 0}",
                result.exchangeResult?.schemaVersion?.let { "Schema version: v$it" }
                    ?: "Schema version: unavailable",
                "Fidelity report: ${report?.summary ?: "unavailable"}",
                rateDetail,
                if (result.unresolvedMediaUris.isEmpty()) {
                    "Unresolved media: none"
                } else {
                    "Missing media: ${result.unresolvedMediaUris.size}. Those clips open offline, so relink them in Media Manager after you import"
                },
            ).filterNotNull(),
            warnings = (result.warnings + reportIssues).distinct(),
            canImportNow = ready,
            edlFrameRate = edlTimebase.takeIf { isEdl },
        )
    }

    private fun previewCaptionImport(item: IncomingDocumentItem): IncomingDocumentImportPreview {
        val format = CaptionImportEngine.formatFor(item.kind)
            ?: return invalid(item, "Unsupported caption format.")
        val bytes = readBytes(item)
            ?: return invalid(
                item,
                "ClearCut could not read this caption file within its bounded import limit.",
            )
        val analysis = CaptionImportEngine.analyze(bytes, format)
        val details = baseDetails(item) + captionDetails(analysis)
        val failure = analysis.failure
        if (failure != null) {
            return IncomingDocumentImportPreview(
                item = item,
                status = IncomingDocumentImportStatus.INVALID,
                title = "Caption import blocked",
                body = captionFailureMessage(failure),
                details = details,
                warnings = analysis.warnings + "No project data was changed.",
                canImportNow = false,
                captionImport = analysis,
            )
        }
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.READY,
            title = "Caption preview ready",
            body = "Preview is non-mutating. Open Caption Editor on a selected clip to apply this import as one undoable edit.",
            details = details + "Time mapping: source timestamps are offset by the selected clip's timeline start and clipped to that clip.",
            warnings = analysis.warnings + "No project data was changed during preview.",
            canImportNow = false,
            captionImport = analysis,
        )
    }

    private fun validateReadable(item: IncomingDocumentItem): IncomingDocumentImportPreview? {
        if (item.uri.scheme != "content") {
            return invalid(item, "Only content:// document grants are accepted.")
        }
        val knownSize = item.sizeBytes
        if (knownSize != null && knownSize > item.kind.maxBytes) {
            return invalid(item, "This file is larger than ClearCut's ${item.kind.displayName} import limit.")
        }
        val readable = runCatching {
            context.contentResolver.openAssetFileDescriptor(item.uri, "r")?.use { descriptor ->
                descriptor.length != 0L
            } ?: false
        }.getOrDefault(false)
        return if (readable) null else invalid(item, "ClearCut could not read this document grant.")
    }

    private fun copyToPreviewFile(item: IncomingDocumentItem): File? {
        val dir = File(context.cacheDir, "document-import-preview").apply { mkdirs() }
        val extension = PluginRegistry.kindForFileName(item.displayName)?.fileExtension
            ?: ".bin"
        val file = File(dir, "preview-${System.currentTimeMillis()}$extension")
        return try {
            context.contentResolver.openInputStream(item.uri)?.use { input ->
                file.outputStream().use { output ->
                    copyWithLimit(input, output, item.kind.maxBytes)
                }
            } ?: return null
            file.takeIf { it.length() > 0L }
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    private fun readText(item: IncomingDocumentItem): String? {
        return try {
            context.contentResolver.openInputStream(item.uri)?.use { stream ->
                readUtf8WithByteLimit(stream, item.kind.maxBytes)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readBytes(item: IncomingDocumentItem): ByteArray? {
        return try {
            context.contentResolver.openInputStream(item.uri)?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_READ_BUFFER_BYTES)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    if (output.size().toLong() > item.kind.maxBytes) return null
                }
                output.toByteArray()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun captionDetails(analysis: CaptionImportEngine.Preview): List<String> {
        val encoding = analysis.encoding?.displayName ?: "unknown"
        val confidence = "%.0f%%".format(java.util.Locale.US, analysis.languageConfidence * 100f)
        return listOf(
            "Format: ${analysis.format.displayName}",
            "Encoding: $encoding",
            "Cues: ${analysis.cues.size}",
            "Duration: ${formatDuration(analysis.durationMs)}",
            "Language guess: ${analysis.language} ($confidence confidence)",
            "Overlaps: ${analysis.overlapCount}",
            "Invalid cues: ${analysis.invalidCueCount}",
        )
    }

    private fun captionFailureMessage(failure: CaptionImportEngine.Failure): String {
        return when (failure) {
            CaptionImportEngine.Failure.OVERSIZED -> "Caption file is larger than ClearCut's bounded import limit."
            CaptionImportEngine.Failure.EMPTY -> "Caption file is empty."
            CaptionImportEngine.Failure.BINARY -> "This file contains binary content and is not a text caption file."
            CaptionImportEngine.Failure.UNSUPPORTED_ENCODING -> "Caption encoding is unsupported or malformed. Use UTF-8 or UTF-16 text."
            CaptionImportEngine.Failure.INVALID_HEADER -> "WebVTT files must begin with a valid WEBVTT header."
            CaptionImportEngine.Failure.INVALID_CUES -> "One or more caption cues are invalid; the file was not imported."
            CaptionImportEngine.Failure.EXCESSIVE_CUES -> "Caption file contains more cues than ClearCut allows in one import."
            CaptionImportEngine.Failure.NO_CUES -> "No valid caption cues were found."
        }
    }

    private fun baseDetails(item: IncomingDocumentItem): List<String> {
        return listOfNotNull(
            "File: ${item.displayName}",
            "File kind: ${item.kind.displayName}",
            "Target action: ${item.kind.targetAction}",
            item.mimeType?.let { "MIME type: $it" },
            item.sizeBytes?.let { "Size: ${formatBytes(it)}" },
        )
    }

    private fun invalid(
        item: IncomingDocumentItem,
        body: String,
        warnings: List<String> = emptyList(),
        reasonCode: String? = null,
    ): IncomingDocumentImportPreview {
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.INVALID,
            title = "Document import blocked",
            body = body,
            details = baseDetails(item) + reasonCode?.let { listOf("Reason code: $it") }.orEmpty(),
            warnings = warnings.ifEmpty { listOf("No project data was changed.") },
            canImportNow = false,
        )
    }

    private fun blocked(
        item: IncomingDocumentItem,
        body: String,
        warnings: List<String>,
    ): IncomingDocumentImportPreview {
        return IncomingDocumentImportPreview(
            item = item,
            status = IncomingDocumentImportStatus.BLOCKED,
            title = "${item.kind.displayName} support is pending",
            body = body,
            details = baseDetails(item),
            warnings = warnings,
            canImportNow = false,
        )
    }

    private fun stylePackFailureMessage(failure: StylePackFailure): String {
        return when (failure) {
            StylePackFailure.NONE -> "Style pack import failed."
            StylePackFailure.UNREADABLE -> "ClearCut could not read this file."
            StylePackFailure.INVALID_JSON -> "File is not valid JSON."
            StylePackFailure.MISSING_REQUIRED_FIELDS -> "Pack is missing required fields (id, name, or styles)."
            StylePackFailure.INVALID_SCHEMA -> "Pack schemaVersion must be a positive integer."
            StylePackFailure.WRONG_KIND -> "This file declares a different declarative pack type."
            StylePackFailure.INCOMPATIBLE_VERSION -> "Pack requires a newer version of ClearCut."
            StylePackFailure.MISSING_MANIFEST_FIELDS -> "Current-schema packs must declare compatibility and provenance metadata."
            StylePackFailure.UNKNOWN_REQUIRED_CAPABILITY -> "Pack requires a capability this ClearCut build does not support."
            StylePackFailure.INCOMPATIBLE_APP_VERSION -> "Pack requires a newer version of ClearCut."
            StylePackFailure.UNSAFE_CONTENT -> "Pack contains executable or plugin content, which ClearCut rejects."
            StylePackFailure.INVALID_STYLE_ENTRY -> "Pack contains an invalid style entry."
            StylePackFailure.MISSING_CONTENT_HASH -> "Current-schema packs must include a content hash."
            StylePackFailure.HASH_MISMATCH -> "Pack content failed its integrity check."
            StylePackFailure.EMPTY_STYLES -> "Pack contains no styles."
            StylePackFailure.DUPLICATE_ID -> "Pack contains duplicate style IDs."
            StylePackFailure.OVERSIZED -> "Pack file is too large."
            StylePackFailure.WRITE_FAILED -> "Could not save pack to device storage."
        }
    }

    private fun effectPackFailureMessage(failure: EffectShareEngine.EffectPackFailure): String {
        return when (failure) {
            EffectShareEngine.EffectPackFailure.NONE -> "Effect pack validation failed."
            EffectShareEngine.EffectPackFailure.UNREADABLE -> "ClearCut could not read this effect pack."
            EffectShareEngine.EffectPackFailure.INVALID_JSON -> "Effect pack is not valid JSON."
            EffectShareEngine.EffectPackFailure.INVALID_SCHEMA -> "Effect pack schemaVersion must be a positive integer."
            EffectShareEngine.EffectPackFailure.WRONG_KIND -> "This file declares a different declarative pack type."
            EffectShareEngine.EffectPackFailure.INCOMPATIBLE_VERSION -> "Effect pack requires a newer version of ClearCut."
            EffectShareEngine.EffectPackFailure.MISSING_MANIFEST_FIELDS -> "Current-schema effect packs must declare compatibility and provenance metadata."
            EffectShareEngine.EffectPackFailure.UNKNOWN_REQUIRED_CAPABILITY -> "Effect pack requires a capability this ClearCut build does not support."
            EffectShareEngine.EffectPackFailure.INCOMPATIBLE_APP_VERSION -> "Effect pack requires a newer version of ClearCut."
            EffectShareEngine.EffectPackFailure.UNSAFE_CONTENT -> "Effect pack contains executable or plugin content, which ClearCut rejects."
            EffectShareEngine.EffectPackFailure.MISSING_CONTENT_HASH -> "Current-schema effect packs must include a content hash."
            EffectShareEngine.EffectPackFailure.HASH_MISMATCH -> "Effect pack content failed its integrity check."
            EffectShareEngine.EffectPackFailure.INVALID_ENTRY -> "Effect pack contains an unsupported or invalid effect entry."
            EffectShareEngine.EffectPackFailure.INVALID_LUT -> "Effect pack contains a malformed or unsupported embedded LUT."
        }
    }

    private fun stabilizationSourceDetails(profile: StabilizationProfile): List<String> {
        val source = profile.importedFrom ?: return emptyList()
        return listOfNotNull(
            "Converted from: ${source.format.replaceFirstChar { it.uppercase() }} project, format v${source.formatVersion}",
            source.appVersion?.let { "Written by: Gyroflow $it" },
            "Original file SHA-256: ${source.sourceSha256}",
        )
    }

    private fun stabilizationProfileFailureMessage(failure: StabilizationProfileFailure): String {
        return when (failure) {
            StabilizationProfileFailure.NONE -> "Stabilization profile validation failed."
            StabilizationProfileFailure.UNREADABLE -> "ClearCut could not read this stabilization profile."
            StabilizationProfileFailure.INVALID_JSON -> "Stabilization profile is not valid JSON."
            StabilizationProfileFailure.INVALID_SCHEMA -> "Stabilization profile schemaVersion is invalid."
            StabilizationProfileFailure.WRONG_KIND -> "This file declares a different declarative pack type."
            StabilizationProfileFailure.INCOMPATIBLE_VERSION,
            StabilizationProfileFailure.INCOMPATIBLE_APP_VERSION -> "Stabilization profile requires a newer ClearCut version."
            StabilizationProfileFailure.MISSING_REQUIRED_METADATA -> "Profile is missing required lens, motion, crop, or provenance metadata."
            StabilizationProfileFailure.UNSAFE_CONTENT -> "Profile contains executable or plugin content, which ClearCut rejects."
            StabilizationProfileFailure.MISSING_CONTENT_HASH -> "Current-schema profiles must include a content hash."
            StabilizationProfileFailure.HASH_MISMATCH -> "Profile content failed its integrity check."
            StabilizationProfileFailure.UNKNOWN_REQUIRED_CAPABILITY -> "Profile requires a capability this ClearCut build does not support."
            StabilizationProfileFailure.FILE_TOO_LARGE -> "This file is larger than ClearCut's stabilization import limit."
            StabilizationProfileFailure.TOO_COMPLEX -> "This file is nested too deeply or holds too many values to read safely."
            StabilizationProfileFailure.VALUE_OUT_OF_RANGE -> "A setting in this file is outside the range its format allows."
            StabilizationProfileFailure.UNSUPPORTED_TRANSFORM -> "This file uses a lens, projection, smoothing or transform ClearCut can't reproduce."
        }
    }

    private fun templateImportFailureMessage(failure: TemplateImportFailure): String {
        return when (failure) {
            TemplateImportFailure.INCOMPATIBLE -> "Template needs a newer ClearCut version or unsupported tools."
            TemplateImportFailure.OVERSIZED_FILE -> "Template file is too large."
            TemplateImportFailure.INVALID_JSON,
            TemplateImportFailure.INVALID_STATE -> "Template file is not readable."
            TemplateImportFailure.UNREADABLE_FILE,
            TemplateImportFailure.WRITE_FAILED,
            TemplateImportFailure.NONE -> "Template import failed."
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kib = bytes / 1024.0
        if (kib < 1024.0) return "%.1f KB".format(kib)
        val mib = kib / 1024.0
        if (mib < 1024.0) return "%.1f MB".format(mib)
        return "%.2f GB".format(mib / 1024.0)
    }

    private fun formatDuration(durationMs: Long): String {
        val totalSeconds = durationMs / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    private companion object {
        const val DEFAULT_READ_BUFFER_BYTES = 16 * 1024
    }
}
