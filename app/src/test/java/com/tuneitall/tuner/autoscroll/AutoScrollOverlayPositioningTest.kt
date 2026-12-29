package com.tuneitall.tuner.autoscroll

import kotlin.test.Test
import kotlin.test.assertEquals

class AutoScrollOverlayPositioningTest {
    @Test
    fun `icons remain inside screen margins`() {
        assertEquals(12, AutoScrollOverlayPositioning.clampX(-40, 1_080, 240, 12))
        assertEquals(828, AutoScrollOverlayPositioning.clampX(1_000, 1_080, 240, 12))
        assertEquals(12, AutoScrollOverlayPositioning.clampY(-40, 1_920, 180, 12))
        assertEquals(1_728, AutoScrollOverlayPositioning.clampY(2_200, 1_920, 180, 12))
    }

    @Test
    fun `icons snap to the nearest edge even after rotation`() {
        assertEquals(0, AutoScrollOverlayPositioning.snapToEdge(100, 1_080, 52))
        assertEquals(1_028, AutoScrollOverlayPositioning.snapToEdge(700, 1_080, 52))
        assertEquals(0, AutoScrollOverlayPositioning.snapToEdge(700, 1_920, 52))
    }

    @Test
    fun `top edge forms a row that tolerates drift but undocks when pulled down`() {
        with(AutoScrollOverlayPositioning) {
            assertEquals(true, dockAtTop(-150, 12, 24, horizontal = false))
            assertEquals(true, dockAtTop(36, 12, 24, horizontal = false))
            assertEquals(false, dockAtTop(37, 12, 24, horizontal = false))
            assertEquals(true, dockAtTop(60, 12, 24, horizontal = true))
            assertEquals(false, dockAtTop(61, 12, 24, horizontal = true))
            val columnTop = columnY(61 + 56 / 2, 780, 180, 12, 24)
            assertEquals(false, dockAtTop(columnTop, 12, 24, horizontal = false))
            assertEquals(300, columnY(390, 780, 180, 12, 24))
            assertEquals(588, columnY(780, 780, 180, 12, 24))
        }
    }

    @Test
    fun `release must land in the circle and not just in its bounding box`() {
        with(AutoScrollOverlayPositioning) {
            assertEquals(true, insideDismissTarget(0f, 0f, 50f))
            assertEquals(true, insideDismissTarget(-30f, 40f, 50f))
            assertEquals(false, insideDismissTarget(30f, -41f, 50f))
            assertEquals(false, insideDismissTarget(0f, 51f, 50f))
        }
    }
}
