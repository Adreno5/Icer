package adreno.turneler.client

import adreno.turneler.navigation.*
import com.google.gson.Gson
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TurnelerConfigTest {
    @Test fun minimapDefaultsOnAndPersistsIndependentlyOfWorldLinesAndHudVisibility() {
        assertTrue(TurnelerConfig().showMinimap)
        assertTrue(TurnelerConfig.fromJson("""{"showPrediction":false,"hudHidden":true}""").showMinimap)
        for (show in listOf(false, true)) {
            val config = TurnelerConfig.fromJson("""{"showMinimap":$show,"showRoute":${!show},"hudHidden":true}""")
            assertEquals(show, config.showMinimap)
            assertEquals(!show, config.showRoute)
            assertTrue(config.hudHidden)
            val saved = Gson().toJson(config)
            assertTrue(saved.contains("\"showMinimap\":$show"))
            assertEquals(config, TurnelerConfig.fromJson(saved))
        }
    }

    @Test fun invalidMinimapValueKeepsOtherPreferences() {
        for (bad in listOf("null", "0", "[]", "{}", "\"false\"", "\"broken\"")) {
            val config = TurnelerConfig.fromJson("""{"showMinimap":$bad,"enabled":false,
                "hudX":35,"hudHidden":true,"showPrediction":false,"parameters":{"bank_cost":2.5}}""")
            assertTrue(config.showMinimap)
            assertFalse(config.enabled)
            assertEquals(35, config.hudX)
            assertTrue(config.hudHidden)
            assertFalse(config.showRoute)
            assertEquals(2.5, config.parameters["bank_cost"])
        }
    }

    @Test fun oldModeAndOptionsAreRetiredWithoutLosingPlacementOrVisibility() {
        for (old in listOf("\"PREDICTION\"", "\"ICER\"", "42", "null", "{}")) {
            val config = TurnelerConfig.fromJson("""{"mode":$old,"enabled":false,"hudX":28,"hudY":46,
                "icerHorizon":60,"showPrediction":false,"parameters":{"prediction_start_ticks":10,"beam":16},
                "settingsView":{"page":"tuning","group":"预测控制","scrollPositions":{"tuning/预测控制":73}}}""")
            assertFalse(config.enabled)
            assertFalse(config.showRoute)
            assertEquals(60, config.icerHorizon)
            assertEquals(28, config.hudX)
            assertEquals(46, config.hudY)
            assertNull(config.settingsView.group)
            assertEquals("tuning", config.settingsView.page)
            assertEquals(IcerSettings.DEFAULT.toMap(), config.parameters)
            val saved = Gson().toJson(config)
            for (oldKey in listOf("prediction", "\"mode\"", "预测控制")) assertFalse(saved.contains(oldKey, true))
            assertEquals(config, TurnelerConfig.fromJson(saved))
        }
        assertTrue(TurnelerConfig.fromJson("""{"showRoute":true,"showPrediction":false}""").showRoute)
    }

    @Test fun corruptValuesDoNotDisableOtherControls() {
        val config = TurnelerConfig.fromJson("""{"hudX":-1,"icerHorizon":400,"enabled":false,
            "parameters":{"beam_width":9999,"spin_cost":"bad","plan_ticks":4.6,"plan_reuse":8,
            "bank_cost":2.5,"drift_cost":"NaN","unknown":3}}""")
        assertEquals(0, config.hudX)
        assertFalse(config.enabled)
        assertEquals(72, config.icerHorizon)
        assertEquals(72.0, config.parameters["beam_width"])
        assertEquals(5.0, config.parameters["plan_ticks"])
        assertEquals(5.0, config.parameters["plan_reuse"])
        assertEquals(2.5, config.parameters["bank_cost"])
        assertEquals(0.008, config.parameters["spin_cost"])
        assertEquals(1.4, config.parameters["drift_cost"])
        assertEquals(IcerParameter.entries.size, config.parameters.size)
        assertEquals(config, TurnelerConfig.fromJson(Gson().toJson(config)))
    }

    @Test fun settingsAreImmutableAndBounded() {
        val raw = mutableMapOf("beam_width" to 24.5, "bank_cost" to Double.POSITIVE_INFINITY)
        val settings = IcerSettings(raw)
        raw.clear()
        assertEquals(24, settings.int(IcerParameter.BEAM_WIDTH))
        assertEquals(8.0, settings[IcerParameter.BANK_COST])
        for (p in IcerParameter.entries) {
            assertEquals(p.default, IcerSettings.DEFAULT[p])
            assertEquals(p.minimum, p.sanitize(-1e50))
            assertEquals(p.maximum, p.sanitize(1e50))
            assertEquals(p.default, p.sanitize(Double.NaN))
        }
    }

    @Test fun independentScrollPositionsSurviveDefaultResetAndConfigRoundTrip() {
        val config = TurnelerConfig()
        val view = config.settingsView
        view.remember("tuning", null, 104)
        view.remember("tuning", "弯道制动", 312)
        view.remember("display", null, 156)
        config.parameters = IcerSettings.DEFAULT.toMap()
        val restored = TurnelerConfig.fromJson(Gson().toJson(config)).settingsView
        assertEquals("display", restored.page)
        assertEquals("弯道制动", restored.group)
        assertEquals(312, restored.scrollFor("tuning", "弯道制动"))
        assertEquals(104, restored.scrollFor("tuning", null))
        assertEquals(156, restored.scrollFor("display", null))
        val bad = TurnelerConfig.fromJson("""{"settingsView":{"page":"old","group":"bad",
           "scrollPositions":{"display":-50,"tuning":"bad","tuning/弯道制动":999999,"obsolete":42}}}""").settingsView
        assertEquals("drive", bad.page)
        assertNull(bad.group)
        assertEquals(0, bad.scrollFor("display", null))
        assertEquals(16384, bad.scrollFor("tuning", "弯道制动"))
        assertFalse(bad.scrollPositions.containsKey("obsolete"))
    }
}
