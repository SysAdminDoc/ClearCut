package com.novacut.editor.engine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.novacut.editor.engine.TimelineExchangeEngine.TimelineExchangeFormat
import com.novacut.editor.model.Project
import com.novacut.editor.model.Clip
import com.novacut.editor.model.TimelineTimebase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Safe, preview-first timeline import boundary.
 *
 * Parsing produces an immutable [ImportResult]. Nothing is persisted by this
 * class. A caller must inspect the fidelity/media report and explicitly call
 * [commit] to receive one canonical [ProjectDocument] for the existing atomic
 * save boundary.
 */
@Singleton
class TimelineImportEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val timelineExchangeEngine: TimelineExchangeEngine,
    private val timelineExchangeValidator: TimelineExchangeValidator,
    private val mediaRelinkProbe: MediaRelinkProbe,
) {
    private val mediaBoundary by lazy { ImportedMediaBoundary.forContext(context) }

    enum class Format(val extension: String, val displayName: String) {
        FCPXML("fcpxml", "Final Cut Pro XML"),
        OTIO("otio", "OpenTimelineIO JSON"),
        EDL("edl", "CMX 3600 EDL"),
        EDIT_DECISION_JSON(EditDecisionJsonEngine.FILE_EXTENSION, "ClearCut edit-decision JSON"),
    }

    data class ImportResult(
        /** Kept for callers that already expect a persisted project payload. */
        val project: Project? = null,
        val warnings: List<String> = emptyList(),
        val droppedEffects: Int = 0,
        val unresolvedMediaUris: List<String> = emptyList(),
        val exchangeResult: TimelineExchangeEngine.ExchangeResult? = null,
        val fidelityReport: TimelineExchangeValidator.Report? = null,
        val mediaRelinkReports: List<MediaRelinkProbe.ClipRelinkReport> = emptyList(),
        /** Every blocking issue is a source that can't be found, so the edit can still open with that media offline. */
        val blockedOnlyByMissingMedia: Boolean = false,
    ) {
        /** Parsing succeeded, but unresolved media or loss errors still gate commit. */
        val success: Boolean
            get() = project != null ||
                (exchangeResult != null && fidelityReport?.canProceed == true)

        val readyForAtomicCommit: Boolean
            get() = exchangeResult != null &&
                !exchangeResult.schemaTooNew &&
                fidelityReport?.canProceed == true

        fun toProjectDocument(targetProject: Project, playheadMs: Long = 0L): ProjectDocument? {
            if (!readyForAtomicCommit) return null
            return exchangeResult?.toProjectDocument(targetProject, playheadMs)
        }

        /** A new project can be made from this file, with any missing sources left offline to relink. */
        val readyForNewProject: Boolean
            get() = readyForAtomicCommit ||
                (exchangeResult != null && !exchangeResult.schemaTooNew && blockedOnlyByMissingMedia)

        /**
         * The edit as a brand-new project named [name]. A missing local source keeps its path so the
         * editor can list it for relink. A missing source anywhere else (a web address, an unknown
         * scheme) is cleared, so opening a stranger's file never fetches what it names.
         */
        fun toNewProjectDocument(
            name: String,
            fallbackTimebase: TimelineTimebase,
            cleared: Uri = Uri.EMPTY,
        ): ProjectDocument? {
            val exchange = exchangeResult ?: return null
            if (!readyForNewProject) return null
            val offline = unresolvedMediaUris.toSet()
            fun keepLocal(clip: Clip): Clip {
                val scheme = clip.sourceUri.scheme?.lowercase()
                val remote = clip.sourceUri.toString() in offline && scheme != "file" && scheme != "content"
                return clip.copy(
                    sourceUri = if (remote) cleared else clip.sourceUri,
                    compoundClips = clip.compoundClips.map(::keepLocal),
                )
            }
            val tracks = exchange.tracks.map { track -> track.copy(clips = track.clips.map(::keepLocal)) }
            val timebase = exchange.timebase ?: fallbackTimebase
            val project = Project(
                name = name,
                frameRate = timebase.nominalFramesPerSecond,
                frameRateNumerator = timebase.numerator,
                frameRateDenominator = timebase.denominator,
                durationMs = tracks.maxOfOrNull { track -> track.clips.maxOfOrNull { it.timelineEndMs } ?: 0L } ?: 0L,
            )
            return exchange.copy(tracks = tracks).toProjectDocument(project)
        }
    }

    fun detectFormat(uri: Uri): Format? {
        val name = uri.lastPathSegment?.lowercase() ?: return null
        return Format.values().firstOrNull { name.endsWith(".${it.extension}") }
    }

    /**
     * Round-trip fidelity hint for a (source NLE, format) pair. The value is a
     * preview label, not permission to skip the measured issue report.
     */
    fun roundTripFidelity(format: Format): RoundTripFidelity = when (format) {
        Format.FCPXML -> RoundTripFidelity.GOOD
        Format.OTIO -> RoundTripFidelity.EXCELLENT
        Format.EDL -> RoundTripFidelity.LIMITED
        Format.EDIT_DECISION_JSON -> RoundTripFidelity.EXCELLENT
    }

    enum class RoundTripFidelity(val displayName: String, val warningCopy: String) {
        EXCELLENT("Excellent", "Most timeline data will be preserved."),
        GOOD("Good", "Clip + timing data are preserved; provider-specific metadata may be dropped."),
        LIMITED("Limited", "Cut decisions only. Effects, transitions, and overlays may not be imported."),
    }

    /**
     * Read, parse, probe media, and produce a non-mutating import preview. An EDL doesn't
     * record its frame rate, so its colon timecode is counted at [edlTimebase]; drop-frame
     * timecode names 29.97 or 59.94 on its own.
     */
    suspend fun import(
        uri: Uri,
        format: Format? = null,
        mediaRelocation: Map<String, Uri> = emptyMap(),
        edlTimebase: TimelineTimebase = TimelineTimebase(30),
    ): ImportResult = withContext(Dispatchers.IO) {
        val detected = format ?: detectFormat(uri) ?: return@withContext ImportResult(
            warnings = listOf("Unknown file format"),
        )
        val raw = readUtf8(uri, detected.maxBytes)
            ?: return@withContext ImportResult(
                warnings = listOf("${detected.displayName} file could not be read within the import limit."),
            )
        importText(
            raw = raw,
            format = detected,
            mediaRelocation = mediaRelocation,
            probeMedia = true,
            edlTimebase = edlTimebase,
        )
    }

    /** JVM/instrumentation-friendly parser entry point with optional media probing. */
    suspend fun importText(
        raw: String,
        format: Format,
        mediaRelocation: Map<String, Uri> = emptyMap(),
        probeMedia: Boolean = false,
        uriParser: (String) -> Uri? = Uri::parse,
        edlTimebase: TimelineTimebase = TimelineTimebase(30),
    ): ImportResult {
        val parsed = when (format) {
            Format.OTIO -> timelineExchangeEngine.importFromOtio(raw, uriParser)
            Format.FCPXML -> timelineExchangeEngine.importFromFcpxml(raw, uriParser)
            Format.EDL -> timelineExchangeEngine.importFromEdl(raw, edlTimebase, uriParser)
            Format.EDIT_DECISION_JSON -> timelineExchangeEngine.importFromEditDecisionJson(raw, uriParser)
        }
        return preview(parsed, format, mediaRelocation, probeMedia)
    }

    /**
     * Read, check and preview a Final Cut Pro `.fcpxmld` bundle: a picked bundle folder
     * (a tree URI) or the zip a Mac makes when one is sent. Nothing is probed, because the
     * only media that resolve are files inside the bundle itself.
     */
    suspend fun importFcpxmlBundle(
        uri: Uri,
        mediaRelocation: Map<String, Uri> = emptyMap(),
    ): ImportResult = withContext(Dispatchers.IO) {
        val read = try {
            if (DocumentsContract.isTreeUri(uri)) readBundleTree(uri) else readBundleArchive(uri)
        } catch (_: IOException) {
            FcpxmlBundle.Result.Refused("ClearCut couldn't read it")
        } catch (_: SecurityException) {
            FcpxmlBundle.Result.Refused("ClearCut lost permission to read it")
        } catch (_: IllegalArgumentException) {
            FcpxmlBundle.Result.Refused("ClearCut couldn't read it")
        } catch (_: UnsupportedOperationException) {
            // A provider that can't list a folder's children throws this from query().
            FcpxmlBundle.Result.Refused("the app holding that folder can't list what's in it")
        }
        when (read) {
            is FcpxmlBundle.Result.Refused -> ImportResult(
                warnings = listOf("Final Cut Pro XML bundle wasn't imported: ${read.reason}."),
            )
            is FcpxmlBundle.Result.Loaded -> importFcpxmlBundle(read, mediaRelocation)
        }
    }

    /** Preview a bundle whose listing already passed [FcpxmlBundle]'s checks. */
    internal suspend fun importFcpxmlBundle(
        bundle: FcpxmlBundle.Result.Loaded,
        mediaRelocation: Map<String, Uri> = emptyMap(),
        uriParser: (String) -> Uri? = Uri::parse,
    ): ImportResult = preview(
        parsed = timelineExchangeEngine.importFromFcpxml(bundle.xml, uriParser, bundle),
        format = Format.FCPXML,
        mediaRelocation = mediaRelocation,
        probeMedia = false,
    )

    private fun readBundleArchive(uri: Uri): FcpxmlBundle.Result {
        val dir = File(context.cacheDir, "fcpxmld-import")
        if (!dir.mkdirs() && !dir.isDirectory) return FcpxmlBundle.Result.Refused("ClearCut couldn't make room to read it")
        val file = File(dir, "bundle-${UUID.randomUUID()}.zip")
        try {
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output ->
                    FcpxmlBundle.copyBounded(input, output, FcpxmlBundle.MAX_ARCHIVE_BYTES)
                }
            } ?: return FcpxmlBundle.Result.Refused("ClearCut couldn't read it")
            if (!copied) {
                return FcpxmlBundle.Result.Refused(
                    "the archive is larger than ${FcpxmlBundle.MAX_ARCHIVE_BYTES / (1024L * 1024L)} MB"
                )
            }
            return FcpxmlBundle.readArchive(file)
        } finally {
            file.delete()
        }
    }

    /**
     * List a picked bundle folder breadth first, stopping one entry past the count limit
     * and one level past the depth limit so the listing check can refuse it. The Storage
     * Access Framework never reports links, so a folder can't smuggle one in.
     */
    private fun readBundleTree(treeUri: Uri): FcpxmlBundle.Result {
        val resolver = context.contentResolver
        val entries = ArrayList<FcpxmlBundle.Entry>()
        val documentIds = HashMap<String, String>()
        val folders = ArrayDeque<Pair<String, String>>()
        folders.addLast(DocumentsContract.getTreeDocumentId(treeUri) to "")
        while (folders.isNotEmpty() && entries.size <= FcpxmlBundle.MAX_ENTRIES) {
            val (folderId, prefix) = folders.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderId)
            resolver.query(children, BUNDLE_TREE_COLUMNS, null, null, null)?.use { cursor ->
                while (cursor.moveToNext() && entries.size <= FcpxmlBundle.MAX_ENTRIES) {
                    val id = cursor.getString(0).orEmpty()
                    val name = cursor.getString(1).orEmpty()
                    val isFolder = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                    val size = if (isFolder || cursor.isNull(3)) 0L else cursor.getLong(3)
                    val path = prefix + name + if (isFolder) "/" else ""
                    entries += FcpxmlBundle.Entry(path = path, sizeBytes = size, isDirectory = isFolder)
                    if (isFolder) {
                        if (path.count { it == '/' } <= FcpxmlBundle.MAX_DEPTH) folders.addLast(id to path)
                    } else {
                        documentIds[path] = id
                    }
                }
            } ?: return FcpxmlBundle.Result.Refused("ClearCut couldn't list the folder")
        }
        FcpxmlBundle.checkListing(entries)?.let { return FcpxmlBundle.Result.Refused(it) }
        val root = FcpxmlBundle.findRoot(documentIds.keys)
            ?: return FcpxmlBundle.Result.Refused("it has no ${FcpxmlBundle.INFO_FILE} at the top of the bundle")
        val infoUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentIds.getValue(root + FcpxmlBundle.INFO_FILE))
        val xml = resolver.openInputStream(infoUri)?.use { FcpxmlBundle.readUtf8(it, FcpxmlBundle.MAX_XML_BYTES) }
            ?: return FcpxmlBundle.Result.Refused(
                "its ${FcpxmlBundle.INFO_FILE} is missing or larger than ${FcpxmlBundle.MAX_XML_BYTES / 1_000_000L} MB"
            )
        return FcpxmlBundle.Result.Loaded(
            xml = xml,
            root = root,
            files = documentIds.keys.toSet(),
            entryUri = { path -> documentIds[path]?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it) } },
        )
    }

    private suspend fun preview(
        parsed: TimelineExchangeEngine.ExchangeResult,
        format: Format,
        mediaRelocation: Map<String, Uri>,
        probeMedia: Boolean,
    ): ImportResult {
        val relocated = refusePrivateMedia(applyRelocations(parsed, mediaRelocation))
        val relinkReports = if (probeMedia) {
            mediaRelinkProbe.probeClips(relocated.tracks).values.toList()
        } else {
            emptyList()
        }
        val probedMissing = relinkReports
            .filter { it.isMissing }
            .map { it.sourceUri }
        val unresolved = (relocated.unresolvedMediaUris + probedMissing).distinct()
        val warnings = (relocated.warnings + relinkReports
            .filter { it.state == MediaRelinkProbe.RelinkState.UNKNOWN }
            .map { "${it.sourceUri}: ${it.reason ?: "media could not be verified"}" })
            .distinct()
        val exchangeFormat = format.toExchangeFormat()
        val report = timelineExchangeValidator.validateImport(
            format = exchangeFormat,
            tracks = relocated.tracks,
            textOverlays = relocated.textOverlays,
            unresolvedMediaUris = unresolved,
            droppedEffects = relocated.droppedEffects,
            importerWarnings = warnings,
        )
        val blockedOnlyByMissingMedia = !report.canProceed && unresolved.isNotEmpty() &&
            timelineExchangeValidator.validateImport(
                format = exchangeFormat,
                tracks = relocated.tracks,
                textOverlays = relocated.textOverlays,
                unresolvedMediaUris = emptyList(),
                droppedEffects = relocated.droppedEffects,
                importerWarnings = warnings,
            ).canProceed
        return ImportResult(
            warnings = warnings,
            droppedEffects = relocated.droppedEffects,
            unresolvedMediaUris = unresolved,
            exchangeResult = relocated,
            fidelityReport = report,
            mediaRelinkReports = relinkReports,
            blockedOnlyByMissingMedia = blockedOnlyByMissingMedia,
        )
    }

    /**
     * The only commit operation: turn an accepted preview into the canonical
     * persisted document. The caller owns the actual repository transaction.
     */
    fun commit(
        targetProject: Project,
        result: ImportResult,
        playheadMs: Long = 0L,
    ): ProjectDocument? = result.toProjectDocument(targetProject, playheadMs)

    /**
     * Clears every source the file points inside ClearCut's own storage or providers, so
     * nothing probes or plays it. The source stays listed as unresolved under its original
     * text, which is what a relink keys on.
     */
    private fun refusePrivateMedia(
        result: TimelineExchangeEngine.ExchangeResult,
    ): TimelineExchangeEngine.ExchangeResult {
        val refused = linkedSetOf<String>()
        fun guard(clip: Clip): Clip {
            val inner = clip.compoundClips.map(::guard)
            val source = clip.sourceUri
            val text = source.toString()
            val blocked = text.isNotBlank() && mediaBoundary.refuses(source.scheme, source.authority, source.path)
            if (blocked) refused += text
            return clip.copy(sourceUri = if (blocked) Uri.EMPTY else source, compoundClips = inner)
        }
        val tracks = result.tracks.map { track -> track.copy(clips = track.clips.map(::guard)) }
        if (refused.isEmpty()) return result
        return result.copy(
            tracks = tracks,
            unresolvedMediaUris = (result.unresolvedMediaUris + refused).distinct(),
            warnings = result.warnings + refused.map { "$it points inside ClearCut's own storage, so it wasn't opened. Relink it to the media file." },
        )
    }

    private fun applyRelocations(
        result: TimelineExchangeEngine.ExchangeResult,
        mediaRelocation: Map<String, Uri>,
    ): TimelineExchangeEngine.ExchangeResult {
        if (mediaRelocation.isEmpty()) return result
        fun rewriteClip(clip: Clip): Clip = clip.copy(
            sourceUri = mediaRelocation[clip.sourceUri.toString()] ?: clip.sourceUri,
            compoundClips = clip.compoundClips.map(::rewriteClip),
        )
        val rewrittenTracks = result.tracks.map { track ->
            track.copy(clips = track.clips.map(::rewriteClip))
        }
        val stillUnresolved = result.unresolvedMediaUris.filterNot(mediaRelocation::containsKey)
        return result.copy(tracks = rewrittenTracks, unresolvedMediaUris = stillUnresolved)
    }

    private suspend fun readUtf8(uri: Uri, maxBytes: Long): String? = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) return@withContext null
                    output.write(buffer, 0, read)
                }
                output.toString(Charsets.UTF_8.name())
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun Format.toExchangeFormat(): TimelineExchangeFormat = when (this) {
        Format.OTIO -> TimelineExchangeFormat.OTIO
        Format.FCPXML -> TimelineExchangeFormat.FCPXML
        Format.EDL -> TimelineExchangeFormat.EDL_CMX3600
        Format.EDIT_DECISION_JSON -> TimelineExchangeFormat.EDIT_DECISION_JSON
    }

    private val Format.maxBytes: Long
        get() = when (this) {
            Format.OTIO, Format.FCPXML -> 25_000_000L
            Format.EDL -> 5_000_000L
            Format.EDIT_DECISION_JSON -> 25_000_000L
        }

    companion object {
        /** Rates offered for reading an EDL, whose file never says which one it was cut at. */
        val EDL_FRAME_RATE_CHOICES: List<TimelineTimebase> = listOf(
            TimelineTimebase.NTSC_23_976,
            TimelineTimebase(24),
            TimelineTimebase(25),
            TimelineTimebase.NTSC_29_97,
            TimelineTimebase(30),
            TimelineTimebase(50),
            TimelineTimebase.NTSC_59_94,
            TimelineTimebase(60),
        )

        private val BUNDLE_TREE_COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
    }
}
