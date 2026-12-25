package io.github.ruleking.looplegion.mixin;

import io.github.ruleking.looplegion.loop.LoopManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tells the loop about every entity that enters a server world, and whether it came from the save or is new. */
@Mixin(PersistentEntitySectionManager.class)
public abstract class PersistentEntitySectionManagerMixin {
	@Inject(method = "addEntity", at = @At("RETURN"))
	private void looplegion$entityAdded(final EntityAccess entity, final boolean loaded, final CallbackInfoReturnable<Boolean> cir) {
		if (cir.getReturnValue() && entity instanceof Entity added) {
			LoopManager.INSTANCE.entities().onAdded(added, loaded);
		}
	}
}
