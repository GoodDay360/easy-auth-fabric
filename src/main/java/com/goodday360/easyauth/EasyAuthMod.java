package com.goodday360.easyauth;

import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EasyAuthMod implements ModInitializer {
    public static final String MOD_ID = "easy_auth";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        LOGGER.info("Easy Auth loaded");
    }
}
