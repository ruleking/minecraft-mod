package io.github.ruleking.looplegion.mixin;

import io.github.ruleking.looplegion.loop.LoopManager;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tells the loop about items the player throws, so a clone can throw them again. */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
	@Inject(method = "drop(Lnet/minecraft/world/item/ItemStack;ZLnet/minecraft/util/Prediction;)Lnet/minecraft/world/entity/item/ItemEntity;", at = @At("RETURN"))
	private void looplegion$afterDrop(
		final ItemStack itemStack, final boolean thrownFromHand, final Prediction prediction, final CallbackInfoReturnable<ItemEntity> cir
	) {
		ItemEntity dropped = cir.getReturnValue();
		if (thrownFromHand && dropped != null) {
			LoopManager.INSTANCE.onItemThrown((ServerPlayer)(Object)this, dropped.getItem());
		}
	}
}
