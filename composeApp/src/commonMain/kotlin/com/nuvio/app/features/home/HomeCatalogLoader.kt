package com.nuvio.app.features.home

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_CONCURRENT_CATALOGS = 4
private const val CATALOG_PUBLISH_WINDOW_MS = 100L

internal data class HomeCatalogUpdate(
    val sections: Map<String, HomeCatalogSection>,
    val errorMessage: String?,
    val heroSourcesResolved: Boolean,
    val isLoading: Boolean,
)

internal suspend fun loadHomeCatalogs(
    requests: List<HomeCatalogDefinition>,
    cachedSections: Map<String, HomeCatalogSection>,
    settings: HomeCatalogSettingsSnapshot,
    fetch: suspend (HomeCatalogDefinition) -> HomeCatalogSection,
    publish: (HomeCatalogUpdate) -> Unit,
) = coroutineScope {
    val sections = cachedSections.toMutableMap()
    val pendingHeroes = requests.filter { request ->
        settings.heroEnabled && settings.preferences[request.key]?.heroSourceEnabled != false
    }.mapTo(mutableSetOf(), HomeCatalogDefinition::cacheKey)
    val pending = mutableMapOf<Int, Deferred<Result<HomeCatalogSection>>>()
    var nextIndex = 0
    var errorIndex = Int.MAX_VALUE
    var errorMessage: String? = null

    fun startNext() {
        if (nextIndex == requests.size) return
        val index = nextIndex++
        pending[index] = async { runCatching { fetch(requests[index]) } }
    }

    suspend fun collectNext() {
        val (index, result) = select<Pair<Int, Result<HomeCatalogSection>>> {
            pending.forEach { (index, task) -> task.onAwait { index to it } }
        }
        pending.remove(index)
        startNext()

        val key = requests[index].cacheKey
        pendingHeroes.remove(key)
        result.onSuccess { sections[key] = it }
        // Keep cached rows on failure and choose the first error in catalog order.
        val message = result.exceptionOrNull()?.message
        if (message != null && index < errorIndex) {
            errorIndex = index
            errorMessage = message
        }
    }

    repeat(MAX_CONCURRENT_CATALOGS) { startNext() }
    var firstUpdate = true
    while (pending.isNotEmpty()) {
        collectNext()
        // Show the first result immediately. Group subsequent arrivals without waiting
        // for a slow catalog or delaying the final update.
        if (!firstUpdate && pending.isNotEmpty()) {
            withTimeoutOrNull(CATALOG_PUBLISH_WINDOW_MS) {
                while (pending.isNotEmpty()) collectNext()
            }
        }
        ensureActive()
        publish(
            HomeCatalogUpdate(
                sections = sections.toMap(),
                errorMessage = errorMessage,
                heroSourcesResolved = pendingHeroes.isEmpty(),
                isLoading = pending.isNotEmpty(),
            ),
        )
        firstUpdate = false
    }
}
