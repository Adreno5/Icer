package adreno.turneler.navigation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class IcerRegressionTest {
    @Test fun representativeTileTracksFinishOnBothIceFrictions() {
        val results = NavigationHarness.replay()
        NavigationHarness.write("icer-regression.csv", results)
        assertEquals(6, results.size)
        assertAll(results.map { r -> org.junit.jupiter.api.function.Executable {
            assertTrue(r.passed, "$r")
        } })
    }
}
