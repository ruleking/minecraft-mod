package io.github.ruleking.looplegion.mixin;

import io.github.ruleking.looplegion.loop.Clone;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Makes clones "click-through" on client and server: the crosshair ignores them and they do not
 * block building, so the player can mine and place blocks while standing inside a clone.
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {
	@Inject(method = "isPickable", at = @At("HEAD"), cancellable = true)
	private void looplegion$clonesAreNotPickable(final CallbackInfoReturnable<Boolean> cir) {
		if (Clone.isClone((LivingEntity)(Object)this)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "tick", at = @At("HEAD"))
	private void looplegion$clonesDoNotBlockBuilding(final CallbackInfo ci) {
		LivingEntity self = (LivingEntity)(Object)this;
		if (self.blocksBuilding && Clone.isClone(self)) {
			self.blocksBuilding = false;
		}
	}
}
