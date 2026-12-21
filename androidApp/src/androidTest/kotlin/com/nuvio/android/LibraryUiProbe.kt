package com.nuvio.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.library.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryUiProbe {
    @get:Rule val compose = createComposeRule()

    @Test fun sortAndSelectOnEmptyTestInstall() {
        LibraryRepository.ensureLoaded()
        LibraryDisplaySettingsRepository.ensureLoaded()
        check(LibraryRepository.uiState.value.items.isEmpty() && LibraryRepository.uiState.value.sourceMode == LibrarySourceMode.LOCAL)
        val old = LibraryDisplaySettingsRepository.uiState.value
        val samples = listOf("The Zebra", "A Bear", "Alpine").mapIndexed { i, name ->
            LibraryItem(id = "probe-movie-$i", type = "movie", name = name, poster = "android.resource://android/${android.R.drawable.ic_menu_gallery}", genres = listOf(if (i == 0) "Action" else "Drama"), releaseInfo = (2000 + i).toString(), savedAtEpochMs = 0)
        }
        try {
            samples.forEach { LibraryRepository.save(it) }
            LibraryDisplaySettingsRepository.setLayoutMode(LibraryLayoutMode.VERTICAL)
            LibraryDisplaySettingsRepository.setSortOption(LibrarySortOption.TITLE_ASC)
            var picked = ""
            compose.setContent {
                NuvioTheme { LibraryScreen(onPosterClick = { picked = it.id }) }
            }
            fun verifyOrder(first: String, second: String) {
                compose.waitUntil(10000L) {
                    compose.onAllNodesWithText(first).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText(second).fetchSemanticsNodes().isNotEmpty()
                }
                compose.waitForIdle()
                val a = compose.onAllNodesWithText(first)[0].getUnclippedBoundsInRoot()
                val b = compose.onAllNodesWithText(second)[0].getUnclippedBoundsInRoot()
                check(a.top < b.top || (a.top == b.top && a.left < b.left)) { "$first $a vs $second $b" }
            }
            verifyOrder("Alpine", "A Bear")
            compose.runOnIdle { LibraryDisplaySettingsRepository.setSortOption(LibrarySortOption.TITLE_DESC) }
            verifyOrder("The Zebra", "A Bear")
            val poster = compose.onNode(hasContentDescription("The Zebra") and hasClickAction())
            poster.assertIsDisplayed().performTouchInput { click() }
            compose.runOnIdle { check(picked == "probe-movie-0") { "Poster returned $picked" } }
        } finally {
            samples.forEach { LibraryRepository.remove(it.id) }
            LibraryDisplaySettingsRepository.setLayoutMode(old.layoutMode)
            LibraryDisplaySettingsRepository.setSortOption(old.sortOption)
        }
    }
}
