package adreno.turneler.client

import adreno.turneler.Turneler
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.minecraft.client.KeyMapping

object TurnelerClient : ClientModInitializer {
    lateinit var config: TurnelerConfig
        private set

    lateinit var pilot: BoatPilot
        private set

    private lateinit var configKey: KeyMapping

    override fun onInitializeClient() {
        config = TurnelerConfig.load()
        pilot = BoatPilot(config)
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            pilot.close()
            TurnelerHud.close()
        }
        configKey =
            KeyMappingHelper.registerKeyMapping(
                KeyMapping(
                    "key.turneler.config",
                    InputConstants.Type.KEYBOARD,
                    InputConstants.KEY_RSHIFT,
                    KeyMapping.Category.MISC,
                ),
            )

        ClientTickEvents.END_CLIENT_TICK.register { client ->
            while (configKey.consumeClick()) {
                if (client.gui.screen() == null) client.gui.setScreen(TurnelerConfigScreen(client, config))
            }
            pilot.tick(client)
        }

        LevelRenderEvents.BEFORE_GIZMOS.register {
            pilot.renderGizmos()
        }

        PictureInPictureRendererRegistry.register { BoatMapRenderer() }
        HudElementRegistry.addLast(Turneler.id("hud"), TurnelerHud)
    }
}
