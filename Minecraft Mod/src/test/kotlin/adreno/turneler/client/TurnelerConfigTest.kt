package adreno.turneler.client

import adreno.turneler.navigation.IcerParameter
import com.google.gson.GsonBuilder
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TurnelerConfigTest {
    @Test fun legacyModesDisappearWhileUserSettingsSurvive() {
        val config = TurnelerConfig.fromJson("""{"mode":"JEV","enabled":false,"icerHorizon":60,
            "hudX":36,"showPrediction":false,"jevRays":32}""")
        assertFalse(config.enabled)
        assertFalse(config.showPrediction)
        assertEquals(60, config.icerHorizon)
        assertEquals(36, config.hudX)
        assertEquals(IcerParameter.entries.size, config.parameters.size)
        val saved = GsonBuilder().create().toJson(config)
        assertFalse(saved.contains("mode"))
        assertFalse(saved.contains("jevRays"))
        assertEquals(config, TurnelerConfig.fromJson(saved))
    }

    @Test fun malformedIndividualParametersFallBackWithoutLosingOtherSettings() {
        val config = TurnelerConfig.fromJson("""{"enabled":false,"parameters":{
            "history_spacing":"bad","beam":99999,"fine_step":3,"coarse_step":0.75,
            "rate_deadzone":1.2,"unknown":5}}""")
        assertFalse(config.enabled)
        assertEquals(1.0, config.parameters["history_spacing"])
        assertEquals(32.0, config.parameters["beam"])
        assertEquals(0.75, config.parameters["fine_step"])
        assertFalse("rate_deadzone" in config.parameters)
        assertFalse(config.parameters.containsKey("unknown"))
    }

    @Test fun obsoleteControllerParametersDisappearAndNewTuningRoundTrips() {
        val config = TurnelerConfig.fromJson("""{"enabled":false,"icerHorizon":60,"parameters":{
            "narrow_brake":0.95,"narrow_start":0.3,"narrow_band":0.25,"yaw_deadzone":0.5,
            "launch_speed":0.08,"launch_angle":45,"launch_thrust":0.01,
            "shortcut_weight":0.4,"reference_rate_limit":6.25,"free_feedback_width":2.5,
            "history_ticks":7.4,"safe_ticks":6.5,"min_route":12,"safe_distance":"bad","reverse_slow_period":5.1,"reverse_fast_period":7.4,"coast_brake_speed":"bad"}}""")
        assertFalse(config.enabled)
        assertEquals(60, config.icerHorizon)
        val saved = GsonBuilder().create().toJson(config)
        for (key in listOf("narrow_brake", "narrow_start", "narrow_band", "yaw_deadzone", "launch_speed",
            "launch_angle", "launch_thrust", "shortcut_weight", "reference_rate_limit", "free_feedback_width",
            "reverse_fast_period", "reverse_slow_period", "coast_brake_speed", "safe_ticks", "safe_distance", "min_route")) {
            assertFalse(key in config.parameters, key)
            assertFalse(saved.contains(key), key)
        }
        assertEquals(7.0, config.parameters["history_ticks"], "retained integer controls are normalized")
        assertEquals(setOf("coarse_step", "fine_step", "beam", "width_limit", "history_ticks", "history_spacing"), config.parameters.keys)
        assertEquals(config, TurnelerConfig.fromJson(GsonBuilder().create().toJson(config)))
    }

    @Test fun lastSectionAndIndependentScrollPositionsSurviveAConfigRoundTrip() {
        val config = TurnelerConfig()
        val view = config.settingsView
        view.remember("tuning", null, 104)
        view.remember("tuning", "路线历史", 312)
        view.remember("display", null, 156)
        // Visiting display retains the last tuning category, while each page keeps its own scroll.
        assertEquals("路线历史", view.group)
        view.remember("tuning", "路线历史", view.scrollFor("tuning", "路线历史"))
        val restored = TurnelerConfig.fromJson(GsonBuilder().create().toJson(config)).settingsView
        assertEquals("tuning", restored.page)
        assertEquals("路线历史", restored.group)
        assertEquals(312, restored.scrollFor("tuning", "路线历史"))
        assertEquals(104, restored.scrollFor("tuning", null))
        assertEquals(156, restored.scrollFor("display", null))
    }

    @Test fun obsoleteOrMalformedViewHistoryDoesNotResetDrivingSettings() {
        val config = TurnelerConfig.fromJson("""{"enabled":false,"icerHorizon":60,"settingsView":{
            "page":"removed-mode","group":"弯道制动","scrollPositions":{
                "display":-50,"tuning":"bad","tuning/安全预瞄":12,"tuning/弯道制动":100,"tuning/路线历史":999999,"obsolete":42}}}""")
        assertFalse(config.enabled)
        assertEquals(60, config.icerHorizon)
        assertEquals("drive", config.settingsView.page)
        assertNull(config.settingsView.group)
        assertFalse("tuning/弯道制动" in config.settingsView.scrollPositions)
        assertFalse("tuning/安全预瞄" in config.settingsView.scrollPositions)
        assertEquals(0, config.settingsView.scrollFor("display", null))
        assertEquals(16384, config.settingsView.scrollFor("tuning", "路线历史"))
        assertFalse(config.settingsView.scrollPositions.containsKey("obsolete"))
        assertEquals(SettingsViewState(), TurnelerConfig.fromJson("{}").settingsView)
    }

    @Test fun removedRouteScoringAndFittingKeysCannotReturnViaJsonOrTheScreenRegistry() {
        val removed = listOf("turn_range", "start_search", "section_search", "centre_shift", "guide_distance",
            "incumbent_distance", "travel_threshold", "margin_weight", "turn_weight", "shift_weight", "incumbent_weight",
            "smooth_passes", "anchor_stride", "smooth_room", "smooth_min", "smooth_max", "handle_scale")
        val pairs = removed.joinToString(",") { "\"$it\":1" }
        val config = TurnelerConfig.fromJson("""{"parameters":{$pairs,"history_ticks":7},"settingsView":{
            "page":"tuning","group":"曲线拟合","scrollPositions":{"display":18,"tuning/曲线拟合":120}}}""")
        assertEquals(7.0, config.parameters["history_ticks"])
        assertEquals(IcerParameter.entries.map { it.key }.toSet(), config.parameters.keys)
        assertTrue(removed.none { it in config.parameters })
        assertEquals("路线历史", config.settingsView.group)
        assertEquals(120, config.settingsView.scrollFor("tuning", "路线历史")); assertEquals(18, config.settingsView.scrollFor("display", null))
        assertEquals(config, TurnelerConfig.fromJson(GsonBuilder().create().toJson(config)))
    }
}
