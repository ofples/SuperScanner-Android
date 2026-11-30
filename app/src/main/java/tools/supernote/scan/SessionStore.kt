package tools.supernote.scan

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** App-private storage for original page bytes and editable session text, bounded per scan. */
internal class SessionStore(context: Context, directoryName: String = LIVE_DIRECTORY) {
    private val root = File(context.filesDir, directoryName).apply { mkdirs() }
    private val sharedLock = storeLock(root.canonicalPath)
    private val pagesDir = File(root, "pages").apply { mkdirs() }
    private val sessionFile = File(root, "session.json")
    private val settingsFile = File(root, "settings.json")

    companion object {
        const val LIVE_DIRECTORY = "scan-session"
        const val SAMPLE_DIRECTORY = "sample-scan"
        const val MAX_PAGES = 12
        const val MAX_PAGE_BYTES = 12 * 1024 * 1024
        const val MAX_SESSION_BYTES = 48L * 1024 * 1024
        private const val MAX_PENDING_DELETE_FILES = 128
        private const val LEGACY_HISTORY_ID = "legacy-result-v1"
        private val pageFileNamePattern =
            Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\.(png|jpg)")

        private val storeLocks = ConcurrentHashMap<String, Any>()
        private fun storeLock(path: String): Any = storeLocks.computeIfAbsent(path) { Any() }
    }

    data class SavedSession(
        val pages: List<CapturedPage>,
        val host: String?,
        val resultText: String,
        val interruptedRecognition: Boolean,
        val sessionId: String,
        val storageError: String? = null,
        val history: List<ScanHistoryEntry> = emptyList(),
        val hasEverCaptured: Boolean = false,
        val activeHistoryId: String? = null,
        val resultDetails: ResultDetails = ResultDetails(),
    ) {
        val resultPages: List<CapturedPage> get() = resultDetails.pages
    }

    data class HistoryState(
        val history: List<ScanHistoryEntry>,
        val hasEverCaptured: Boolean,
        val activeHistoryId: String?,
        val resultDetails: ResultDetails? = null,
    )

    private data class PageBatch(
        val pages: List<CapturedPage> = emptyList(),
        val incomplete: Boolean = false,
    )

    fun loadSession(): SavedSession = synchronized(sharedLock) {
        val empty = SavedSession(emptyList(), null, "", false, UUID.randomUUID().toString())
        try {
            val json = readExistingSessionJsonLocked()
                ?: return@synchronized empty.withOrphanWarning(emptySet())
            val pendingPages = readPageBatchLocked(json.opt("pages"))
            val history = readHistoryStateLocked(json)
            val saved = SavedSession(
                pages = pendingPages.pages,
                host = json.optString("host").takeIf(String::isNotBlank),
                resultText = json.optString("resultText"),
                interruptedRecognition = json.optBoolean("recognitionRunning"),
                sessionId = json.optString("sessionId").ifBlank { empty.sessionId },
                storageError = if (pendingPages.incomplete)
                    "Some saved captures are unavailable. The original scan metadata has been preserved." else null,
                history = history.history,
                hasEverCaptured = history.hasEverCaptured,
                activeHistoryId = history.activeHistoryId,
                resultDetails = history.resultDetails ?: ResultDetails(),
            )
            if (saved.storageError != null) return@synchronized saved

            val known = referencedNames(json)
            val pendingDeletes = pageNames(json.optJSONArray("pendingDeleteFiles"))
                .filterNot { it in known }
            // Persist the legacy migration marker even when there is no transcript.
            if (!json.has("history")) {
                try {
                    commitSessionLocked(saved.pages, saved.host, saved.resultText, saved.sessionId,
                        saved.interruptedRecognition, history, json)
                } catch (error: Throwable) {
                    return@synchronized saved.copy(storageError =
                        "Saved scan history could not be migrated safely. Existing data was preserved. ${error.message.orEmpty()}".trim())
                }
            } else {
                finishRetirementLocked(json, pendingDeletes)
            }
            saved.withOrphanWarning(known + pendingDeletes)
        } catch (error: Throwable) {
            empty.copy(storageError =
                "Saved scan state could not be read. Captured page files were preserved. ${error.message.orEmpty()}".trim())
        }
    }

    private fun SavedSession.withOrphanWarning(accountedFiles: Set<String>): SavedSession {
        val hasUncommittedFiles = pagesDir.listFiles()?.any { it.isFile && it.name !in accountedFiles } == true
        return if (hasUncommittedFiles) copy(storageError =
            "Some saved page files were not committed to the session and have been preserved. Start a fresh scan to clear them.")
        else this
    }

    fun savePage(frame: MirrorFrame, currentPages: List<CapturedPage>): CapturedPage = synchronized(sharedLock) {
        require(currentPages.size < MAX_PAGES) { "A scan can contain up to $MAX_PAGES pages." }
        require(frame.bytes.isNotEmpty() && frame.bytes.size <= MAX_PAGE_BYTES) {
            "This image is larger than the ${MAX_PAGE_BYTES / (1024 * 1024)} MB page limit."
        }
        val used = currentPages.sumOf { File(it.path).length() }
        require(used + frame.bytes.size <= MAX_SESSION_BYTES) { "The scan has reached its storage limit." }
        val id = UUID.randomUUID().toString()
        val extension = if (frame.mimeType.equals("image/png", ignoreCase = true)) "png" else "jpg"
        val target = File(pagesDir, "$id.$extension")
        val temp = File(pagesDir, "$id.tmp")
        try {
            FileOutputStream(temp).use { stream ->
                stream.write(frame.bytes)
                stream.fd.sync()
            }
            check(temp.renameTo(target)) { "Could not save the captured page." }
        } finally {
            temp.delete()
        }
        CapturedPage(id, target.absolutePath, frame.width, frame.height, frame.receivedAt)
    }

    fun saveSession(
        pages: List<CapturedPage>, host: String?, resultText: String, sessionId: String,
        recognitionRunning: Boolean, historyState: HistoryState? = null,
        resultPages: List<CapturedPage>? = null,
    ) {
        saveSessionAndRetirePages(pages, host, resultText, sessionId, recognitionRunning,
            emptyList(), historyState, resultPages)
    }

    /** Commit the new references before retiring any originals that no longer belong to a result or scan. */
    fun saveSessionAndRetirePages(
        pages: List<CapturedPage>, host: String?, resultText: String, sessionId: String,
        recognitionRunning: Boolean, retiredPages: List<CapturedPage>,
        historyState: HistoryState? = null, resultPages: List<CapturedPage>? = null,
    ): Boolean = synchronized(sharedLock) {
        val previous = readExistingSessionJsonLocked()
        val previousHistory = readHistoryStateLocked(previous)
        val nextHistory = historyState ?: previousHistory
        val resultDetails = nextHistory.resultDetails ?: previousHistory.resultDetails ?: ResultDetails()
        val details = if (resultPages == null) resultDetails else
            resultDetails.copy(pages = resultPages, sourcesIncomplete = false)
        commitSessionLocked(pages, host, resultText, sessionId, recognitionRunning,
            nextHistory.copy(resultDetails = details), previous, resultPages != null,
            retiredPages.map(::pageFileName))
    }

    private fun commitSessionLocked(
        pages: List<CapturedPage>, host: String?, resultText: String, sessionId: String,
        recognitionRunning: Boolean, historyState: HistoryState, previous: JSONObject?,
        replaceResultSources: Boolean = false, additionalRetirements: List<String> = emptyList(),
        recovering: Boolean = false,
    ): Boolean {
        val details = historyState.resultDetails ?: ResultDetails()
        val previousHistory = previous?.optJSONArray("history").let { rows ->
            (0 until (rows?.length() ?: 0)).mapNotNull { rows?.optJSONObject(it) }
                .associateBy { it.optString("id") }
        }
        val ids = mutableSetOf<String>()
        val history = JSONArray()
        for (entry in historyState.history) {
            require(entry.id.isNotBlank() && ids.add(entry.id)) { "Saved scan history contains an invalid entry ID." }
            require(entry.createdAt == null || entry.createdAt >= 0L) { "Saved scan history contains an invalid timestamp." }
            history.put(JSONObject().put("id", entry.id).put("createdAt", entry.createdAt ?: JSONObject.NULL)
                .put("text", entry.text).put("title", entry.title).put("titleEdited", entry.titleEdited)
                .put("sourcePages", encodeSourceBatchLocked(entry.sourcePages, entry.sourcesIncomplete,
                    previousHistory[entry.id]?.opt("sourcePages"))))
        }
        val activeId = historyState.activeHistoryId?.takeIf { it in ids }
        val previousEverCaptured = previous?.optBoolean("hasEverCaptured") == true ||
            (previous?.optJSONArray("pages")?.length() ?: 0) > 0 ||
            previous?.optString("resultText")?.isNotBlank() == true || previousHistory.isNotEmpty()
        val resultBatch = if (replaceResultSources) encodePageBatchLocked(details.pages) else
            encodeSourceBatchLocked(details.pages, details.sourcesIncomplete, previous?.opt("resultPages"))
        val json = JSONObject().put("version", 3).put("host", host.orEmpty()).put("resultText", resultText)
            .put("sessionId", sessionId).put("recognitionRunning", recognitionRunning)
            .put("pages", encodePageBatchLocked(pages)).put("history", history)
            .put("resultPages", resultBatch).put("resultTitle", details.title).put("resultTitleEdited", details.titleEdited)
            .put("activeHistoryId", activeId.orEmpty())
            .put("hasEverCaptured", historyState.hasEverCaptured || previousEverCaptured ||
                pages.isNotEmpty() || resultText.isNotBlank())
        val currentFiles = referencedNames(json)
        val retired = (
            pageNames(previous?.optJSONArray("pendingDeleteFiles")) + referencedNames(previous) + additionalRetirements
        ).filterNot { it in currentFiles }
        require(recovering || retired.size <= MAX_PENDING_DELETE_FILES) {
            "Too many saved pages are waiting for cleanup."
        }
        val queued = retired.take(MAX_PENDING_DELETE_FILES)
        json.put("pendingDeleteFiles", JSONArray(queued))
        atomicText(sessionFile, json.toString())
        return finishRetirementLocked(json, queued)
    }

    /** Keep damaged source metadata intact while still letting its transcript be edited or opened. */
    private fun encodeSourceBatchLocked(pages: List<CapturedPage>, incomplete: Boolean, previous: Any?): Any {
        if (previous is JSONArray && previous.length() == pages.size && pages.indices.all { i ->
                val item = previous.optJSONObject(i)
                val page = pages[i]
                item != null && item.optString("id") == page.id && item.optString("file") == File(page.path).name &&
                    item.optInt("width") == page.width && item.optInt("height") == page.height &&
                    item.optLong("capturedAt") == page.capturedAt
            }) return previous
        if (previous != null && incomplete && readPageBatchLocked(previous).pages == pages) return previous
        return encodePageBatchLocked(pages)
    }

    private fun encodePageBatchLocked(pages: List<CapturedPage>): JSONArray {
        require(pages.size <= MAX_PAGES) { "A scan can contain up to $MAX_PAGES pages." }
        require(pages.map(CapturedPage::id).toSet().size == pages.size) { "Saved captures contain duplicate IDs." }
        val result = JSONArray()
        var used = 0L
        for (page in pages) {
            val file = File(page.path)
            val name = pageFileName(page)
            val bytes = file.length()
            check(file.isFile && bytes in 1L..MAX_PAGE_BYTES.toLong()) {
                "A saved capture is unavailable. The previous scan state was preserved."
            }
            used += bytes
            require(used <= MAX_SESSION_BYTES) { "The scan has reached its storage limit." }
            result.put(JSONObject().put("id", page.id).put("file", name)
                .put("width", page.width).put("height", page.height).put("capturedAt", page.capturedAt))
        }
        return result
    }

    private fun readPageBatchLocked(raw: Any?): PageBatch {
        if (raw == null) return PageBatch()
        val array = raw as? JSONArray ?: return PageBatch(incomplete = true)
        val pages = mutableListOf<CapturedPage>()
        val usedIds = mutableSetOf<String>()
        val usedNames = mutableSetOf<String>()
        var incomplete = array.length() > MAX_PAGES
        var totalBytes = 0L
        for (i in 0 until minOf(array.length(), MAX_PAGES)) {
            val item = array.optJSONObject(i)
            val id = item?.optString("id")?.takeIf(String::isNotBlank)
            val name = item?.optString("file")?.takeIf(::isSafePageFileName)
            val file = name?.let { safePageFile(it) }
            val bytes = file?.length() ?: 0L
            if (item == null || id == null || name == null || file == null || !file.isFile ||
                id in usedIds || name in usedNames ||
                bytes !in 1L..MAX_PAGE_BYTES.toLong() || totalBytes + bytes > MAX_SESSION_BYTES) {
                incomplete = true
                continue
            }
            usedIds.add(id)
            usedNames.add(name)
            totalBytes += bytes
            pages.add(CapturedPage(id, file.absolutePath, item.optInt("width"),
                item.optInt("height"), item.optLong("capturedAt")))
        }
        return PageBatch(pages, incomplete)
    }

    private fun readHistoryStateLocked(json: JSONObject?): HistoryState {
        if (json == null) return HistoryState(emptyList(), false, null)
        val text = json.optString("resultText")
        val resultBatch = readPageBatchLocked(json.opt("resultPages"))
        val result = ResultDetails(resultBatch.pages, resultBatch.incomplete, json.optString("resultTitle"),
            json.optBoolean("resultTitleEdited"))
        val rows = json.optJSONArray("history")
        val history = if (json.has("history")) readHistoryLocked(rows)
            else if (text.isNotBlank()) listOf(ScanHistoryEntry(LEGACY_HISTORY_ID, null, text))
            else emptyList()
        val activeId = if (json.has("history")) json.optString("activeHistoryId").takeIf { id ->
            history.any { it.id == id }
        } else LEGACY_HISTORY_ID.takeIf { text.isNotBlank() }
        val hasEverCaptured = json.optBoolean("hasEverCaptured") || history.isNotEmpty() ||
            (json.optJSONArray("pages")?.length() ?: 0) > 0 || text.isNotBlank() || result.pages.isNotEmpty()
        return HistoryState(history, hasEverCaptured, activeId, result)
    }

    private fun readHistoryLocked(array: JSONArray?): List<ScanHistoryEntry> {
        require(array != null) { "Saved scan history is incomplete." }
        val ids = mutableSetOf<String>()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: error("Saved scan history has an invalid entry.")
                val id = item.strictString("id").takeIf(String::isNotBlank)
                    ?: error("Saved scan history has an invalid entry ID.")
                val rawTimestamp = item.opt("createdAt")
                val timestamp = when {
                    rawTimestamp == null || rawTimestamp === JSONObject.NULL -> null
                    rawTimestamp is Number -> rawTimestamp.toString().toLongOrNull()
                        ?.takeIf { it >= 0L } ?: error("Saved scan history has an invalid timestamp.")
                    else -> error("Saved scan history has an invalid timestamp.")
                }
                require(ids.add(id)) { "Saved scan history contains duplicate entries." }
                val sources = readPageBatchLocked(item.opt("sourcePages"))
                add(ScanHistoryEntry(id, timestamp, item.strictString("text"), sources.pages, sources.incomplete,
                    item.optString("title"), item.optBoolean("titleEdited")))
            }
        }
    }

    private fun JSONObject.strictString(key: String): String =
        opt(key) as? String ?: error("Saved scan history has an invalid $key field.")

    private fun readExistingSessionJsonLocked(): JSONObject? {
        if (!sessionFile.exists() && !File(sessionFile.path + ".bak").exists()) return null
        return JSONObject(AtomicFile(sessionFile).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
    }

    private fun referencedNames(json: JSONObject?): Set<String> = buildSet {
        fun addBatch(array: JSONArray?) {
            if (array == null) return
            for (index in 0 until array.length()) {
                val name = array.optJSONObject(index)?.optString("file") ?: continue
                if (isSafePageFileName(name)) add(name)
            }
        }
        addBatch(json?.optJSONArray("pages"))
        addBatch(json?.optJSONArray("resultPages"))
        val history = json?.optJSONArray("history")
        for (index in 0 until (history?.length() ?: 0)) {
            addBatch(history?.optJSONObject(index)?.optJSONArray("sourcePages"))
        }
    }

    private fun pageNames(array: JSONArray?): Set<String> = buildSet {
        for (index in 0 until (array?.length() ?: 0)) {
            val name = array?.optString(index).orEmpty()
            if (isSafePageFileName(name)) add(name)
            if (size == MAX_PENDING_DELETE_FILES) break
        }
    }

    private fun pageFileName(page: CapturedPage): String {
        val file = File(page.path)
        require(file.canonicalFile.parentFile == pagesDir.canonicalFile && isSafePageFileName(file.name)) {
            "A saved page is outside the app's saved-page directory."
        }
        return file.name
    }

    private fun isSafePageFileName(name: String): Boolean = pageFileNamePattern.matches(name)

    private fun safePageFile(name: String): File? = runCatching {
        val file = File(pagesDir, name).canonicalFile
        file.takeIf { it.parentFile == pagesDir.canonicalFile && it.name == name }
    }.getOrNull()

    private fun finishRetirementLocked(json: JSONObject, names: List<String>): Boolean {
        val remaining = names.filter { name ->
            val file = safePageFile(name)
            file == null || !runCatching { !file.exists() || file.delete() }.getOrDefault(false)
        }
        if (remaining != names) runCatching {
            json.put("pendingDeleteFiles", JSONArray(remaining))
            atomicText(sessionFile, json.toString())
        }
        return remaining.isNotEmpty()
    }

    fun loadSettings(): ScanSettings = synchronized(sharedLock) {
        runCatching {
            if (!settingsFile.exists() && !File(settingsFile.path + ".bak").exists()) return@synchronized ScanSettings()
            val json = JSONObject(AtomicFile(settingsFile).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
            ScanSettings(provider = json.optString("provider", "api"),
                model = json.optString("model", "gpt-6.1-sol"),
                manualIp = json.optString("manualIp"), glossary = json.optString("glossary"),
                instructions = json.optString("instructions"),
                prompt = (json.opt("prompt") as? String)?.takeIf(String::isNotBlank) ?: DEFAULT_RECOGNITION_PROMPT)
        }.getOrDefault(ScanSettings())
    }

    fun saveSettings(settings: ScanSettings) {
        synchronized(sharedLock) {
            // Credentials are deliberately never part of this file.
            val json = JSONObject().put("provider", settings.provider).put("model", settings.model)
                .put("manualIp", settings.manualIp).put("glossary", settings.glossary)
                .put("instructions", settings.instructions)
                .put("prompt", settings.prompt.takeIf { it.isNotBlank() } ?: DEFAULT_RECOGNITION_PROMPT)
            atomicText(settingsFile, json.toString())
        }
    }

    /** Remove abandoned captures without touching originals referenced by another result. */
    fun deletePages(pages: List<CapturedPage>) {
        synchronized(sharedLock) {
            val referenced = referencedNames(readExistingSessionJsonLocked())
            for (page in pages) {
                val name = pageFileName(page)
                if (name !in referenced) safePageFile(name)?.delete()
            }
        }
    }

    fun clearSavedPages() {
        synchronized(sharedLock) {
            val referenced = referencedNames(readExistingSessionJsonLocked())
            pagesDir.listFiles()?.filter { it.isFile && it.name !in referenced }?.forEach(File::delete)
        }
    }

    /** Commit a fresh session before deleting damaged or orphaned captures. Readable history remains intact. */
    fun resetSavedSession(host: String?, sessionId: String): Boolean = synchronized(sharedLock) {
        var previous: JSONObject? = null
        val history = try {
            val json = readExistingSessionJsonLocked()
            readHistoryStateLocked(json).also { previous = json }
        } catch (_: Throwable) {
            archiveUnreadableSessionLocked()
            HistoryState(emptyList(), hasEverCaptured = true, activeHistoryId = null)
        }
        val pagesPath = pagesDir.canonicalFile
        val files = pagesDir.listFiles().orEmpty().filter { it.isFile && it.canonicalFile.parentFile == pagesPath }
        val cleanupPending = commitSessionLocked(emptyList(), host, "", sessionId, false,
            history.copy(activeHistoryId = null, resultDetails = ResultDetails()), previous,
            replaceResultSources = true, additionalRetirements = files.map(File::getName).filter(::isSafePageFileName),
            recovering = true)
        val retained = referencedNames(readExistingSessionJsonLocked())
        var remaining = cleanupPending
        // Recovery also removes uncommitted files that cannot fit in the bounded retirement journal.
        for (file in files) {
            if (file.name !in retained && !runCatching { !file.exists() || file.delete() }.getOrDefault(false))
                remaining = true
        }
        remaining
    }

    /** Preserve unreadable metadata before an explicit damaged-session reset replaces it. */
    private fun archiveUnreadableSessionLocked() {
        val original = AtomicFile(sessionFile).openRead().use { it.readBytes() }
        val archive = File(root, "session-recovery-${UUID.randomUUID()}.bin")
        check(archive.createNewFile()) { "Could not reserve a private recovery archive." }
        try {
            FileOutputStream(archive, false).use { output ->
                output.write(original)
                output.fd.sync()
            }
            check(archive.readBytes().contentEquals(original)) { "The private recovery archive could not be verified." }
        } catch (error: Throwable) {
            archive.delete()
            throw error
        }
    }

    private fun atomicText(target: File, content: String) {
        val atomic = AtomicFile(target)
        var stream: FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(content.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
            stream = null
            val persisted = atomic.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            check(persisted == content) { "Could not verify the saved session data." }
        } catch (error: Throwable) {
            stream?.let { runCatching { atomic.failWrite(it) } }
            throw error
        }
    }
}
