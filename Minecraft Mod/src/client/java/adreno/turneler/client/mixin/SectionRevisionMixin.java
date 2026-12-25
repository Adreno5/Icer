package adreno.turneler.client.mixin;

import adreno.turneler.client.SectionRevision;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunkSection.class)
public abstract class SectionRevisionMixin implements SectionRevision {
    @Unique private int turneler$changes;

    @Override public int turneler$revision() { return turneler$changes; }

    @Inject(method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;", at = @At("RETURN"))
    private void turneler$onBlockChanged(int x, int y, int z, BlockState next, boolean lock, CallbackInfoReturnable<BlockState> ci) {
        if (next != ci.getReturnValue()) turneler$changes++;
    }

    @Inject(method = "read", at = @At("RETURN"))
    private void turneler$onSectionReceived(FriendlyByteBuf buf, CallbackInfo ci) {
        turneler$changes++;
    }
}
