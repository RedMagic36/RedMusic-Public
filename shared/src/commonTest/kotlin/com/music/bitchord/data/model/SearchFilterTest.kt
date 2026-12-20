package com.music.bitchord.data.model

// Ported from BitChord (github.com/kushagrasinghx/BitChord, GPL-3.0).

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchFilterTest {
    @Test
    fun theLibraryFilterSearchesTheAccountAndNeedsOne() {
        val filter = SearchFilter.LIBRARY
        assertEquals("Library", filter.label)
        assertEquals("agIYBA==", filter.params)
        assertTrue(filter.requiresAuth)
    }

    @Test
    fun theCatalogueFiltersWorkSignedOut() {
        SearchFilter.entries.filter { it != SearchFilter.LIBRARY }.forEach { filter ->
            assertFalse(filter.requiresAuth, "${filter.name} should not need an account")
        }
    }

    @Test
    fun everyFilterChipHasALabelOfItsOwn() {
        val labels = SearchFilter.entries.map { it.label }
        assertEquals(labels.size, labels.distinct().size)
        assertTrue(labels.all { it.isNotBlank() })
    }
}
