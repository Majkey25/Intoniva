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

    fun insideDismissTarget(dx: Float, dy: Float, radius: Float): Boolean =
        dx * dx + dy * dy <= radius * radius
}
