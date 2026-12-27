package com.tornadostorm.tornado;

import net.minecraft.ChatFormatting;
import net.minecraft.util.Mth;

/**
 * Enhanced Fujita Scale (EF0 - EF5) definitions with unified funnel geometry,
 * natural storm coloration, wind physics, and block destruction tiers.
 */
public enum TornadoScale {
    EF0(
            0, "EF0", "Leve (Gale)", "105–137 km/h", ChatFormatting.AQUA,
            0.70f, 4.2f, 30.0f, 13.0f, 1.55f,
            0.84f, 0.87f, 0.91f, 0.66f,
            0.70f, 0.64f, 0.56f, 0.42f,
            10.5f, 0.065f, 0.085f, 0.035f, 0.055f,
            0.25f, 1, 8, 0.0f, 1.35f
    ),
    EF1(
            1, "EF1", "Moderado", "138–177 km/h", ChatFormatting.GREEN,
            1.30f, 6.6f, 38.0f, 18.0f, 1.70f,
            0.76f, 0.80f, 0.85f, 0.76f,
            0.64f, 0.58f, 0.50f, 0.54f,
            15.0f, 0.105f, 0.130f, 0.068f, 0.070f,
            0.75f, 2, 14, 0.0f, 1.15f
    ),
    EF2(
            2, "EF2", "Significativo", "178–217 km/h", ChatFormatting.YELLOW,
            2.15f, 9.8f, 48.0f, 25.0f, 1.40f,
            0.64f, 0.68f, 0.74f, 0.84f,
            0.55f, 0.49f, 0.43f, 0.64f,
            20.0f, 0.150f, 0.185f, 0.105f, 0.085f,
            2.10f, 3, 22, 0.002f, 1.00f
    ),
    EF3(
            3, "EF3", "Severo", "218–266 km/h", ChatFormatting.GOLD,
            3.25f, 13.8f, 60.0f, 35.0f, 1.15f,
            0.52f, 0.56f, 0.62f, 0.90f,
            0.47f, 0.42f, 0.37f, 0.74f,
            26.5f, 0.210f, 0.245f, 0.145f, 0.100f,
            3.60f, 4, 30, 0.006f, 0.88f
    ),
    EF4(
            4, "EF4", "Devastador", "267–322 km/h", ChatFormatting.RED,
            4.80f, 18.8f, 72.0f, 46.0f, 0.88f,
            0.41f, 0.45f, 0.51f, 0.94f,
            0.40f, 0.36f, 0.32f, 0.82f,
            34.0f, 0.285f, 0.320f, 0.195f, 0.115f,
            6.00f, 6, 40, 0.014f, 0.76f
    ),
    EF5(
            5, "EF5", "Catastrófico", "> 322 km/h", ChatFormatting.LIGHT_PURPLE,
            6.80f, 24.5f, 86.0f, 60.0f, 0.68f,
            0.33f, 0.36f, 0.42f, 0.97f,
            0.34f, 0.31f, 0.28f, 0.88f,
            44.0f, 0.370f, 0.410f, 0.250f, 0.130f,
            25.00f, 9, 52, 0.028f, 0.65f
    );

    public final int level;
    public final String code;
    public final String label;
    public final String windSpeed;
    public final ChatFormatting color;

    // Visual funnel geometry
    public final float baseRadius;
    public final float topRadius;
    public final float height;
    public final float wallCloudRadius;
    public final float swayAmplitude;

    // Funnel cloud color
    public final float red;
    public final float green;
    public final float blue;
    public final float alpha;

    // Base debris cloud tint
    public final float debrisRed;
    public final float debrisGreen;
    public final float debrisBlue;
    public final float debrisAlpha;

    // Physics
    public final float pullRadius;
    public final float pullStrength;
    public final float swirlStrength;
    public final float liftStrength;
    public final float moveSpeed;

    // Destruction & storm effects
    public final float maxDestroySpeed;
    public final int blocksPerTick;
    public final int idealDebrisCount;
    public final float lightningChance;
    public final float soundPitch;

    TornadoScale(
            int level, String code, String label, String windSpeed, ChatFormatting color,
            float baseRadius, float topRadius, float height, float wallCloudRadius, float swayAmplitude,
            float red, float green, float blue, float alpha,
            float debrisRed, float debrisGreen, float debrisBlue, float debrisAlpha,
            float pullRadius, float pullStrength, float swirlStrength, float liftStrength, float moveSpeed,
            float maxDestroySpeed, int blocksPerTick, int idealDebrisCount, float lightningChance, float soundPitch
    ) {
        this.level = level;
        this.code = code;
        this.label = label;
        this.windSpeed = windSpeed;
        this.color = color;
        this.baseRadius = baseRadius;
        this.topRadius = topRadius;
        this.height = height;
        this.wallCloudRadius = wallCloudRadius;
        this.swayAmplitude = swayAmplitude;
        this.red = red;
        this.green = green;
        this.blue = blue;
        this.alpha = alpha;
        this.debrisRed = debrisRed;
        this.debrisGreen = debrisGreen;
        this.debrisBlue = debrisBlue;
        this.debrisAlpha = debrisAlpha;
        this.pullRadius = pullRadius;
        this.pullStrength = pullStrength;
        this.swirlStrength = swirlStrength;
        this.liftStrength = liftStrength;
        this.moveSpeed = moveSpeed;
        this.maxDestroySpeed = maxDestroySpeed;
        this.blocksPerTick = blocksPerTick;
        this.idealDebrisCount = idealDebrisCount;
        this.lightningChance = lightningChance;
        this.soundPitch = soundPitch;
    }

    /**
     * Unified organic funnel radius profile shared by both physics and renderer.
     * Sweeps smoothly from ground contact up into an inverted-trumpet collar entering the wall cloud.
     */
    public float getFunnelRadiusAt(float t) {
        float clamped = Mth.clamp(t, 0.0F, 1.0F);
        double power = this.level >= 4 ? 1.28 : (this.level >= 2 ? 1.48 : 1.62);
        float coreCurve = (float) Math.pow(clamped, power);
        float baseToTop = Mth.lerp(coreCurve, this.baseRadius, this.topRadius);

        // Organic inverted-bell / trumpet collar flare in the upper 35% merging into the wall cloud
        float flareT = Mth.clamp((clamped - 0.62F) / 0.38F, 0.0F, 1.0F);
        float smoothFlare = flareT * flareT * (3.0F - 2.0F * flareT);
        float collarBonus = this.topRadius * 0.45F * smoothFlare * smoothFlare;

        // Subtle base ground-contact flare for realistic touchdown suction skirt
        float footT = Mth.clamp((0.12F - clamped) / 0.12F, 0.0F, 1.0F);
        float footBonus = this.baseRadius * 0.16F * footT * footT;

        return baseToTop + collarBonus + footBonus;
    }

    /**
     * Morphology-aware funnel radius profile shared between physics and renderer.
     */
    public float getFunnelRadiusAt(float t, TornadoType type) {
        if (type == null || type == TornadoType.CONE) {
            return getFunnelRadiusAt(t);
        }
        float clamped = Mth.clamp(t, 0.0F, 1.0F);
        float baseR = this.baseRadius * type.baseRadiusMult;
        float topR = this.topRadius * type.topRadiusMult;

        return switch (type) {
            case ROPE -> {
                float core = Mth.lerp((float) Math.pow(clamped, 2.2), baseR, topR);
                float collarT = Mth.clamp((clamped - 0.72F) / 0.28F, 0.0F, 1.0F);
                float collar = topR * 0.55F * collarT * collarT;
                yield core + collar;
            }
            case STOVEPIPE -> {
                // Thick, nearly cylindrical column widening smoothly near the wall cloud
                float core = Mth.lerp((float) Math.pow(clamped, 1.05), baseR, Math.max(baseR * 1.18F, topR));
                float collarT = Mth.clamp((clamped - 0.68F) / 0.32F, 0.0F, 1.0F);
                float collar = topR * 0.38F * collarT * collarT;
                yield core + collar;
            }
            case WEDGE -> {
                // Massive wall-like funnel nearly as wide at the ground as at cloud base
                float core = Mth.lerp((float) Math.pow(clamped, 0.85), baseR, Math.max(baseR * 1.15F, topR));
                float collarT = Mth.clamp((clamped - 0.60F) / 0.40F, 0.0F, 1.0F);
                float smoothFlare = collarT * collarT * (3.0F - 2.0F * collarT);
                float footT = Mth.clamp((0.18F - clamped) / 0.18F, 0.0F, 1.0F);
                yield core + topR * 0.32F * smoothFlare + baseR * 0.12F * footT * footT;
            }
            case MULTI_VORTEX -> {
                float core = Mth.lerp((float) Math.pow(clamped, 1.15), baseR, Math.max(baseR * 1.22F, topR));
                float collarT = Mth.clamp((clamped - 0.62F) / 0.38F, 0.0F, 1.0F);
                float smoothFlare = collarT * collarT * (3.0F - 2.0F * collarT);
                yield core + topR * 0.40F * smoothFlare;
            }
            default -> getFunnelRadiusAt(clamped);
        };
    }

    public static TornadoScale byLevel(int level) {
        TornadoScale[] vals = values();
        if (level < 0) return vals[0];
        if (level >= vals.length) return vals[vals.length - 1];
        return vals[level];
    }

    public static TornadoScale parse(String input) {
        if (input == null) return null;
        String clean = input.trim().toUpperCase();
        for (TornadoScale s : values()) {
            if (s.code.equals(clean) || String.valueOf(s.level).equals(clean)) {
                return s;
            }
        }
        return null;
    }
}
