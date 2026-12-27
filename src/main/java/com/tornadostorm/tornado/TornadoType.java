package com.tornadostorm.tornado;

import net.minecraft.util.RandomSource;

import java.util.Locale;

/**
 * Distinct meteorological tornado funnel morphologies supported in Tornado Storm v5.0.0.
 */
public enum TornadoType {
    ROPE(0, "rope", "Corda", 0.46F, 0.68F, 1.85F, 0.82F, 0),
    CONE(1, "cone", "Cone", 1.00F, 1.04F, 1.00F, 1.00F, 0),
    STOVEPIPE(2, "stovepipe", "Tubo", 1.38F, 0.94F, 0.52F, 1.08F, 0),
    WEDGE(3, "wedge", "Wedge", 2.15F, 1.62F, 0.34F, 1.28F, 0),
    MULTI_VORTEX(4, "multivortex", "Multi-Vórtice", 1.65F, 1.42F, 0.60F, 1.22F, 4);

    public final int id;
    public final String code;
    public final String label;
    public final float baseRadiusMult;
    public final float topRadiusMult;
    public final float swayMult;
    public final float pullRadiusMult;
    public final int subVortexCount;

    TornadoType(
            int id,
            String code,
            String label,
            float baseRadiusMult,
            float topRadiusMult,
            float swayMult,
            float pullRadiusMult,
            int subVortexCount
    ) {
        this.id = id;
        this.code = code;
        this.label = label;
        this.baseRadiusMult = baseRadiusMult;
        this.topRadiusMult = topRadiusMult;
        this.swayMult = swayMult;
        this.pullRadiusMult = pullRadiusMult;
        this.subVortexCount = subVortexCount;
    }

    public static TornadoType byId(int id) {
        TornadoType[] vals = values();
        if (id < 0) return vals[0];
        if (id >= vals.length) return vals[vals.length - 1];
        return vals[id];
    }

    public static TornadoType parse(String s) {
        if (s == null) return null;
        String clean = s.trim().toLowerCase(Locale.ROOT)
                .replace("_", "")
                .replace("-", "")
                .replace("ó", "o");
        return switch (clean) {
            case "0", "rope", "corda" -> ROPE;
            case "1", "cone" -> CONE;
            case "2", "stovepipe", "tubo", "pipe" -> STOVEPIPE;
            case "3", "wedge", "cunha" -> WEDGE;
            case "4", "multivortex", "multivortice", "multi" -> MULTI_VORTEX;
            default -> null;
        };
    }

    /**
     * Chooses a meteorologically realistic default morphology for a given EF scale.
     */
    public static TornadoType defaultForScale(TornadoScale scale, RandomSource rand) {
        if (scale == null) return CONE;
        float r = rand != null ? rand.nextFloat() : 0.35F;
        return switch (scale) {
            case EF0 -> ROPE;
            case EF1 -> r < 0.55F ? ROPE : CONE;
            case EF2 -> r < 0.62F ? CONE : STOVEPIPE;
            case EF3 -> {
                if (r < 0.42F) yield CONE;
                if (r < 0.76F) yield STOVEPIPE;
                yield MULTI_VORTEX;
            }
            case EF4 -> {
                if (r < 0.45F) yield WEDGE;
                if (r < 0.80F) yield MULTI_VORTEX;
                yield STOVEPIPE;
            }
            case EF5 -> r < 0.56F ? WEDGE : MULTI_VORTEX;
        };
    }
}
