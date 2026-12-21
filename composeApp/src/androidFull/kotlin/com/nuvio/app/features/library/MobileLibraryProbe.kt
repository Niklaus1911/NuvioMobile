package com.nuvio.app.features.library

import kotlin.random.Random
import kotlin.system.measureNanoTime

// Android-only comparison against 9bfdc264. Included only in the verification build.
object MobileLibraryProbe {
    fun run(): String {
        val rng = Random(5300)
        val items = List(1000) { i ->
            LibraryItem(
                id = "tt$i",
                type = if (i % 3 == 0) "series" else "movie",
                name = when (i % 6) {
                    0 -> "The Story ${i%177}"
                    1 -> "A Story ${i%177}"
                    2 -> "An Episode ${i%93}"
                    3 -> " Épisode ${i%78}"
                    4 -> "Zulu $i"
                    else -> if (i % 5 == 0) "  " else "Alpha $i"
                },
                releaseInfo = when (i % 7) {
                    0 -> null
                    1 -> "TBA"
                    2 -> "${1920 + (i % 100)}-2019"
                    3 -> "Released ${1920 + (i % 100)}"
                    else -> (1920 + i % 100).toString()
                },
                genres = if (i % 4 == 0) listOf(" Action ", "Action", "Drama") else listOf("Comedy", "Drama"),
                mediaCategory = if (i % 12 == 0) " Anime " else null,
                savedAtEpochMs = (i % 321).toLong(),
                traktRank = if (i % 3 == 0) i % 10 else null,
                listRanks = if (i % 4 == 0) mapOf("test" to i % 44) else emptyMap(),
            )
        }.shuffled(rng)
        val sections = listOf(LibrarySection("test", "All", items))
        var verified = 0
        val report = StringBuilder()
        val watched: (LibraryItem) -> Boolean = { it.id.last() in "02468" }
        fun evaluate(sort: LibrarySortOption, genre: String? = null, type: String? = null, samples: Int = 12) {
            fun baseline() = Previous.buildLibraryVerticalProjection(sections, LibrarySourceMode.MDBLIST,
                "test", type, sort, selectedGenre = genre)
            fun current() = buildLibraryVerticalProjection(sections, LibrarySourceMode.MDBLIST,
                "test", type, sort, selectedGenre = genre)
            val oldTimes = mutableListOf<Long>()
            val newTimes = mutableListOf<Long>()
            repeat(samples + 4) { i ->
                lateinit var old: Previous.LibraryVerticalProjection
                lateinit var new: LibraryVerticalProjection
                fun oldTime() = measureNanoTime { old = baseline() }
                fun newTime() = measureNanoTime { new = current() }
                val oldNs: Long
                val newNs: Long
                if (i % 2 == 0) {
                    oldNs = oldTime()
                    newNs = newTime()
                } else {
                    newNs = newTime()
                    oldNs = oldTime()
                }
                checkSame(old, new)
                verified++
                if (i >= 4) {
                    oldTimes.add(oldNs)
                    newTimes.add(newNs)
                }
            }
            fun median(values: List<Long>): Double {
                val sorted = values.sorted()
                return (sorted[5] + sorted[6]) / 2_000_000.0
            }
            report.append("sort=$sort genre=$genre type=$type oldMs=${median(oldTimes)} newMs=${median(newTimes)}; ")
        }
        evaluate(LibrarySortOption.TITLE_ASC)
        evaluate(LibrarySortOption.RELEASED_DESC)
        evaluate(LibrarySortOption.ADDED_DESC)
        evaluate(LibrarySortOption.TITLE_ASC, "action", "movie")
        val small = items.take(52) + items.first().copy(name = "duplicate") + items.last().copy(id = "  ${items.first().id} ", type = items.first().type)
        val choices = listOf(LibrarySection("test", "Test", small), LibrarySection("other", "Other", items.drop(50).take(7)))
        repeat(128) {
            val source = LibrarySourceMode.entries.random(rng)
            val sort = LibrarySortOption.entries.random(rng)
            val type = listOf(null,"series","random"," Anime ","movie").random(rng)
            val genre = listOf(null,"Action","drama","unknown").random(rng)
            val year = listOf(null,"TBA","1994","2012","2098").random(rng)
            val key = listOf(null, "test", "other", "missing").random(rng)
            val filter = LibraryWatchedFilter.entries.random(rng)
            val ranks = if (rng.nextBoolean()) mapOf("test" to small.take(16).mapIndexed { idx, v -> libraryDisplayItemKey(v) to idx }.toMap()) else emptyMap()
            val old = Previous.buildLibraryVerticalProjection(choices, source, key, type, sort, ranks, genre, year, filter, watched)
            val new = buildLibraryVerticalProjection(choices, source, key, type, sort, ranks, genre, year, filter, watched)
            checkSame(old, new)
            check(Previous.sortLibrarySections(choices, sort, source, ranks) == sortLibrarySections(choices, sort, source, ranks))
            verified += 2
        }
        return "matches=$verified $report"
    }
    private fun checkSame(old: Previous.LibraryVerticalProjection, new: LibraryVerticalProjection) {
        check(old.availableSections == new.availableSections && old.selectedSectionKey == new.selectedSectionKey)
        check(old.availableTypes == new.availableTypes && old.selectedType == new.selectedType)
        check(old.availableGenres == new.availableGenres && old.selectedGenre == new.selectedGenre)
        check(old.availableYears == new.availableYears && old.selectedYear == new.selectedYear)
        check(old.typeCounts == new.typeCounts && old.allTypesCount == new.allTypesCount)
        check(old.entries.size == new.entries.size)
        old.entries.forEachIndexed { index, entry ->
            check(entry.item === new.entries[index].item && entry.section === new.entries[index].section)
        }
    }
}

private object Previous {
internal data class LibraryVerticalEntry(
    val item: LibraryItem,
    val section: LibrarySection,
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
    when (effectiveLibrarySortOption(selected, sourceMode)) {
        LibrarySortOption.DEFAULT -> items.sortedWith(
            compareBy<LibraryItem> { it.listRanks[listKey] ?: it.traktRank ?: Int.MAX_VALUE }
                .thenByDescending { it.savedAtEpochMs }
                .thenBy { libraryTitleTieBreakKey(it) }
                .thenBy { it.id },
        )
        LibrarySortOption.ADDED_DESC -> items.sortedWith(
            providerOrder?.let(::libraryProviderOrderComparator) ?: compareByDescending<LibraryItem> { it.savedAtEpochMs }
                .thenBy { libraryTitleTieBreakKey(it) }
                .thenBy { it.id },
        )
        LibrarySortOption.ADDED_ASC -> items.sortedWith(
            providerOrder?.let(::libraryProviderOrderComparator) ?: compareBy<LibraryItem> { it.savedAtEpochMs }
                .thenBy { libraryTitleTieBreakKey(it) }
                .thenBy { it.id },
        )
        LibrarySortOption.RELEASED_DESC -> items.sortedWith(
            providerOrder?.let(::libraryProviderOrderComparator) ?: compareByDescending<LibraryItem> { libraryReleaseYear(it) }
                .thenBy { libraryTitleTieBreakKey(it) }
                .thenBy { it.id },
        )
        LibrarySortOption.RELEASED_ASC -> items.sortedWith(
            providerOrder?.let(::libraryProviderOrderComparator)
                ?: compareBy<LibraryItem, Int?>(nullsLast()) { libraryReleaseYear(it) }
                    .thenBy { libraryTitleTieBreakKey(it) }
                    .thenBy { it.id },
        )
        LibrarySortOption.TITLE_ASC -> items.sortedWith(
            compareBy<LibraryItem> { libraryTitleSortKey(it) }
                .thenBy { it.id },
        )
        LibrarySortOption.TITLE_DESC -> items.sortedWith(
            compareByDescending<LibraryItem> { libraryTitleSortKey(it) }
                .thenBy { it.id },
        )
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
    val baseEntries = if (selectedSection != null) {
        selectedSection.items.map { item -> LibraryVerticalEntry(item, selectedSection) }
    } else {
        sections.flatMap { section ->
            section.items.map { item -> LibraryVerticalEntry(item, section) }
        }
    }
    val deduplicatedEntries = LinkedHashMap<String, LibraryVerticalEntry>()
    baseEntries.forEach { entry ->
        val key = libraryDisplayItemKey(entry.item)
        if (key !in deduplicatedEntries) {
            deduplicatedEntries[key] = entry
        }
    }
    val availableTypes = deduplicatedEntries.values
        .map { entry -> (entry.item.mediaCategory ?: entry.item.type).normalizedLibraryType() }
        .filter { it.isNotBlank() }
        .distinct()
        .sortedWith(compareBy<String> { type -> LibraryTypeOrder.indexOf(type).takeIf { it >= 0 } ?: LibraryTypeOrder.size }.thenBy { it })
    val effectiveType = selectedType
        ?.normalizedLibraryType()
        ?.takeIf { it in availableTypes }
    val typeFilteredEntries = deduplicatedEntries.values.filter { entry ->
        effectiveType == null || (entry.item.mediaCategory ?: entry.item.type).normalizedLibraryType() == effectiveType
    }
    val effectiveGenre = selectedGenre?.takeIf { genre ->
        typeFilteredEntries.any { entry -> entry.item.hasLibraryGenre(genre) }
    }
    val effectiveYear = selectedYear?.takeIf { year ->
        typeFilteredEntries.any { entry -> libraryReleaseYear(entry.item)?.toString() == year }
    }
    val genreOptions = typeFilteredEntries
        .filter { entry -> effectiveYear == null || libraryReleaseYear(entry.item)?.toString() == effectiveYear }
        .flatMap { entry -> entry.item.genres.map(String::trim).filter(String::isNotBlank) }
        .groupingBy { it }
        .eachCount()
        .entries
        .sortedBy { it.key.lowercase() }
        .map { (genre, count) -> LibraryFilterOption(key = genre, count = count) }
    val yearOptions = typeFilteredEntries
        .filter { entry -> effectiveGenre == null || entry.item.hasLibraryGenre(effectiveGenre) }
        .mapNotNull { entry -> libraryReleaseYear(entry.item)?.toString() }
        .groupingBy { it }
        .eachCount()
        .entries
        .sortedByDescending { it.key }
        .map { (year, count) -> LibraryFilterOption(key = year, count = count) }
    val entriesForTypeCounts = deduplicatedEntries.values.filter { entry ->
        (effectiveGenre == null || entry.item.hasLibraryGenre(effectiveGenre)) &&
            (effectiveYear == null || libraryReleaseYear(entry.item)?.toString() == effectiveYear)
    }
    val typeCounts = entriesForTypeCounts
        .groupingBy { entry -> (entry.item.mediaCategory ?: entry.item.type).normalizedLibraryType() }
        .eachCount()
    val filteredEntries = typeFilteredEntries.filter { entry ->
        (effectiveGenre == null || entry.item.hasLibraryGenre(effectiveGenre)) &&
            (effectiveYear == null || libraryReleaseYear(entry.item)?.toString() == effectiveYear) &&
            when (watchedFilter) {
                LibraryWatchedFilter.ALL -> true
                LibraryWatchedFilter.WATCHED -> isWatched(entry.item)
                LibraryWatchedFilter.UNWATCHED -> !isWatched(entry.item)
            }
    }
    val entryByKey = filteredEntries.associateBy { entry -> libraryDisplayItemKey(entry.item) }
    val sortedEntries = sortLibraryItems(
        items = filteredEntries.map { entry -> entry.item },
        selected = sortOption,
        sourceMode = sourceMode,
        listKey = selectedSection?.type,
        providerOrder = providerOrders[selectedSection?.type],
    ).mapNotNull { item -> entryByKey[libraryDisplayItemKey(item)] }

    return LibraryVerticalProjection(
        availableSections = availableSections,
        selectedSectionKey = selectedSection?.type ?: LOCAL_LIBRARY_ALL_KEY.takeUnless { sourceMode.isRemoteTrackingSource },
        availableTypes = availableTypes,
        selectedType = effectiveType,
        entries = sortedEntries,
        typeCounts = typeCounts,
        allTypesCount = entriesForTypeCounts.size,
        availableGenres = genreOptions,
        selectedGenre = effectiveGenre,
        availableYears = yearOptions,
        selectedYear = effectiveYear,
    )
}

private val LibraryTypeOrder = listOf("movie", "series", "tv", "show", "anime")

private fun LibraryItem.hasLibraryGenre(genre: String): Boolean =
    genres.any { it.trim().equals(genre, ignoreCase = true) }

private val LeadingLibraryTitleArticle = Regex("^(the|an|a)\\s+", RegexOption.IGNORE_CASE)

private fun libraryTitleSortKey(item: LibraryItem): String =
    libraryTitleTieBreakKey(item)
        .trim()
        .replace(LeadingLibraryTitleArticle, "")

private val LibraryReleaseYear = Regex("""\d{4}""")

private fun libraryReleaseYear(item: LibraryItem): Int? =
    item.releaseInfo?.let { LibraryReleaseYear.find(it)?.value?.toIntOrNull() }

private fun libraryTitleTieBreakKey(item: LibraryItem): String =
    item.name
        .ifBlank { item.id }
        .lowercase()

internal fun libraryDisplayItemKey(item: LibraryItem): String =
    "${item.type.normalizedLibraryType()}:${item.id.trim()}"

private fun String.normalizedLibraryType(): String = trim().lowercase()

internal val LibrarySourceMode.isRemoteTrackingSource: Boolean
    get() = this != LibrarySourceMode.LOCAL

private fun libraryProviderOrderComparator(ranks: Map<String, Int>): Comparator<LibraryItem> =
    compareBy<LibraryItem> { ranks[libraryDisplayItemKey(it)] ?: Int.MAX_VALUE }.thenBy { it.id }

}
