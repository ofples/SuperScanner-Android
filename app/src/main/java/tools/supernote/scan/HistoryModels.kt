package tools.supernote.scan

/** A completed, user-removable recognized transcript in the private scan history. */
internal data class ScanHistoryEntry(
    val id: String,
    /** Null only for a legacy result whose recognition time was not recorded. */
    val createdAt: Long?,
    val text: String,
    val sourcePages: List<CapturedPage> = emptyList(),
    val sourcesIncomplete: Boolean = false,
    val title: String = "",
    val titleEdited: Boolean = false,
) {
    val displayTitle: String get() = title.ifBlank { fallbackTranscriptTitle(text) }
}

internal data class ResultDetails(
    val pages: List<CapturedPage> = emptyList(),
    val sourcesIncomplete: Boolean = false,
    val title: String = "",
    val titleEdited: Boolean = false,
)
