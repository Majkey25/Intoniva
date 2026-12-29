package com.tuneitall.tuner.autoscroll

object AutoScrollOverlayPositioning {
    fun clampX(x: Int, screenWidth: Int, overlayWidth: Int, margin: Int): Int {
        val maxX = (screenWidth - overlayWidth - margin).coerceAtLeast(margin)
        return x.coerceIn(margin, maxX)
    }

    fun clampY(y: Int, screenHeight: Int, overlayHeight: Int, margin: Int): Int {
        val maxY = (screenHeight - overlayHeight - margin).coerceAtLeast(margin)
        return y.coerceIn(margin, maxY)
    }

    fun snapToEdge(x: Int, screenWidth: Int, width: Int): Int =
        if (x + width / 2 < screenWidth / 2) 0 else (screenWidth - width).coerceAtLeast(0)

    // Allow some vertical drift when moving an already horizontal row along the top.
    fun dockAtTop(y: Int, margin: Int, snapDistance: Int, horizontal: Boolean): Boolean =
        y <= margin + if (horizontal) 2 * snapDistance else snapDistance

    // Keep a newly undocked column outside the row's snap zone on the next sideways drag.
    fun columnY(centerY: Int, screenHeight: Int, height: Int, margin: Int, snapDistance: Int): Int =
        clampY(maxOf(centerY - height / 2, margin + snapDistance + 1), screenHeight, height, margin)

    fun insideDismissTarget(dx: Float, dy: Float, radius: Float): Boolean =
        dx * dx + dy * dy <= radius * radius
}
