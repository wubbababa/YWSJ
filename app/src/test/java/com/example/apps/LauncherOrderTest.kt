package com.example.apps

import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherOrderTest {

    @Test
    fun savedOrderIsFrozen() {
        val ranked = listOf("b", "a", "c")
        val saved = listOf("a", "b", "c")
        assertEquals(saved, applySavedOrder(ranked, saved))
    }

    @Test
    fun newAppsAppendAtEnd() {
        val ranked = listOf("new", "a", "b")
        val saved = listOf("a", "b")
        assertEquals(listOf("a", "b", "new"), applySavedOrder(ranked, saved))
    }

    @Test
    fun uninstalledAppsDropOut() {
        val ranked = listOf("a", "c")
        val saved = listOf("a", "gone", "c")
        assertEquals(listOf("a", "c"), applySavedOrder(ranked, saved))
    }

    @Test
    fun emptySavedOrderKeepsRanking() {
        val ranked = listOf("b", "a")
        assertEquals(ranked, applySavedOrder(ranked, emptyList()))
    }
}
