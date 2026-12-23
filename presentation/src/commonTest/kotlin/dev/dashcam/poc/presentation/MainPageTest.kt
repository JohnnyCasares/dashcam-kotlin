package dev.dashcam.poc.presentation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MainPageTest {

    private fun inView(position: Float) = MainPage.entries.filter { it.isInView(position) }

    @Test
    fun pagesLieAsTheirButtonsDo() {
        assertEquals(listOf(MainPage.Gallery, MainPage.Record, MainPage.Settings), MainPage.entries)
    }

    @Test
    fun onlyTheShownPageIsInViewAtRest() {
        MainPage.entries.forEach { assertEquals(listOf(it), inView(it.ordinal.toFloat())) }
    }

    @Test
    fun bothPagesAreInViewDuringASlide() {
        for (position in listOf(0.01f, 0.5f, 0.99f)) {
            assertEquals(listOf(MainPage.Gallery, MainPage.Record), inView(position))
            assertEquals(listOf(MainPage.Record, MainPage.Settings), inView(1 + position))
        }
    }

    @Test
    fun roundingAtRestDoesNotBringTheNextPageIntoView() {
        assertEquals(listOf(MainPage.Settings), inView(1.9999f))
        assertEquals(listOf(MainPage.Gallery), inView(0.0001f))
    }

    @Test
    fun galleryAndSettingsAreNotNextToEachOther() {
        assertTrue(MainPage.Record.isNextTo(MainPage.Gallery))
        assertTrue(MainPage.Record.isNextTo(MainPage.Settings))
        assertFalse(MainPage.Gallery.isNextTo(MainPage.Settings))
        assertFalse(MainPage.Record.isNextTo(MainPage.Record))
    }
}
