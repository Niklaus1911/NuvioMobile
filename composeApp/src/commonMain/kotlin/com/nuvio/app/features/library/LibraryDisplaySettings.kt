package com.nuvio.app.features.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class LibraryLayoutMode {
    HORIZONTAL,
    VERTICAL,
}

enum class LibrarySortOption {
    DEFAULT,
    ADDED_DESC,
    ADDED_ASC,
    RELEASED_DESC,
    RELEASED_ASC,
    TITLE_ASC,
    TITLE_DESC,
}

enum class LibraryWatchedFilter {
    ALL,
    WATCHED,
    UNWATCHED,
}

data class LibraryDisplaySettingsUiState(
    val layoutMode: LibraryLayoutMode = LibraryLayoutMode.HORIZONTAL,
    val sortOption: LibrarySortOption = LibrarySortOption.DEFAULT,
    val selectedSectionKey: String? = null,
    val selectedType: String? = null,
)

object LibraryDisplaySettingsRepository {
    private val _uiState = MutableStateFlow(LibraryDisplaySettingsUiState())
    val uiState: StateFlow<LibraryDisplaySettingsUiState> = _uiState.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
    }

    fun onProfileChanged() {
        loadFromDisk()
    }

    fun clearLocalState() {
        hasLoaded = false
        _uiState.value = LibraryDisplaySettingsUiState()
    }

    fun setLayoutMode(layoutMode: LibraryLayoutMode) {
        ensureLoaded()
        if (_uiState.value.layoutMode == layoutMode) return
        _uiState.value = _uiState.value.copy(layoutMode = layoutMode)
        persist()
    }

    fun setSortOption(sortOption: LibrarySortOption) {
        ensureLoaded()
        if (_uiState.value.sortOption == sortOption) return
        _uiState.value = _uiState.value.copy(sortOption = sortOption)
        persist()
    }

    fun setSelectedSection(sectionKey: String) {
        ensureLoaded()
        val current = _uiState.value
        if (current.selectedSectionKey == sectionKey && current.selectedType == null) return
        _uiState.value = current.copy(selectedSectionKey = sectionKey, selectedType = null)
        persist()
    }

    fun setSelectedType(type: String?) {
        ensureLoaded()
        if (_uiState.value.selectedType == type) return
        _uiState.value = _uiState.value.copy(selectedType = type)
        persist()
    }

    private fun loadFromDisk() {
        hasLoaded = true
        _uiState.value = decodeLibraryDisplaySettings(LibraryDisplaySettingsStorage.loadPayload())
    }

    private fun persist() {
        LibraryDisplaySettingsStorage.savePayload(encodeLibraryDisplaySettings(_uiState.value))
    }
}

internal data class LibraryVerticalEntry(
    val item: LibraryItem,
    val section: LibrarySection,
) {
    val type = (item.mediaCategory ?: item.type).normalizedLibraryType()
    val year = libraryReleaseYear(item)
}

internal data class LibraryFilterOption(
    val key: String,
    val count: Int,
)

internal data class LibraryVerticalProjection(
    val availableSections: List<LibrarySection>,
    val selectedSectionKey: String?,
    val availableTypes: List<String>,
    val selectedType: String?,
    val entries: List<LibraryVerticalEntry>,
    val typeCounts: Map<String, Int> = emptyMap(),
    val allTypesCount: Int = 0,
    val availableGenres: List<LibraryFilterOption> = emptyList(),
    val selectedGenre: String? = null,
    val availableYears: List<LibraryFilterOption> = emptyList(),
    val selectedYear: String? = null,
)

private val ReleaseSortOptions = setOf(LibrarySortOption.RELEASED_DESC, LibrarySortOption.RELEASED_ASC)
private val ProviderSortOptions = ReleaseSortOptions + setOf(LibrarySortOption.ADDED_DESC, LibrarySortOption.ADDED_ASC)

internal fun availableLibrarySortOptions(sourceMode: LibrarySourceMode): List<LibrarySortOption> =
    when {
        sourceMode == LibrarySourceMode.MDBLIST -> LibrarySortOption.entries
        sourceMode.isRemoteTrackingSource -> LibrarySortOption.entries.filterNot { it in ReleaseSortOptions }
        else -> LibrarySortOption.entries.filterNot { it == LibrarySortOption.DEFAULT || it in ReleaseSortOptions }
    }

// The sort option is shared by all sources, so one a source does not offer falls back to its default.
internal fun effectiveLibrarySortOption(
    selected: LibrarySortOption,
    sourceMode: LibrarySourceMode,
): LibrarySortOption =
    when {
        selected in availableLibrarySortOptions(sourceMode) -> selected
        sourceMode.isRemoteTrackingSource -> LibrarySortOption.DEFAULT
        else -> LibrarySortOption.ADDED_DESC
    }

internal fun sortLibraryItems(
    items: List<LibraryItem>,
    selected: LibrarySortOption,
    sourceMode: LibrarySourceMode,
    listKey: String? = null,
    providerOrder: Map<String, Int>? = null,
): List<LibraryItem> =
    items.sortedForLibrary(
        sort = effectiveLibrarySortOption(selected, sourceMode),
        listKey = listKey,
        providerOrder = providerOrder,
        item = { it },
        year = ::libraryReleaseYear,
    )

private class KeyedEntry<T>(val entry: T, val title: String, val year: Int? = null)

// Sort items and vertical entries directly, computing expensive keys only for the chosen order.
private fun <T> List<T>.sortedForLibrary(
    sort: LibrarySortOption,
    listKey: String?,
    providerOrder: Map<String, Int>?,
    item: (T) -> LibraryItem,
    year: (T) -> Int?,
): List<T> {
    if (size < 2) return this
    if (providerOrder != null && sort in ProviderSortOptions) {
        val ranked = mapTo(ArrayList(size)) { it to (providerOrder[libraryDisplayItemKey(item(it))] ?: Int.MAX_VALUE) }
        ranked.sortWith(compareBy<Pair<T, Int>> { it.second }.thenBy { item(it.first).id })
        return ranked.map { it.first }
    }
    return when (sort) {
        LibrarySortOption.TITLE_ASC, LibrarySortOption.TITLE_DESC -> {
            val byTitle = if (sort == LibrarySortOption.TITLE_ASC) {
                compareBy<KeyedEntry<T>> { it.title }
            } else {
                compareByDescending<KeyedEntry<T>> { it.title }
            }
            val keyed = mapTo(ArrayList(size)) { KeyedEntry(it, libraryTitleSortKey(item(it))) }
            keyed.sortWith(byTitle.thenBy { item(it.entry).id })
            keyed.map { it.entry }
        }
        LibrarySortOption.RELEASED_ASC, LibrarySortOption.RELEASED_DESC -> {
            val byYear = if (sort == LibrarySortOption.RELEASED_ASC) {
                compareBy<KeyedEntry<T>, Int?>(nullsLast()) { it.year }
            } else {
                compareByDescending<KeyedEntry<T>> { it.year }
            }
            val keyed = mapTo(ArrayList(size)) { KeyedEntry(it, libraryTitleTieBreakKey(item(it)), year(it)) }
            keyed.sortWith(byYear.thenBy { it.title }.thenBy { item(it.entry).id })
            keyed.map { it.entry }
        }
        LibrarySortOption.DEFAULT, LibrarySortOption.ADDED_ASC, LibrarySortOption.ADDED_DESC -> {
            val byDate = when (sort) {
                LibrarySortOption.DEFAULT -> compareBy<T> {
                    val value = item(it)
                    value.listRanks[listKey] ?: value.traktRank ?: Int.MAX_VALUE
                }.thenByDescending { item(it).savedAtEpochMs }
                LibrarySortOption.ADDED_ASC -> compareBy<T> { item(it).savedAtEpochMs }
                else -> compareByDescending<T> { item(it).savedAtEpochMs }
            }
            sortedWith(byDate.thenBy { libraryTitleTieBreakKey(item(it)) }.thenBy { item(it).id })
        }
    }
}

internal fun sortLibrarySections(
    sections: List<LibrarySection>,
    selected: LibrarySortOption,
    sourceMode: LibrarySourceMode,
    providerOrders: Map<String, Map<String, Int>> = emptyMap(),
): List<LibrarySection> =
    sections.map { section ->
        section.copy(items = sortLibraryItems(section.items, selected, sourceMode, section.type, providerOrders[section.type]))
    }

internal fun buildLibraryVerticalProjection(
    sections: List<LibrarySection>,
    sourceMode: LibrarySourceMode,
    selectedSectionKey: String?,
    selectedType: String?,
    sortOption: LibrarySortOption,
    providerOrders: Map<String, Map<String, Int>> = emptyMap(),
    selectedGenre: String? = null,
    selectedYear: String? = null,
    watchedFilter: LibraryWatchedFilter = LibraryWatchedFilter.ALL,
    isWatched: (LibraryItem) -> Boolean = { false },
): LibraryVerticalProjection {
    val availableSections = if (sourceMode.isRemoteTrackingSource) {
        sections
    } else {
        listOf(LibrarySection(LOCAL_LIBRARY_ALL_KEY, "All", sections.flatMap(LibrarySection::items))) + sections
    }
    val selectedSection = if (sourceMode.isRemoteTrackingSource) {
        sections.firstOrNull { it.type == selectedSectionKey } ?: sections.firstOrNull()
    } else {
        sections.firstOrNull { it.type == selectedSectionKey }
    }
    val entries = linkedMapOf<String, LibraryVerticalEntry>()
    val types = mutableSetOf<String>()
    for (section in selectedSection?.let { listOf(it) } ?: sections) {
        for (item in section.items) {
            entries.getOrPut(libraryDisplayItemKey(item)) {
                val entry = LibraryVerticalEntry(item, section)
                if (entry.type.isNotBlank()) types.add(entry.type)
                entry
            }
        }
    }
    val availableTypes = types.sortedWith(
        compareBy<String> { type -> LibraryTypeOrder.indexOf(type).takeIf { it >= 0 } ?: LibraryTypeOrder.size }
            .thenBy { it },
    )
    val effectiveType = selectedType?.normalizedLibraryType()?.takeIf { it in types }
    fun LibraryVerticalEntry.matchesType() = effectiveType == null || type == effectiveType
    val effectiveGenre = selectedGenre?.takeIf { genre ->
        entries.values.any { it.matchesType() && it.item.hasLibraryGenre(genre) }
    }
    val effectiveYear = selectedYear?.takeIf { year ->
        entries.values.any { it.matchesType() && it.year?.toString() == year }
    }

    val genreCounts = mutableMapOf<String, Int>()
    val yearCounts = mutableMapOf<String, Int>()
    val typeCounts = mutableMapOf<String, Int>()
    var allTypesCount = 0
    val filtered = ArrayList<LibraryVerticalEntry>(entries.size)
    // Each count ignores its own filter. Watched status only affects the displayed items.
    for (entry in entries.values) {
        val typeMatches = entry.matchesType()
        val genreMatches = effectiveGenre == null || entry.item.hasLibraryGenre(effectiveGenre)
        val year = entry.year?.toString()
        val yearMatches = effectiveYear == null || year == effectiveYear
        if (genreMatches && yearMatches) {
            typeCounts[entry.type] = (typeCounts[entry.type] ?: 0) + 1
            allTypesCount++
        }
        if (!typeMatches) continue
        if (yearMatches) {
            for (raw in entry.item.genres) {
                val genre = raw.trim()
                if (genre.isNotEmpty()) genreCounts[genre] = (genreCounts[genre] ?: 0) + 1
            }
        }
        if (genreMatches && year != null) yearCounts[year] = (yearCounts[year] ?: 0) + 1
        if (!genreMatches || !yearMatches) continue
        val visible = when (watchedFilter) {
            LibraryWatchedFilter.ALL -> true
            LibraryWatchedFilter.WATCHED -> isWatched(entry.item)
            LibraryWatchedFilter.UNWATCHED -> !isWatched(entry.item)
        }
        if (visible) filtered.add(entry)
    }
    val sortedEntries = filtered.sortedForLibrary(
        sort = effectiveLibrarySortOption(sortOption, sourceMode),
        listKey = selectedSection?.type,
        providerOrder = providerOrders[selectedSection?.type],
        item = LibraryVerticalEntry::item,
        year = LibraryVerticalEntry::year,
    )
    val genreOptions = genreCounts.entries.sortedBy { it.key.lowercase() }
        .map { (genre, count) -> LibraryFilterOption(key = genre, count = count) }
    val yearOptions = yearCounts.entries.sortedByDescending { it.key }
        .map { (year, count) -> LibraryFilterOption(key = year, count = count) }

    return LibraryVerticalProjection(
        availableSections = availableSections,
        selectedSectionKey = selectedSection?.type ?: LOCAL_LIBRARY_ALL_KEY.takeUnless { sourceMode.isRemoteTrackingSource },
        availableTypes = availableTypes,
        selectedType = effectiveType,
        entries = sortedEntries,
        typeCounts = typeCounts,
        allTypesCount = allTypesCount,
        availableGenres = genreOptions,
        selectedGenre = effectiveGenre,
        availableYears = yearOptions,
        selectedYear = effectiveYear,
    )
}

private val LibraryTypeOrder = listOf("movie", "series", "tv", "show", "anime")

private fun LibraryItem.hasLibraryGenre(genre: String): Boolean =
    genres.any { it.trim().equals(genre, ignoreCase = true) }

internal fun encodeLibraryDisplaySettings(state: LibraryDisplaySettingsUiState): String =
    LibraryDisplaySettingsJson.encodeToString(
        StoredLibraryDisplaySettings(
            layoutMode = state.layoutMode.name,
            sortOption = state.sortOption.name,
            selectedSectionKey = state.selectedSectionKey,
            selectedType = state.selectedType,
        ),
    )

internal fun decodeLibraryDisplaySettings(payload: String?): LibraryDisplaySettingsUiState {
    val stored = payload
        ?.takeIf { it.isNotBlank() }
        ?.let { value ->
            runCatching {
                LibraryDisplaySettingsJson.decodeFromString<StoredLibraryDisplaySettings>(value)
            }.getOrNull()
        }
    return LibraryDisplaySettingsUiState(
        layoutMode = stored?.layoutMode
            ?.let { value -> LibraryLayoutMode.entries.firstOrNull { it.name == value } }
            ?: LibraryLayoutMode.HORIZONTAL,
        sortOption = stored?.sortOption
            ?.let { value -> LibrarySortOption.entries.firstOrNull { it.name == value } }
            ?: LibrarySortOption.DEFAULT,
        selectedSectionKey = stored?.selectedSectionKey,
        selectedType = stored?.selectedType,
    )
}

private val LibraryDisplaySettingsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private val LeadingLibraryTitleArticle = Regex("^(the|an|a)\\s+", RegexOption.IGNORE_CASE)

private fun libraryTitleSortKey(item: LibraryItem): String =
    libraryTitleTieBreakKey(item)
        .trim()
        .replace(LeadingLibraryTitleArticle, "")

private val LibraryReleaseYear = Regex("""\d{4}""")

private fun libraryReleaseYear(item: LibraryItem): Int? =
    item.releaseInfo?.let { info ->
        if (info.length == 4 && info.all { it in '0'..'9' }) info.toInt()
        else LibraryReleaseYear.find(info)?.value?.toIntOrNull()
    }

private fun libraryTitleTieBreakKey(item: LibraryItem): String =
    item.name
        .ifBlank { item.id }
        .lowercase()

internal fun libraryDisplayItemKey(item: LibraryItem): String =
    "${item.type.normalizedLibraryType()}:${item.id.trim()}"

private fun String.normalizedLibraryType(): String = trim().lowercase()

internal val LibrarySourceMode.isRemoteTrackingSource: Boolean
    get() = this != LibrarySourceMode.LOCAL

@Serializable
private data class StoredLibraryDisplaySettings(
    @SerialName("layout_mode") val layoutMode: String = LibraryLayoutMode.HORIZONTAL.name,
    @SerialName("sort_option") val sortOption: String = LibrarySortOption.DEFAULT.name,
    @SerialName("selected_section_key") val selectedSectionKey: String? = null,
    @SerialName("selected_type") val selectedType: String? = null,
)
