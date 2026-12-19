package adreno.turneler.client.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Entity.class)
public interface WebContactAccessor {
    @Accessor("stuckSpeedMultiplier")
    Vec3 turneler$getStuckMultiplier();
}
