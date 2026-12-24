package com.tornadostorm.config;

/**
 * Runtime performance and gameplay settings tuned for mobile (Helio G99 / MJ Launcher) and PC.
 */
public final class TornadoPerformance {

    public enum Quality {
        LOW("low", 14, 14, 18, 1),
        MEDIUM("medium", 22, 20, 38, 2),
        HIGH("high", 28, 24, 64, 3);

        public final String id;
        public final int radialSegments;
        public final int verticalLayers;
        public final int maxDebrisPerTornado;
        public final int particleMultiplier;

        Quality(String id, int radialSegments, int verticalLayers, int maxDebrisPerTornado, int particleMultiplier) {
            this.id = id;
            this.radialSegments = radialSegments;
            this.verticalLayers = verticalLayers;
            this.maxDebrisPerTornado = maxDebrisPerTornado;
            this.particleMultiplier = particleMultiplier;
        }

        public static Quality parseOrNull(String name) {
            if (name == null) return null;
            for (Quality q : values()) {
                if (q.id.equalsIgnoreCase(name)) {
                    return q;
                }
            }
            return null;
        }

        public static Quality byName(String name) {
            Quality parsed = parseOrNull(name);
            return parsed != null ? parsed : MEDIUM;
        }
    }

    // Default MEDIUM is tuned specifically for smooth FPS on MediaTek Helio G99
    private static volatile Quality quality = Quality.MEDIUM;
    private static volatile boolean griefingEnabled = true;
    private static volatile boolean effectsEnabled = true;
    private static volatile boolean chunkLoaderEnabled = true;
    private static volatile boolean customCloudsEnabled = true;

    private TornadoPerformance() {}

    public static Quality getQuality() {
        return quality;
    }

    public static void setQuality(Quality newQuality) {
        quality = newQuality != null ? newQuality : Quality.MEDIUM;
    }

    public static boolean isGriefingEnabled() {
        return griefingEnabled;
    }

    public static void setGriefingEnabled(boolean enabled) {
        griefingEnabled = enabled;
    }

    public static boolean isEffectsEnabled() {
        return effectsEnabled;
    }

    public static void setEffectsEnabled(boolean enabled) {
        effectsEnabled = enabled;
    }

    public static boolean isChunkLoaderEnabled() {
        return chunkLoaderEnabled;
    }

    public static void setChunkLoaderEnabled(boolean enabled) {
        chunkLoaderEnabled = enabled;
    }

    public static boolean isCustomCloudsEnabled() {
        return customCloudsEnabled;
    }

    public static void setCustomCloudsEnabled(boolean enabled) {
        customCloudsEnabled = enabled;
    }
}
