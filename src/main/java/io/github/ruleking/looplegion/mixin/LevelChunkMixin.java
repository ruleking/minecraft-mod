package io.github.ruleking.looplegion.mixin;

import io.github.ruleking.looplegion.loop.LoopManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tells the loop's world tracker about every block change, so the world can be reset. */
@Mixin(LevelChunk.class)
public abstract class LevelChunkMixin {
	@Shadow
	@Final
	private Level level;

	@Inject(method = "setBlockState", at = @At("HEAD"))
	private void looplegion$beforeSetBlockState(final BlockPos pos, final BlockState state, final int flags, final CallbackInfoReturnable<BlockState> cir) {
		if (this.level instanceof ServerLevel serverLevel) {
			LoopManager.INSTANCE.tracker().beforeChange(serverLevel, (LevelChunk)(Object)this, pos);
		}
	}
}
