package adreno.turneler.navigation

import kotlin.math.abs
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class IcePreferenceTest {
    private val boat = BoatState(Point2(.5, .5), Point2.ZERO, .0, .0)
    private fun map(sign: Int, stop: Int = 108, start: Int = 5) =
        IceTerrain.Builder(-9..9, -9..110).apply {
            for (x in -6..6) for (z in -6..108) {
                val blue = x * sign in 1..4 && z in start..stop
                if (z <= stop || x * sign < 1) floor(x, z, true, if (blue) .989f else .98f)
            }
        }.build()

    @Test fun fasterParallelIceWinsAndTheRealHullGetsThere() {
        for (sign in listOf(-1, 1)) for (settings in listOf(IcerSettings.DEFAULT,
            IcerSettings(mapOf("ice_preference" to 60.0)))) {
            val terrain = map(sign)
            val pilot = LocalPilot()
            var state = boat
            for (tick in 0..100) {
                val measured = IcerPhysics.damp(state, terrain.friction(state.position))
                val keys = pilot.next(measured, terrain, settings, 64, tick.toLong(), false)
                if (tick == 0) assertTrue(pilot.route!!.points.last().let { terrain.friction(it) > .988 })
                state = IcerPhysics.resolve(measured, keys, terrain)!!
                if (state.position.z > 32) break
            }
            assertTrue(state.position.z > 32 && terrain.friction(state.position) > .988, state.toString())
        }
    }

    @Test fun noSwervingForAShortPatchDeadEndOrDisabledPreference() {
        val paths = IcerPathGenerator()
        for (side in listOf(-1, 1)) {
            val road = map(side)
            val off = IcerSettings(mapOf("ice_preference" to 0.0))
            for ((terrain, settings) in listOf(road to off, map(side, 24) to IcerSettings.DEFAULT,
                map(side, 24) to IcerSettings(mapOf("ice_preference" to 60.0)),
                map(side, start = 63) to IcerSettings(mapOf("ice_preference" to 60.0)),
                map(side, start = 63) to IcerSettings.DEFAULT)) {
                val r = paths.generate(boat, terrain, null, 64.0, settings)!!
                assertTrue(r.points.all { abs(it.x - .5) < .01 }) {
                    "side=$side preference=${settings[IcerParameter.ICE_PREFERENCE]} end=${r.points.last()}"
                }
                assertTrue(r.points.last().z > 63)
            }
        }
    }

    @Test fun aDirtBankDoesNotCreateAnExtraGradeOfIce() {
        for (ice in listOf(.98f, .989f)) {
            val terrain = IceTerrain.Builder(-5..5, -5..70).apply {
                for (z in -5..70) {
                    floor(0, z, true, ice)
                    floor(1, z, false, .6f)
                }
            }.build()
            assertFalse(terrain.hasFasterIce)
            assertTrue(terrain.friction(boat.position) < ice)
        }
    }
}
