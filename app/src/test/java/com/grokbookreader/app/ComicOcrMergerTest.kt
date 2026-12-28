package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicOcrMerger
import com.grokbookreader.app.comic.ComicOcrTiles
import com.grokbookreader.app.comic.ComicRect
import org.junit.Test

class ComicOcrMergerTest {
    @Test
    fun overlappingTileAndFullLinesAreDedupedWithUnionBoundsAndLongerText() {
        val full = listOf(
            block("I S THE ANSWER IS", 100, 40, 280, 68),
            block("Hello there", 40, 200, 160, 224),
        )
        val tile = listOf(
            block("I S THE ANSWER IS.", 96, 38, 292, 70),
        )
        val merged = ComicOcrMerger.merge(full, tile)
        assertThat(merged).hasSize(2)
        val answer = merged.first { it.text.contains("ANSWER") }
        assertThat(answer.text).isEqualTo("I S THE ANSWER IS.")
        assertThat(answer.bounds.left).isEqualTo(96)
        assertThat(answer.bounds.top).isEqualTo(38)
        assertThat(answer.bounds.right).isEqualTo(292)
        assertThat(answer.bounds.bottom).isEqualTo(70)
        assertThat(merged.any { it.text == "Hello there" }).isTrue()
        assertThat(answer.angleDegrees).isEqualTo(0f)
    }

    @Test
    fun mergedBlocksKeepTheStrongerRotationAngle() {
        val merged = ComicOcrMerger.merge(
            listOf(ComicOcrBlock("SIDE BANNER TEXT", ComicRect(10, 10, 40, 400), angleDegrees = 0f)),
            listOf(ComicOcrBlock("SIDE BANNER TEXT!!", ComicRect(8, 12, 42, 404), angleDegrees = 90f)),
        )
        assertThat(merged).hasSize(1)
        assertThat(merged.single().angleDegrees).isEqualTo(90f)
    }

    @Test
    fun tinyBubbleFoundOnlyInATileIsKept() {
        val full = listOf(
            block("Meanwhile", 80, 80, 220, 110),
        )
        val tile = listOf(
            block("SO I WAS WRONG!", 640, 420, 760, 448),
        )
        val merged = ComicOcrMerger.merge(full, tile)
        assertThat(merged.map { it.text }).containsExactly("Meanwhile", "SO I WAS WRONG!")
        assertThat(merged.first { it.text == "SO I WAS WRONG!" }.bounds.left).isEqualTo(640)
    }

    @Test
    fun mostlyContainedBoxesMergeEvenWhenIouIsBelowHalf() {
        val outer = ComicRect(0, 0, 200, 100)
        val inner = ComicRect(10, 10, 50, 40)
        assertThat(outer.iou(inner)).isLessThan(0.50f)
        assertThat(ComicOcrMerger.shouldMerge(outer, inner)).isTrue()
    }

    @Test
    fun widePagesRequestOverlappingLeftAndRightTiles() {
        assertThat(ComicOcrTiles.shouldTile(width = 1600, height = 900)).isTrue()
        assertThat(ComicOcrTiles.shouldTile(width = 1200, height = 1600)).isTrue()
        assertThat(ComicOcrTiles.shouldTile(width = 800, height = 1200)).isFalse()
        val tiles = ComicOcrTiles.leftRightTiles(width = 1000, height = 800)
        assertThat(tiles).hasSize(2)
        assertThat(tiles[0].left).isEqualTo(0)
        assertThat(tiles[1].right).isEqualTo(1000)
        assertThat(tiles[0].right).isGreaterThan(tiles[1].left)
        assertThat(tiles[0].scale).isEqualTo(1.5f)
        val mapped = ComicOcrTiles.mapBoxToCrop(ComicRect(30, 15, 90, 45), tiles[1])
        assertThat(mapped.left).isEqualTo(tiles[1].left + 20)
        assertThat(mapped.top).isEqualTo(10)
    }

    private fun block(text: String, left: Int, top: Int, right: Int, bottom: Int) =
        ComicOcrBlock(text, ComicRect(left, top, right, bottom))
}
