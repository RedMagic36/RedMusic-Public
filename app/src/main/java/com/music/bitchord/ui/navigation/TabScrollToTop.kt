package com.music.bitchord.ui.navigation

// Ported from BitChord (github.com/kushagrasinghx/BitChord, GPL-3.0).

import androidx.compose.foundation.lazy.LazyListState

/** How far up a tab's list the climb to the top glides; anything further is jumped first. */
private const val TOP_GLIDE_VIEWPORTS = 1.5f

/**
 * Back to the top of a tab's list, for a tap on the tab already open.
 *
 * From further down than [TOP_GLIDE_VIEWPORTS] screens the list first jumps to
 * that distance from the top, so the glide is always about the same short one:
 * gliding the whole way would race through every row of a long feed, composing
 * each on the way, and still be moving well after the tap. The glide itself is
 * the list's own, which lands exactly on the first row whatever the rows above
 * the screen turn out to measure.
 */
internal suspend fun LazyListState.glideToTop() {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return
    val seen = layoutInfo.visibleItemsInfo
    val pitch = if (seen.size < 2) {
        0f
    } else {
        (seen.last().offset - seen.first().offset).toFloat() /
            (seen.last().index - seen.first().index).coerceAtLeast(1)
    }
    topGlideStart(firstVisibleItemIndex, pitch, layoutInfo.viewportSize.height)?.let { scrollToItem(it) }
    animateScrollToItem(0)
}

/**
 * The row to jump to before gliding the rest of the way to the top, or null to
 * glide the whole way: the first row within [TOP_GLIDE_VIEWPORTS] screens of
 * the top, judged by the [rowPitch] of the rows on screen. Null too with no
 * pitch to judge by, when the list's own glide is left to find its way.
 */
internal fun topGlideStart(firstIndex: Int, rowPitch: Float, viewport: Int): Int? {
    if (rowPitch <= 0f || viewport <= 0) return null
    val rows = (viewport * TOP_GLIDE_VIEWPORTS / rowPitch).toInt().coerceAtLeast(1)
    return rows.takeIf { it < firstIndex }
}
