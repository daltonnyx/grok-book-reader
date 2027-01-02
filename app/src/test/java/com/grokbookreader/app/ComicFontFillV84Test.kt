package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampLayout
import com.grokbookreader.app.overlay.ComicStampTextFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComicFontFillV84Test {
    private val text = "Một người đàn ông phải hành động quyết đoán và tàn nhẫn. Tộc trưởng Lương Tường đã chết rồi, còn Lương Húc cùng những kẻ khác vì chọc giận Gia Tộc Lông Vũ Xanh mà trở thành phế nhân vô dụng. Chúng nhất định sẽ tìm mọi cách giết ta để ngăn cản ta trở thành tộc trưởng. Giữ lại những thứ rác rưởi vô dụng như chúng chỉ phí hoài lương thực của gia tộc, chi bằng giết sạch đi!"

    private val box = ComicRect(740, 200, 1160, 850)
    private val density = 3f
    private val lineHeight = 30

    private fun assertDrawnLayoutFits(fit: ComicStampTextFit.Fit, label: String) {
        val layout = fit.layout
        val innerW = layout.width
        assertTrue(label + ": layout height " + layout.height + " > inner height " + fit.innerHeight, layout.height <= fit.innerHeight)
        assertEquals(label + ": drawn at measured size", fit.sizePx, layout.paint.textSize, 0.01f)
        for (i in 0 until layout.lineCount) {
            assertTrue(label + ": line " + i + " width " + layout.getLineWidth(i) + " > " + innerW, layout.getLineWidth(i) <= innerW + 0.5f)
        }
        for (i in 1 until layout.lineCount) {
            assertTrue(label + ": line " + i + " overlaps previous line", layout.getLineTop(i) >= layout.getLineBottom(i - 1) - 1)
        }
        assertTrue(label + ": inner width fits box", innerW + fit.inset * 2 <= box.width + 1)
    }

    @Test fun longVietnameseParagraphFitsBubbleAndFillsIt() {
        val fit = ComicStampTextFit.fit(text, box, lineHeight, density, 0xFF000000.toInt())
        ComicStampTextFit.fit("Ưm", ComicRect(820, 1060, 960, 1140), 40, density, 0xFF000000.toInt())
        ComicStampTextFit.buildLayout(text, 300, 120f, 0xFF000000.toInt())
        ComicStampTextFit.hasMidWordBreak(text, 300, 130f)
        assertDrawnLayoutFits(fit, "big bubble")
        val again = ComicStampTextFit.buildLayout(text, fit.layout.width, fit.sizePx, 0xFF000000.toInt())
        assertEquals(fit.sizePx, again.paint.textSize, 0.01f)
        assertTrue("font should be readable", fit.sizePx >= ComicStampLayout.READABLE_MIN_FONT_SP * density)
        assertTrue("font capped", fit.sizePx <= ComicStampLayout.fontCapPx(lineHeight.toFloat(), density) + 0.01f)
        val bigger = fit.sizePx * 1.08f
        if (bigger <= ComicStampLayout.fontCapPx(lineHeight.toFloat(), density)) {
            val inset = ComicStampLayout.insetPx(bigger)
            val w = (box.width - inset * 2).coerceAtLeast(1)
            val h = (box.height - inset * 2).coerceAtLeast(1)
            val l = ComicStampTextFit.buildLayout(text, w, bigger, 0xFF000000.toInt())
            assertTrue("larger size should overflow " + fit.sizePx, !ComicStampTextFit.layoutFits(l, w, h) || ComicStampTextFit.hasMidWordBreak(text, w, bigger))
        }
        println("v84 big bubble font px=" + fit.sizePx + " lines=" + fit.layout.lineCount + " layoutH=" + fit.layout.height + " innerH=" + fit.innerHeight)
    }

    @Test fun cachedLayoutsKeepTheirOwnPaint() {
        val small = ComicStampTextFit.buildLayout("abc def", 200, 20f, 0xFF000000.toInt())
        val big = ComicStampTextFit.buildLayout("abc def", 200, 90f, 0xFF000000.toInt())
        val smallAgain = ComicStampTextFit.buildLayout("abc def", 200, 20f, 0xFF000000.toInt())
        assertNotSame(small.paint, big.paint)
        assertEquals(20f, smallAgain.paint.textSize, 0.01f)
        assertEquals(90f, big.paint.textSize, 0.01f)
        assertTrue(small.height < big.height)
    }

    @Test fun shortTextInSmallBubbleStaysInside() {
        val fit = ComicStampTextFit.fit("Ưm", ComicRect(820, 1060, 980, 1150), 40, density, 0xFF000000.toInt())
        assertDrawnLayoutFits(fit, "um")
    }

    @Test fun jvmEstimatorIsConservativeVersusStaticLayout() {
        for (b in listOf(box, ComicRect(100, 100, 420, 300), ComicRect(0, 0, 300, 600), ComicRect(0, 0, 700, 260))) {
            val estimate = ComicStampLayout.fitFont(text, b, lineHeight.toFloat(), density)
            val inset = ComicStampLayout.insetPx(estimate)
            val w = (b.width - inset * 2).coerceAtLeast(1)
            val h = (b.height - inset * 2).coerceAtLeast(1)
            val layout = ComicStampTextFit.buildLayout(text, w, estimate, 0xFF000000.toInt())
            val fits = ComicStampTextFit.layoutFits(layout, w, h)
            println("v84 estimator box=" + b + " estimate=" + estimate + " layoutH=" + layout.height + " innerH=" + h + " fits=" + fits)
            if (estimate > ComicStampLayout.READABLE_MIN_FONT_SP * density + 0.01f) {
                assertTrue("estimator " + estimate + " does not fit StaticLayout in " + b, fits)
            }
        }
    }
}
