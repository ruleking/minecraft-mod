package io.github.ruleking.hellomod.mixin;

import net.minecraft.world.entity.decoration.Mannequin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Mannequin.class)
public interface MannequinAccessor {
	@Invoker("setImmovable")
	void hellomod$setImmovable(boolean immovable);

	@Invoker("setHideDescription")
	void hellomod$setHideDescription(boolean hideDescription);
}
