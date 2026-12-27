package com.tornadostorm.storm;

import net.minecraft.ChatFormatting;

import java.util.Locale;

/**
 * Convective storm cell lifecycle stages over a 20-minute (24,000 tick) cycle.
 */
public enum StormStage {
    CUMULUS(0, "cumulus", "Cumulus", 0.00F, 0.25F, ChatFormatting.WHITE),
    CUMULONIMBUS(1, "cumulonimbus", "Cumulonimbus", 0.25F, 0.55F, ChatFormatting.AQUA),
    SUPERCELL(2, "supercell", "Supercélula", 0.55F, 0.90F, ChatFormatting.DARK_PURPLE),
    DISSIPATING(3, "dissipating", "Dissipando", 0.90F, 1.00F, ChatFormatting.GRAY);

    public final int id;
    public final String code;
    public final String label;
    public final float startFraction;
    public final float endFraction;
    public final ChatFormatting color;

    StormStage(int id, String code, String label, float startFraction, float endFraction, ChatFormatting color) {
        this.id = id;
        this.code = code;
        this.label = label;
        this.startFraction = startFraction;
        this.endFraction = endFraction;
        this.color = color;
    }

    public static StormStage byId(int id) {
        StormStage[] vals = values();
        if (id < 0) return vals[0];
        if (id >= vals.length) return vals[vals.length - 1];
        return vals[id];
    }

    public static StormStage parse(String s) {
        if (s == null) return null;
        String clean = s.trim().toLowerCase(Locale.ROOT)
                .replace("_", "")
                .replace("-", "")
                .replace("é", "e");
        return switch (clean) {
            case "0", "cumulus", "cu" -> CUMULUS;
            case "1", "cumulonimbus", "cb", "storm", "tempestade" -> CUMULONIMBUS;
            case "2", "supercell", "supercelula", "sc" -> SUPERCELL;
            case "3", "dissipating", "dissipando", "decay" -> DISSIPATING;
            default -> null;
        };
    }

    public static StormStage fromLifecycle(float lifecycleProgress) {
        if (lifecycleProgress < CUMULUS.endFraction) return CUMULUS;
        if (lifecycleProgress < CUMULONIMBUS.endFraction) return CUMULONIMBUS;
        if (lifecycleProgress < SUPERCELL.endFraction) return SUPERCELL;
        return DISSIPATING;
    }
}
