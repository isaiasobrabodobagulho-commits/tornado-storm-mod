package com.tornadostorm.client;

import net.minecraft.client.Minecraft;

/**
 * Client-only screen launcher bridge called via DistExecutor from common block/item classes
 * (WeatherRadarBlock and DopplerRadarItem) without leaking net.minecraft.client.* imports to dedicated servers.
 */
public final class ClientScreenHooks {

    private ClientScreenHooks() {}

    public static void openRadarScreen() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null && mc.player != null) {
            mc.setScreen(new DopplerRadarScreen());
        }
    }
}
