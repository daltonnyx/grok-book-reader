package com.grokbookreader.app.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.grokbookreader.app.capture.ReadingRegion
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private enum class RegionHandle {
    NONE, MOVE, LEFT, RIGHT, TOP, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT,
}

@Composable
fun RegionSelectorOverlay(
    initial: ReadingRegion,
    onSave: (ReadingRegion) -> Unit,
    onReset: () -> Unit,
    onCancel: () -> Unit,
) {
    var region by remember { mutableStateOf(initial.sanitized()) }
    val regionState = rememberUpdatedState(region)
    val density = LocalDensity.current
    val handleHitPx = with(density) { 28.dp.toPx() }
    val handleDrawPx = with(density) { 14.dp.toPx() }
    val strokePx = with(density) { 3.dp.toPx() }
    val barHeightPx = with(density) { 48.dp.toPx() }
    val barGapPx = with(density) { 8.dp.toPx() }
    val statusTopPx = with(density) {
        WindowInsets.statusBars.asPaddingValues().calculateTopPadding().toPx()
    }
    val navBottomPx = with(density) {
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding().toPx()
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(handleHitPx) {
                    var handle = RegionHandle.NONE
                    detectDragGestures(
                        onDragStart = { offset ->
                            handle = hitTest(
                                x = offset.x,
                                y = offset.y,
                                region = regionState.value,
                                width = size.width.toFloat(),
                                height = size.height.toFloat(),
                                handlePx = handleHitPx,
                            )
                        },
                        onDragEnd = { handle = RegionHandle.NONE },
                        onDragCancel = { handle = RegionHandle.NONE },
                    ) { change, dragAmount ->
                        change.consume()
                        if (handle == RegionHandle.NONE) return@detectDragGestures
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        val height = size.height.toFloat().coerceAtLeast(1f)
                        region = applyDrag(
                            region = regionState.value,
                            handle = handle,
                            dx = dragAmount.x / width,
                            dy = dragAmount.y / height,
                        )
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val left = region.left * size.width
                val top = region.top * size.height
                val right = region.right * size.width
                val bottom = region.bottom * size.height
                val scrim = Color(0xB3000000)
                drawRect(scrim, size = Size(size.width, top))
                drawRect(scrim, topLeft = Offset(0f, bottom), size = Size(size.width, size.height - bottom))
                drawRect(scrim, topLeft = Offset(0f, top), size = Size(left, bottom - top))
                drawRect(scrim, topLeft = Offset(right, top), size = Size(size.width - right, bottom - top))
                drawRect(
                    color = Color(0xFFFFE082),
                    topLeft = Offset(left, top),
                    size = Size(right - left, bottom - top),
                    style = Stroke(width = strokePx),
                )
                val handles = listOf(
                    Offset(left, top),
                    Offset((left + right) / 2f, top),
                    Offset(right, top),
                    Offset(left, (top + bottom) / 2f),
                    Offset(right, (top + bottom) / 2f),
                    Offset(left, bottom),
                    Offset((left + right) / 2f, bottom),
                    Offset(right, bottom),
                )
                handles.forEach { center ->
                    drawCircle(Color(0xFF12232E), radius = handleDrawPx + 3f, center = center)
                    drawCircle(Color(0xFFFFE082), radius = handleDrawPx, center = center)
                }
            }
        }

        val screenHeightPx = with(density) { maxHeight.toPx() }
        val dock = RegionControlBarPlacement.dock(
            regionTopPx = region.top * screenHeightPx,
            regionBottomPx = region.bottom * screenHeightPx,
            screenHeightPx = screenHeightPx,
            barHeightPx = barHeightPx,
            topInsetPx = statusTopPx,
            bottomInsetPx = navBottomPx,
            gapPx = barGapPx,
            clearancePx = handleHitPx,
        )
        val barModifier = when (dock) {
            RegionControlDock.TOP -> Modifier
                .align(Alignment.TopCenter)
                .padding(top = with(density) { (statusTopPx + barGapPx).toDp() })
            RegionControlDock.BOTTOM -> Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = with(density) { (navBottomPx + barGapPx).toDp() })
            RegionControlDock.CENTER -> {
                val centerY = ((region.top + region.bottom) / 2f) * screenHeightPx
                val minTop = statusTopPx + barGapPx
                val maxTop = (screenHeightPx - navBottomPx - barGapPx - barHeightPx).coerceAtLeast(minTop)
                val barTop = (centerY - barHeightPx / 2f).coerceIn(minTop, maxTop)
                Modifier
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, barTop.roundToInt()) }
            }
        }
        Surface(
            modifier = barModifier
                .height(48.dp)
                .wrapContentWidth(),
            shape = RoundedCornerShape(24.dp),
            color = Color(0xF012232E),
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(
                    onClick = onReset,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) { Text("Reset", color = Color.White) }
                TextButton(
                    onClick = onCancel,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) { Text("Cancel", color = Color.White) }
                Button(
                    onClick = { onSave(region.sanitized()) },
                    modifier = Modifier.height(36.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                ) { Text("Save") }
            }
        }
    }
}

enum class RegionControlDock { TOP, BOTTOM, CENTER }

object RegionControlBarPlacement {
    fun dock(
        regionTopPx: Float,
        regionBottomPx: Float,
        screenHeightPx: Float,
        barHeightPx: Float,
        topInsetPx: Float,
        bottomInsetPx: Float,
        gapPx: Float,
        clearancePx: Float,
    ): RegionControlDock {
        val topBarTop = topInsetPx + gapPx
        val topBarBottom = topBarTop + barHeightPx
        val bottomBarBottom = screenHeightPx - bottomInsetPx - gapPx
        val bottomBarTop = bottomBarBottom - barHeightPx
        if (!overlapsHandles(regionTopPx, regionBottomPx, topBarTop, topBarBottom, clearancePx)) {
            return RegionControlDock.TOP
        }
        val bottomLeavesRoom = regionBottomPx + clearancePx <= bottomBarTop
        if (bottomLeavesRoom &&
            !overlapsHandles(regionTopPx, regionBottomPx, bottomBarTop, bottomBarBottom, clearancePx)
        ) {
            return RegionControlDock.BOTTOM
        }
        return RegionControlDock.CENTER
    }

    private fun overlapsHandles(
        regionTopPx: Float,
        regionBottomPx: Float,
        barTopPx: Float,
        barBottomPx: Float,
        clearancePx: Float,
    ): Boolean {
        val handleTop = regionTopPx - clearancePx
        val handleBottom = regionBottomPx + clearancePx
        return handleTop < barBottomPx && handleBottom > barTopPx
    }
}

private fun hitTest(
    x: Float,
    y: Float,
    region: ReadingRegion,
    width: Float,
    height: Float,
    handlePx: Float,
): RegionHandle {
    val left = region.left * width
    val top = region.top * height
    val right = region.right * width
    val bottom = region.bottom * height
    val midX = (left + right) / 2f
    val midY = (top + bottom) / 2f
    fun near(px: Float, py: Float) = abs(x - px) <= handlePx && abs(y - py) <= handlePx
    return when {
        near(left, top) -> RegionHandle.TOP_LEFT
        near(right, top) -> RegionHandle.TOP_RIGHT
        near(left, bottom) -> RegionHandle.BOTTOM_LEFT
        near(right, bottom) -> RegionHandle.BOTTOM_RIGHT
        near(midX, top) -> RegionHandle.TOP
        near(midX, bottom) -> RegionHandle.BOTTOM
        near(left, midY) -> RegionHandle.LEFT
        near(right, midY) -> RegionHandle.RIGHT
        abs(x - left) <= handlePx && y in (top - handlePx)..(bottom + handlePx) -> RegionHandle.LEFT
        abs(x - right) <= handlePx && y in (top - handlePx)..(bottom + handlePx) -> RegionHandle.RIGHT
        abs(y - top) <= handlePx && x in (left - handlePx)..(right + handlePx) -> RegionHandle.TOP
        abs(y - bottom) <= handlePx && x in (left - handlePx)..(right + handlePx) -> RegionHandle.BOTTOM
        x in left..right && y in top..bottom -> RegionHandle.MOVE
        else -> RegionHandle.NONE
    }
}

private fun applyDrag(
    region: ReadingRegion,
    handle: RegionHandle,
    dx: Float,
    dy: Float,
): ReadingRegion {
    var left = region.left
    var top = region.top
    var right = region.right
    var bottom = region.bottom
    val min = ReadingRegion.MIN_SIZE
    when (handle) {
        RegionHandle.MOVE -> {
            val width = right - left
            val height = bottom - top
            left = (left + dx).coerceIn(0f, 1f - width)
            top = (top + dy).coerceIn(0f, 1f - height)
            right = left + width
            bottom = top + height
        }
        RegionHandle.LEFT, RegionHandle.TOP_LEFT, RegionHandle.BOTTOM_LEFT -> {
            left = min(left + dx, right - min).coerceAtLeast(0f)
        }
        RegionHandle.RIGHT, RegionHandle.TOP_RIGHT, RegionHandle.BOTTOM_RIGHT -> {
            right = max(right + dx, left + min).coerceAtMost(1f)
        }
        else -> Unit
    }
    when (handle) {
        RegionHandle.TOP, RegionHandle.TOP_LEFT, RegionHandle.TOP_RIGHT -> {
            top = min(top + dy, bottom - min).coerceAtLeast(0f)
        }
        RegionHandle.BOTTOM, RegionHandle.BOTTOM_LEFT, RegionHandle.BOTTOM_RIGHT -> {
            bottom = max(bottom + dy, top + min).coerceAtMost(1f)
        }
        else -> Unit
    }
    return ReadingRegion(left, top, right, bottom).sanitized()
}
