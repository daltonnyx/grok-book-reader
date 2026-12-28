package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicBubbleColorSampler
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampLayout
import org.junit.Test

class ComicStampLayoutTest {
    @Test
    fun stampBackgroundAlphaIsFullyOpaque() {
        val sampled = ComicBubbleColorSampler.chooseColors(intArrayOf(0x00F8F4EA, 0x80FFFFFF.toInt()))
        assertThat(ComicStampLayout.alpha(sampled.backgroundColor)).isEqualTo(255)
        assertThat(ComicStampLayout.alpha(ComicStampLayout.opaque(0x00112233))).isEqualTo(255)
        assertThat(ComicStampLayout.opaque(0x00112233)).isEqualTo(0xFF112233.toInt())
    }

    @Test
    fun bubbleOpacityClampsAndConvertsToBackgroundAlphaOnly() {
        assertThat(com.grokbookreader.app.data.ReaderSettings.sanitizeComicBubbleOpacity(0.10f)).isEqualTo(0.30f)
        assertThat(com.grokbookreader.app.data.ReaderSettings.sanitizeComicBubbleOpacity(1.40f)).isEqualTo(1.0f)
        assertThat(com.grokbookreader.app.data.ReaderSettings.sanitizeComicBubbleOpacity(0.52f)).isEqualTo(0.50f)
        assertThat(ComicStampLayout.backgroundAlpha(1.0f)).isEqualTo(255)
        assertThat(ComicStampLayout.backgroundAlpha(0.50f)).isEqualTo(128)
        assertThat(ComicStampLayout.backgroundAlpha(0.10f)).isEqualTo(ComicStampLayout.backgroundAlpha(0.30f))

        val background = ComicStampLayout.withBackgroundOpacity(0xFFF8F4EA.toInt(), 0.50f)
        assertThat(ComicStampLayout.alpha(background)).isEqualTo(128)
        val text = ComicStampLayout.opaque(0xFF1A1A1A.toInt())
        assertThat(ComicStampLayout.alpha(text)).isEqualTo(255)
    }

    @Test
    fun shortTranslationStaysNearOriginalLineHeight() {
        val bounds = ComicRect(40, 40, 280, 220)
        val plan = ComicStampLayout.plan(
            bounds = bounds,
            translatedText = "Yes.",
            originalLineHeightPx = 28,
            screenWidth = 1080,
            screenHeight = 1920,
            padHPx = 6,
            padVPx = 5,
            density = 1f,
        )
        assertThat(plan.fontSizePx).isAtMost(28f * 1.15f + 0.01f)
        assertThat(plan.fontSizePx).isAtMost(ComicStampLayout.MAX_FONT_SP)
        assertThat(plan.fontSizePx).isLessThan(bounds.height * 0.5f)
    }

    @Test
    fun longTranslationStaysReadableAndExpansionStaysBounded() {
        val bounds = ComicRect(100, 200, 220, 248)
        val plan = ComicStampLayout.plan(
            bounds = bounds,
            translatedText = "I already told you that we cannot stay here after sunset.",
            originalLineHeightPx = 24,
            screenWidth = 1080,
            screenHeight = 1920,
            padHPx = 6,
            padVPx = 5,
            density = 1f,
        )
        val cover = plan.coverBox
        assertThat(plan.fontSizePx).isAtLeast(ComicStampLayout.ABSOLUTE_MIN_FONT_SP)
        assertThat(plan.box.width).isAtMost((cover.width * ComicStampLayout.MAX_EXPAND).toInt() + 1)
        assertThat(plan.box.height).isAtMost((cover.height * ComicStampLayout.MAX_EXPAND).toInt() + 1)
        assertThat(plan.box.width).isAtLeast(cover.width)
        assertThat(plan.box.height).isAtLeast(cover.height)
    }

    @Test
    fun toViewCoordsSubtractsOverlayOriginAndLeavesZeroOriginUnchanged() {
        val screen = ComicRect(40, 120, 180, 200)
        assertThat(ComicStampLayout.toViewCoords(screen, 0, 0)).isEqualTo(screen)
        assertThat(ComicStampLayout.toViewCoords(screen, 0, 72)).isEqualTo(ComicRect(40, 48, 180, 128))
        assertThat(ComicStampLayout.toViewCoords(screen, 96, 0)).isEqualTo(ComicRect(-56, 120, 84, 200))

        val portrait = ComicStampLayout.plan(
            bounds = ComicStampLayout.toViewCoords(screen, 0, 72),
            translatedText = "Hi",
            originalLineHeightPx = 22,
            screenWidth = 1080,
            screenHeight = 1920,
            padHPx = 8,
            padVPx = 6,
            density = 1f,
        )
        assertThat(portrait.coverBox.top).isEqualTo(42)
        assertThat(portrait.coverBox.bottom).isEqualTo(134)
    }

    @Test
    fun verticalBannerUsesWideLocalAxisAndGlyphThicknessFont() {
        val banner = ComicRect(1000, 40, 1040, 1270)
        val frame = ComicStampLayout.orientedFrame(
            bounds = banner,
            angleDegrees = 90f,
            originalLineHeightPx = 40,
            sourceText = "NEW SERIALIZATION OF A YOUTH ROMATIC LOVE COMEDY BEGINS!!",
        )
        assertThat(frame.upright).isFalse()
        assertThat(frame.renderAngle).isEqualTo(90f)
        assertThat(frame.localBounds.width).isEqualTo(1230)
        assertThat(frame.localBounds.height).isEqualTo(40)
        assertThat(frame.localBounds.width).isGreaterThan(frame.localBounds.height)

        val plan = ComicStampLayout.plan(
            bounds = frame.localBounds,
            translatedText = "Bo truyen moi bat dau!!",
            originalLineHeightPx = 40,
            screenWidth = frame.localBounds.width + 40,
            screenHeight = frame.localBounds.height + 40,
            padHPx = 8,
            padVPx = 6,
            density = 1f,
        )
        assertThat(plan.fontSizePx).isAtMost(40f * 1.15f + 0.01f)
        assertThat(plan.fontSizePx).isLessThan(80f)
        assertThat(ComicStampLayout.renderAngle(120f)).isEqualTo(-60f)
        assertThat(ComicStampLayout.renderAngle(-120f)).isEqualTo(60f)
        assertThat(ComicStampLayout.renderAngle(-90f)).isEqualTo(-90f)
    }

    @Test
    fun coverPaddingUsesEightDpHorizontalAndSixDpVertical() {
        assertThat(ComicStampLayout.COVER_PAD_H_DP).isEqualTo(8f)
        assertThat(ComicStampLayout.COVER_PAD_V_DP).isEqualTo(6f)
    }

    @Test
    fun coverPaddingAlwaysEnclosesTheOriginalOcrRect() {
        val original = ComicRect(30, 40, 150, 90)
        val cover = ComicStampLayout.coverBox(
            bounds = original,
            padHPx = 8,
            padVPx = 6,
            screenWidth = 1080,
            screenHeight = 1920,
        )
        assertThat(cover.left).isAtMost(original.left)
        assertThat(cover.top).isAtMost(original.top)
        assertThat(cover.right).isAtLeast(original.right)
        assertThat(cover.bottom).isAtLeast(original.bottom)
        assertThat(original.left - cover.left).isEqualTo(8)
        assertThat(original.top - cover.top).isEqualTo(6)

        val plan = ComicStampLayout.plan(
            bounds = original,
            translatedText = "Xin chào",
            originalLineHeightPx = 22,
            screenWidth = 1080,
            screenHeight = 1920,
            padHPx = 8,
            padVPx = 6,
            density = 1f,
        )
        assertThat(plan.box.left).isAtMost(original.left)
        assertThat(plan.box.top).isAtMost(original.top)
        assertThat(plan.box.right).isAtLeast(original.right)
        assertThat(plan.box.bottom).isAtLeast(original.bottom)
    }
}
