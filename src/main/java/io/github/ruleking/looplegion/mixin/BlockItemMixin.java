package io.github.ruleking.looplegion.mixin;

import io.github.ruleking.looplegion.loop.Clone;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A clone places its block even when a player, a mob or another clone stands in the way. Without
 * this the clone would skip the block, and everything it builds on top of it would go wrong.
 */
@Mixin(BlockItem.class)
public abstract class BlockItemMixin {
	@Shadow
	protected abstract boolean mustSurvive();

	@Inject(method = "canPlace", at = @At("RETURN"), cancellable = true)
	private void looplegion$placeThroughEntities(final BlockPlaceContext context, final BlockState state, final CallbackInfoReturnable<Boolean> cir) {
		if (!cir.getReturnValue() && Clone.isActing() && (!this.mustSurvive() || state.canSurvive(context.getLevel(), context.getClickedPos()))) {
			cir.setReturnValue(true);
		}
	}
}
