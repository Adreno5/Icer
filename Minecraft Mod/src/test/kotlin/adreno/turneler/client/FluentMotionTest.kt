package adreno.turneler.client

import adreno.turneler.navigation.Point2
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class FluentMotionTest {
    @Test fun aNewTrialIsDisplayedAsOneWholeReadingAtTheCrest() {
        val a = TrialDisplay("W", "全程压冰", "0.000 格")
        val b = TrialDisplay("W", "未通过", "1.020 格")
        val readout = Reveal(listOf(a))
        readout.step(listOf(b), 0.015, 0.05)
        assertEquals(a, readout.visible.single())
        readout.step(listOf(b), 0.015, 0.05)
        assertEquals(b, readout.visible.single())
        readout.step(listOf(a), 0.015, 0.05)
        assertEquals(a, readout.visible.single())
    }

    @Test fun counterSteeringCrossesNeutralAndPreservesForwardThrust() {
        val steering = KeyAxis('A', 'D')
        val throttle = KeyAxis('W', 'S')
        for (keys in listOf("WA", "WD", "SA", "SD", "")) {
            for (i in 1..10) {
                steering.step(keys, 0.005)
                throttle.step(keys, 0.005)
                assertEquals(0.0, steering.pressure('A') * steering.pressure('D'))
                assertEquals(0.0, throttle.pressure('W') * throttle.pressure('S'))
                if (keys == "WD") assertEquals(1.0, throttle.pressure('W'))
            }
            for (key in "WASD") {
                val axis = if (key in "WS") throttle else steering
                assertEquals(if (key in keys) 1.0 else 0.0, axis.pressure(key), 1e-12)
            }
        }
    }

    @Test fun anOldPlanMayStartBehindTheMovingBoatAndCrossTheEntireClearance() {
        val old = listOf(-6.0, -4.0, -4.0, -2.0, 2.0, 4.0).map { Point2(0.0, it) }
        assertEquals(3.75, visibleStart(old, 0.5, Point2.ZERO, 1.0), 1e-9)
        assertEquals(4.585, visibleStart(old, 0.5, Point2.ZERO, 3.17), 1e-9)
        assertEquals(5.0, visibleStart(old, 0.5, Point2(0.0, 4.0), 1.0))
    }

    @Test fun clippingNeverSkipsToAnAdjacentReturnLeg() {
        val line = listOf(Point2(2.0, -2.0), Point2(2.0, 3.0), Point2.ZERO, Point2(0.0, -5.0))
        assertEquals(0.1, visibleStart(line, 0.1, Point2.ZERO, 1.0))
        assertEquals(0.4, visibleStart(line, 0.4, Point2.ZERO, 2.0))
    }

    @Test fun theVisibleStrokeFollowsTheBoatAcrossVerticesAndStopsAtTheFirstExit() {
        val line = listOf(Point2.ZERO, Point2(0.0, 1.0), Point2(0.0, 3.0), Point2.ZERO)
        assertEquals(0.99, visibleStart(line, 0.0, Point2.ZERO, 0.99), 1e-9)
        assertEquals(1.0, visibleStart(line, 0.0, Point2.ZERO, 1.0))
        assertEquals(1.005, visibleStart(line, 0.0, Point2.ZERO, 1.01), 1e-9)
        assertEquals(1.5, visibleStart(line, 0.5, Point2(0.0, 1.0), 1.0))
        assertEquals(2.25, visibleStart(line, 2.25, Point2.ZERO, 1.0))
        assertEquals(3.0, visibleStart(line, 0.0, Point2.ZERO, 4.0))
    }

    @Test fun frameClockClampsLongGapsAndBadTimestamps() {
        val clock = FrameClock()
        assertEquals(0.0, clock.step(1L))
        assertEquals(0.01, clock.step(10_000_001L))
        assertEquals(0.035, clock.step(5_000_000_001L))
        assertEquals(0.0, clock.step(4_000_000_001L))
    }

    @Test fun selectionStretchesAndReversesWithoutResetting() {
        val phase = Phase()
        val first = phase.step(true, 0.025, 0.1)
        val second = phase.step(true, 0.025, 0.1)
        assertTrue(second > first)
        assertEquals(1.0, stretch(second))
        assertEquals(first, phase.step(false, 0.025, 0.1))
        assertEquals(0.0, phase.step(false, 0.025, 0.1))
    }

    @Test fun changingPagesAgainPreservesBothVisibleLayersUntilTheSeamCompletes() {
        val reveal = Reveal("drive")
        reveal.step("tuning", 0.05, 0.2)
        val split = reveal.fraction
        reveal.step("display", 0.05, 0.2)
        assertEquals("drive", reveal.current)
        assertEquals("tuning", reveal.incoming)
        assertTrue(reveal.fraction > split)
        reveal.step("drive", 0.05, 0.2)
        assertEquals(split, reveal.fraction)
        reveal.step("drive", 0.05, 0.2)
        assertNull(reveal.incoming)
        repeat(8) { reveal.step("display", 0.03, 0.2) }
        assertEquals("display", reveal.current)
        assertNull(reveal.incoming)
    }

    @Test fun scrollIsMonotoneAndIndependentOfFrameRate() {
        val slow = Follow(0.0)
        val fast = Follow(0.0)
        repeat(3) { slow.step(96.0, 1.0 / 30) }
        repeat(12) { fast.step(96.0, 1.0 / 120) }
        assertEquals(slow.value, fast.value, 1e-10)
        assertTrue(slow.value < 96)
        assertTrue(slow.step(0.0, 0.01) in 0.0..fast.value)
        repeat(100) { slow.step(0.0, 0.015) }
        assertEquals(0.0, slow.value)
    }
}
