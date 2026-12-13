package io.github.ruleking.looplegion;

import io.github.ruleking.looplegion.loop.LoopManager;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LoopLegion implements ModInitializer {
	public static final String MOD_ID = "looplegion";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		LoopManager.INSTANCE.register();
		LOGGER.info("Time loop ready");
	}
}
