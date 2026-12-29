package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.overlay.OverlayChrome
import org.junit.Test

class OverlayBarV47Test {
    @Test
    fun requiredWidthIncludesEveryControlPaddingSpacingAndTitleInBothModes() {
        for (comic in listOf(false, true)) {
            val controls = List(OverlayChrome.barControlCount(comic)) { 28 * 3 }
            assertThat(controls).hasSize(10) // drag handle + nine buttons, including Close
            val width = OverlayChrome.requiredBarWidthPx(
                controlWidthsPx = controls,
                paddingPx = 12 * 3,
                spacingPx = 2,
                titleWidthPx = 40 * 3,
                screenWidthPx = 412 * 3,
                marginPx = 4 * 3,
            )
            assertThat(width).isEqualTo(10 * 84 + 36 + 20 + 120)
        }
    }

    @Test
    fun longTitleIsClampedToScreenMinusMargins() {
        for (screen in listOf(320, 360, 393, 412)) {
            val width = OverlayChrome.requiredBarWidthPx(
                controlWidthsPx = List(10) { 84 },
                paddingPx = 36,
                spacingPx = 0,
                titleWidthPx = 2000,
                screenWidthPx = screen * 3,
                marginPx = 12,
            )
            assertThat(width).isEqualTo(screen * 3 - 24)
        }
    }

    @Test
    fun initialWindowWidthConvertsDpToPixelsAndExceedsAndroidWrapContentTrialWidth() {
        for (comic in listOf(false, true)) {
            for (screen in listOf(360, 393, 412)) {
                val width = OverlayChrome.initialBarWidthPx(screen * 3, 3f, comic)
                assertThat(width).isEqualTo((10 * 28 + 12 + 48) * 3)
                assertThat(width).isGreaterThan(320 * 3)
                assertThat(width).isAtMost((screen - 8) * 3)
            }
        }
        assertThat(OverlayChrome.initialBarWidthPx(1000, 2.625f, false))
            .isEqualTo(10 * 74 + 2 * 5 + 2 * 10 + 126)
        assertThat(OverlayChrome.initialBarWidthPx(320 * 2, 2f, true)).isEqualTo(312 * 2)
    }

    @Test
    fun onlyExtremelyNarrowScreensScrollTheControls() {
        for (comic in listOf(false, true)) {
            assertThat(OverlayChrome.barNeedsHorizontalScroll(280, comic)).isTrue()
            assertThat(OverlayChrome.barNeedsHorizontalScroll(300, comic)).isFalse()
            assertThat(OverlayChrome.barNeedsHorizontalScroll(320, comic)).isFalse()
            assertThat(OverlayChrome.barNeedsHorizontalScroll(360, comic)).isFalse()
            assertThat(OverlayChrome.barNeedsHorizontalScroll(412, comic)).isFalse()
        }
    }
}
