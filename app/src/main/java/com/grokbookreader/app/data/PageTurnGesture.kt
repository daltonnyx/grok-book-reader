package com.grokbookreader.app.data

enum class PageTurnDirection {
    FORWARD,
    BACKWARD,
}

enum class PageTurnGesture(val label: String) {
    SWIPE_LEFT("Swipe Left"),
    TAP_RIGHT_EDGE("Tap Right Edge"),
    SCROLL_DOWN("Scroll Down"),
    SWIPE_RIGHT("Swipe Right"),
    TAP_LEFT_EDGE("Tap Left Edge"),
    ;

    fun inverse(): PageTurnGesture? = when (this) {
        SWIPE_LEFT -> SWIPE_RIGHT
        SWIPE_RIGHT -> SWIPE_LEFT
        TAP_RIGHT_EDGE -> TAP_LEFT_EDGE
        TAP_LEFT_EDGE -> TAP_RIGHT_EDGE
        SCROLL_DOWN -> null
    }

    fun spec(
        screenWidth: Int,
        screenHeight: Int,
        statusBarPx: Int,
        navBarPx: Int,
        direction: PageTurnDirection = PageTurnDirection.FORWARD,
    ): PageTurnSpec {
        val width = screenWidth.coerceAtLeast(1).toFloat()
        val height = screenHeight.coerceAtLeast(1).toFloat()
        val minY = (statusBarPx + 8).toFloat().coerceAtMost(height - 1f)
        val maxY = (height - navBarPx - 8).toFloat().coerceAtLeast(minY)
        fun y(fraction: Float): Float = (height * fraction).coerceIn(minY, maxY)
        fun x(fraction: Float): Float = (width * fraction).coerceIn(8f, width - 8f)
        if (direction == PageTurnDirection.BACKWARD && this == SCROLL_DOWN) {
            return PageTurnSpec(
                startX = x(0.50f),
                startY = y(0.25f),
                endX = x(0.50f),
                endY = y(0.75f),
                durationMs = 350L,
            )
        }
        val gesture = if (direction == PageTurnDirection.BACKWARD) inverse() ?: this else this
        return when (gesture) {
            SWIPE_LEFT -> PageTurnSpec(
                startX = x(0.86f),
                startY = y(0.52f),
                endX = x(0.14f),
                endY = y(0.52f),
                durationMs = 280L,
            )
            TAP_RIGHT_EDGE -> PageTurnSpec(
                startX = x(0.92f),
                startY = y(0.50f),
                endX = x(0.92f),
                endY = y(0.50f),
                durationMs = 60L,
            )
            SCROLL_DOWN -> PageTurnSpec(
                startX = x(0.50f),
                startY = y(0.75f),
                endX = x(0.50f),
                endY = y(0.25f),
                durationMs = 350L,
            )
            SWIPE_RIGHT -> PageTurnSpec(
                startX = x(0.14f),
                startY = y(0.52f),
                endX = x(0.86f),
                endY = y(0.52f),
                durationMs = 280L,
            )
            TAP_LEFT_EDGE -> PageTurnSpec(
                startX = x(0.08f),
                startY = y(0.50f),
                endX = x(0.08f),
                endY = y(0.50f),
                durationMs = 60L,
            )
        }
    }

    companion object {
        fun fromStored(name: String?): PageTurnGesture =
            entries.firstOrNull { it.name == name } ?: SWIPE_LEFT
    }
}

data class PageTurnSpec(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val durationMs: Long,
)
