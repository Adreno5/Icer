package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/** Closed-loop Kotlin, not replay of Web actions. Rejected authored lines have an independent geometric witness. */
class CourseParityTest {
    @TestFactory fun releaseCourses(): List<DynamicTest> {
        val web = CourseReplay.expectations(); val names = CourseReplay.names
        assertEquals(35, names.size); assertEquals(web.keys, names.toSet())
        return names.map { name -> DynamicTest.dynamicTest(name) {
            val r = CourseReplay.drive(name); val expected = web.getValue(name)
            CourseReplay.verify(r, expected) // exact finish tick and SHA-256 of the whole key tape on supported routes
            if (r.finished) {
                // The real Mod uses fmul on the two thrust components; a complete ride need not be bitwise identical in position.
                assertEquals(expected.max, r.maxError, 1e-5); assertEquals(expected.rms, r.rms, 1e-5)
                assertEquals(expected.peak, r.peakSpeed, 1e-6)
                if (expected.entry != null) assertEquals(expected.entry, r.firstJoinSpeed!!, 1e-6)
            }
            if (name == "bend_mixed") assertTrue(r.mixedHullTicks > 0, "actually straddle blue and ordinary-retention tiles")
        } }
    }
}
