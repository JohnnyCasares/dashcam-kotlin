package dev.dashcam.poc.presentation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/** The pages the user can slide between, from left to right. */
enum class MainPage {
    Gallery,
    Record,
    Settings,
    ;

    fun isNextTo(other: MainPage): Boolean = abs(ordinal - other.ordinal) == 1

    /** [position] is the place of the screen on the row of pages; 0.5 is halfway to the second page. */
    fun isInView(position: Float): Boolean = abs(position - ordinal) < 1 - ROUNDING

    private companion object {
        const val ROUNDING = 0.001f
    }
}

@Stable
class MainPagesState internal constructor(internal val pager: PagerState, private val scope: CoroutineScope) {

    /** The page being shown, or the one a movement leads to. */
    val target: MainPage get() = MainPage.entries[pager.targetPage]

    val isSliding: Boolean get() = pager.isScrollInProgress

    fun isInView(page: MainPage): Boolean = page.isInView(pager.currentPage + pager.currentPageOffsetFraction)

    /** Moves like a slide, but never past another page: that would switch the camera on for a moment. */
    fun slideTo(page: MainPage) {
        if (page.isNextTo(MainPage.entries[pager.currentPage])) {
            scope.launch { pager.animateScrollToPage(page.ordinal) }
        } else {
            jumpTo(page)
        }
    }

    fun jumpTo(page: MainPage) = pager.requestScrollToPage(page.ordinal)
}

/** Saves the page only, so that nothing is restored halfway between two pages. */
private val pagerSaver = Saver<PagerState, Int>(save = { it.currentPage }, restore = ::pagerAt)

private fun pagerAt(page: Int) = PagerState(currentPage = page) { MainPage.entries.size }

@Composable
fun rememberMainPagesState(): MainPagesState {
    val pager = rememberSaveable(saver = pagerSaver) { pagerAt(MainPage.Record.ordinal) }
    val scope = rememberCoroutineScope()
    return remember(pager, scope) { MainPagesState(pager, scope) }
}

@Composable
fun MainPages(state: MainPagesState, canSlide: Boolean, content: @Composable (MainPage) -> Unit) {
    val touch = LocalViewConfiguration.current
    // The pager keeps the state of its pages, but not of a part that left before the page did.
    val savedPages = rememberSaveableStateHolder()
    CompositionLocalProvider(LocalViewConfiguration provides remember(touch) { DeliberateTouch(touch) }) {
        HorizontalPager(state.pager, Modifier.fillMaxSize(), userScrollEnabled = canSlide) { index ->
            val page = MainPage.entries[index]
            // The pager also prepares the page after the next one, which would load videos nobody sees.
            val isInView by remember(state, page) { derivedStateOf { state.isInView(page) } }
            if (isInView) {
                savedPages.SaveableStateProvider(page.name) {
                    CompositionLocalProvider(LocalViewConfiguration provides touch) { content(page) }
                }
            }
        }
    }
}

/** A slide needs a longer way than other gestures, so lists and an unsteady finger come first. */
private class DeliberateTouch(usual: ViewConfiguration) : ViewConfiguration by usual {
    override val touchSlop: Float = usual.touchSlop * 3
}
