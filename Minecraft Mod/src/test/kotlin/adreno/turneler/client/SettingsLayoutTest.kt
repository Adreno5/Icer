package adreno.turneler.client

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SettingsLayoutTest {
    @Test fun navigationNeverOverlapsTheScrollingListOrLeavesThePanel() {
        for (width in listOf(320, 360, 431, 432, 540, 640, 1920)) {
            for (height in listOf(180, 199, 200, 240, 360, 1080)) {
                val layout = SettingsLayout(width, height)
                with(layout) {
                    assertTrue(contentW >= 260)
                    assertTrue(viewport > 0)
                    assertTrue(viewportBottom < bottom && viewportTop > y)
                    assertTrue(inViewport(contentX.toDouble(), viewportTop.toDouble()))
                    assertFalse(inViewport(contentX.toDouble(), viewportBottom.toDouble()))
                    for (i in 0..2) {
                        assertTrue(navX(i) >= x && navX(i) + navW <= right)
                        assertTrue(navY(i) >= y && navY(i) + navH <= bottom)
                        if (compact) assertTrue(navY(i) >= viewportBottom)
                        else assertTrue(navX(i) + navW <= contentX)
                        if (i > 0) assertTrue(navX(i) >= navX(i - 1) + navW || navY(i) >= navY(i - 1) + navH)
                    }
                }
            }
        }
    }

    @Test fun windowResizePreservesReachabilityOfTheLastRowAndClampsOldOffsets() {
        val small = SettingsLayout(360, 240)
        val wide = SettingsLayout(640, 360)
        assertTrue(small.compact)
        assertFalse(wide.compact)
        val list = 4 * 50 + 3 * 2
        val old = small.maxScroll(list)
        assertTrue(old > 0)
        assertEquals(small.viewportBottom, small.viewportTop + list - old)
        assertEquals(0, old.coerceIn(0, wide.maxScroll(list)))
        assertEquals(wide.viewportBottom, wide.viewportTop + 750 - wide.maxScroll(750))
    }

    @Test fun compactDrivingControlsFitAboveTheBottomBarAtDoubleGuiScale() {
        for (width in listOf(320, 360, 427, 432, 640)) {
            for (height in 240..320) {
                val panel = SettingsLayout(width, height)
                val rows = panel.rowHeight(1, false) + 2 + panel.rowHeight(1, true)
                val total = rows + panel.heroHeight(rows) + 8
                assertEquals(0, panel.maxScroll(total), "window $width x $height")
                assertTrue(panel.supportingY + 9 <= panel.rowHeight(1, true) - panel.sliderInset - 10)
            }
        }
    }

    @Test fun drivingArtworkYieldsRoomToControlsBeforeScrolling() {
        val layout = SettingsLayout(480, 280)
        val body = 126
        val hero = layout.heroHeight(body)
        assertTrue(hero in 44..80)
        assertEquals(layout.viewport, hero + 8 + body)
        assertEquals(44, layout.heroHeight(300))
        assertEquals(80, layout.heroHeight(0))
    }
}
