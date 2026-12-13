package io.github.ruleking.hellomod;

import io.github.ruleking.hellomod.loop.LoopManager;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class HelloMod implements ModInitializer {
	public static final String MOD_ID = "hellomod";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		LoopManager.INSTANCE.register();
		LOGGER.info("Time loop ready");
	}
}
