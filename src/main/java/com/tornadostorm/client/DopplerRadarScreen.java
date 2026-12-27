package com.tornadostorm.client;

import com.tornadostorm.storm.StormStage;
import com.tornadostorm.tornado.TornadoScale;
import com.tornadostorm.tornado.TornadoType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Interactive Portable & Console NEXRAD Doppler Weather Radar UI (Tornado Storm v5.0.0).
 *
 * Mobile / GL4ES optimized:
 * - Batches ALL radar grid, range ring, and legend fills inside gfx.drawManaged(...) (1 draw call!)
 * - Caches the 48x48 reflectivity grid every 5 ticks (matching StormSyncPacket cadence)
 * - Scissors map overlays (MESO / EFx labels & target rings) cleanly inside the radar frame
 * - Responsive layout prevents any overlap with buttons on compact screens
 */
public class DopplerRadarScreen extends Screen {

    private static final int GRID_RES = 48;
    private static final float[] RANGES = {900.0F, 450.0F};
    private int rangeIndex = 0;

    private final float[] cachedGrid = new float[GRID_RES * GRID_RES];
    private long lastCacheBucket = Long.MIN_VALUE;
    private int lastCacheRangeIndex = -1;
    private double lastCacheX = Double.NaN;
    private double lastCacheZ = Double.NaN;

    private Button zoomButton;
    private Button closeButton;

    private static final class RadarEntry {
        final boolean isTornado;
        final double distance;
        final String title;
        final String detail;
        final int titleColor;
        final int detailColor;

        RadarEntry(boolean isTornado, double distance,
                   String title, String detail, int titleColor, int detailColor) {
            this.isTornado = isTornado;
            this.distance = distance;
            this.title = title;
            this.detail = detail;
            this.titleColor = titleColor;
            this.detailColor = detailColor;
        }
    }

    public DopplerRadarScreen() {
        super(Component.literal("Radar Doppler Meteorológico"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        super.init();
        int panelW = Math.min(392, this.width - 16);
        int panelH = Math.min(236, this.height - 16);
        int panelX = (this.width - panelW) / 2;
        int panelY = (this.height - panelH) / 2;

        int btnY = panelY + panelH - 23;
        int closeW = 48;
        int zoomW = Math.min(92, Math.max(70, panelW / 4));
        int closeX = panelX + panelW - closeW - 8;
        int zoomX = closeX - zoomW - 4;

        this.zoomButton = Button.builder(
                Component.literal("Alcance: " + (int) RANGES[rangeIndex] + "m"),
                btn -> {
                    rangeIndex = (rangeIndex + 1) % RANGES.length;
                    lastCacheRangeIndex = -1;
                    btn.setMessage(Component.literal("Alcance: " + (int) RANGES[rangeIndex] + "m"));
                }
        ).bounds(zoomX, btnY, zoomW, 18).build();

        this.closeButton = Button.builder(
                Component.literal("Fechar"),
                btn -> onClose()
        ).bounds(closeX, btnY, closeW, 18).build();

        this.addRenderableWidget(this.zoomButton);
        this.addRenderableWidget(this.closeButton);
    }

    @Override
    public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(gfx);

        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.level == null) {
            super.render(gfx, mouseX, mouseY, partialTick);
            return;
        }

        int panelW = Math.min(392, this.width - 16);
        int panelH = Math.min(236, this.height - 16);
        int panelX = (this.width - panelW) / 2;
        int panelY = (this.height - panelH) / 2;
        int btnY = panelY + panelH - 23;

        float worldRange = RANGES[rangeIndex];
        List<ClientStormTracker.TrackedStorm> storms = ClientStormTracker.getActiveStorms();
        List<ClientTornadoTracker.TrackedTornado> tornadoes = ClientTornadoTracker.getActiveTornadoes();

        int radarSize = Math.min(panelH - 40, Math.min(192, (panelW / 2) + 4));
        int cellPx = Math.max(2, radarSize / GRID_RES);
        radarSize = cellPx * GRID_RES;

        int mapX = panelX + 10;
        int mapY = panelY + 25;
        int midX = mapX + radarSize / 2;
        int midY = mapY + radarSize / 2;

        double centerX = Mth.lerp(partialTick, player.xOld, player.getX());
        double centerZ = Mth.lerp(partialTick, player.zOld, player.getZ());

        long gameTime = mc.level.getGameTime();
        long bucket = gameTime / 5L;
        boolean movedFar = Double.isNaN(lastCacheX)
                || Math.abs(centerX - lastCacheX) > 4.0
                || Math.abs(centerZ - lastCacheZ) > 4.0;
        if (lastCacheBucket != bucket || lastCacheRangeIndex != rangeIndex || movedFar) {
            lastCacheBucket = bucket;
            lastCacheRangeIndex = rangeIndex;
            lastCacheX = centerX;
            lastCacheZ = centerZ;
            for (int gz = 0; gz < GRID_RES; gz++) {
                float nz = ((gz + 0.5F) / (float) GRID_RES) * 2.0F - 1.0F;
                double wz = centerZ + nz * worldRange;
                int row = gz * GRID_RES;
                for (int gx = 0; gx < GRID_RES; gx++) {
                    float nx = ((gx + 0.5F) / (float) GRID_RES) * 2.0F - 1.0F;
                    double wx = centerX + nx * worldRange;
                    cachedGrid[row + gx] = WeatherRadarRenderer.sampleReflectivity(wx, wz, storms, tornadoes, 1.0F);
                }
            }
        }

        float time = (float) ((gameTime % 24000L) + partialTick);
        float sweepAngle = (time * 0.065F) % Mth.TWO_PI;
        float pulse = 0.5F + 0.5F * Mth.sin(time * 0.34F);

        int sideX = mapX + radarSize + 10;
        int sideW = panelX + panelW - sideX - 8;
        int barY = mapY + 11;
        int barH = 8;

        // Final local copies for lambda batching
        final int fRadarSize = radarSize;
        final int fCellPx = cellPx;
        final float yawRad = (player.getYRot() + 90.0F) * Mth.DEG_TO_RAD;
        final int lookX = midX + Math.round(Mth.cos(yawRad) * 7.0F);
        final int lookY = midY + Math.round(Mth.sin(yawRad) * 7.0F);

        // === BATCHED DRAW PASS: Collapse ~2,000 gfx.fill() quads into ONE GPU batch (Helio G99 / GL4ES!) ===
        gfx.drawManaged(() -> {
            // Outer copper-steel frame & panel backdrop
            gfx.fill(panelX - 2, panelY - 2, panelX + panelW + 2, panelY + panelH + 2, 0xFF8C4930);
            gfx.fill(panelX - 1, panelY - 1, panelX + panelW + 1, panelY + panelH + 1, 0xFF3A2018);
            gfx.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xF210151C);

            // Header bar
            gfx.fill(panelX, panelY, panelX + panelW, panelY + 18, 0xFF1A222D);
            gfx.fill(panelX, panelY + 18, panelX + panelW, panelY + 19, 0xFF385060);

            // Radar bezel & black backdrop
            gfx.fill(mapX - 2, mapY - 2, mapX + fRadarSize + 2, mapY + fRadarSize + 2, 0xFF2B3A42);
            gfx.fill(mapX, mapY, mapX + fRadarSize, mapY + fRadarSize, 0xFF06090D);

            // 48x48 NEXRAD Doppler Reflectivity Grid
            for (int gz = 0; gz < GRID_RES; gz++) {
                float nz = ((gz + 0.5F) / (float) GRID_RES) * 2.0F - 1.0F;
                int py0 = mapY + gz * fCellPx;
                int row = gz * GRID_RES;

                for (int gx = 0; gx < GRID_RES; gx++) {
                    float nx = ((gx + 0.5F) / (float) GRID_RES) * 2.0F - 1.0F;
                    int px0 = mapX + gx * fCellPx;
                    float ref = cachedGrid[row + gx];

                    float pixAng = (float) Math.atan2(nz, nx);
                    if (pixAng < 0.0F) pixAng += Mth.TWO_PI;
                    float angDiff = sweepAngle - pixAng;
                    if (angDiff < 0.0F) angDiff += Mth.TWO_PI;
                    float sweepGlow = angDiff < 0.38F ? (1.0F - angDiff / 0.38F) : 0.0F;

                    if (ref >= 0.12F) {
                        int rgb = WeatherRadarRenderer.reflectivityToColor(ref);
                        if (sweepGlow > 0.05F) {
                            int r = Math.min(255, ((rgb >> 16) & 0xFF) + (int) (sweepGlow * 30));
                            int g = Math.min(255, ((rgb >> 8) & 0xFF) + (int) (sweepGlow * 45));
                            int b = Math.min(255, (rgb & 0xFF) + (int) (sweepGlow * 20));
                            rgb = (r << 16) | (g << 8) | b;
                        }
                        gfx.fill(px0, py0, px0 + fCellPx, py0 + fCellPx, 0xFF000000 | rgb);
                    } else if (sweepGlow > 0.04F) {
                        int g = Math.min(255, 16 + (int) (sweepGlow * 64));
                        int b = Math.min(255, 18 + (int) (sweepGlow * 28));
                        gfx.fill(px0, py0, px0 + fCellPx, py0 + fCellPx, 0xFF000000 | (8 << 16) | (g << 8) | b);
                    } else if (((gx * 37 + gz * 17) & 15) == 0) {
                        gfx.fill(px0, py0, px0 + fCellPx, py0 + fCellPx, 0xFF0E1318);
                    }
                }
            }

            // Grid crosshairs & concentric range rings
            gfx.fill(midX, mapY, midX + 1, mapY + fRadarSize, 0x38328848);
            gfx.fill(mapX, midY, mapX + fRadarSize, midY + 1, 0x38328848);
            drawCircleOutline(gfx, midX, midY, fRadarSize / 4, 0x4838A858);
            drawCircleOutline(gfx, midX, midY, fRadarSize / 2 - 2, 0x5838A858);

            // Player center marker & heading dot
            gfx.fill(midX - 2, midY - 2, midX + 3, midY + 3, 0xFF40FF78);
            gfx.fill(lookX - 1, lookY - 1, lookX + 2, lookY + 2, 0xFFD0FFE0);

            // dBZ Color Legend Bar & Sidebar Divider
            int steps = Math.max(16, sideW);
            for (int s = 0; s < steps; s++) {
                float ref = 0.12F + (s / (float) steps) * 0.88F;
                int col = 0xFF000000 | WeatherRadarRenderer.reflectivityToColor(ref);
                gfx.fill(sideX + s, barY, sideX + s + 1, barY + barH, col);
            }
            gfx.fill(sideX, barY + barH + 16, sideX + sideW, barY + barH + 17, 0xFF2E4050);
        });

        // Header title
        gfx.drawString(this.font, "RADAR DOPPLER NEXRAD — TORNADO STORM v5.0", panelX + 8, panelY + 5, 0xFF7CF59A, false);

        // === SCISSORED MAP OVERLAYS (prevents MESO / EFx tags from leaking outside radar border!) ===
        gfx.enableScissor(mapX, mapY, mapX + radarSize, mapY + radarSize);

        gfx.drawString(this.font, "N", midX - 2, mapY + 3, 0xFF7CF59A, false);
        gfx.drawString(this.font, "S", midX - 2, mapY + radarSize - 10, 0xAA68B87E, false);
        gfx.drawString(this.font, "W", mapX + 3, midY - 4, 0xAA68B87E, false);
        gfx.drawString(this.font, "E", mapX + radarSize - 8, midY - 4, 0xAA68B87E, false);

        for (int i = 0; i < storms.size(); i++) {
            ClientStormTracker.TrackedStorm s = storms.get(i);
            if (s.getStage() != StormStage.SUPERCELL || s.hasTornado()) continue;
            float nx = (float) ((s.getInterpX(partialTick) - centerX) / worldRange);
            float nz = (float) ((s.getInterpZ(partialTick) - centerZ) / worldRange);
            if (Math.abs(nx) > 0.94F || Math.abs(nz) > 0.94F) continue;

            int sx = mapX + Math.round((nx + 1.0F) * 0.5F * radarSize);
            int sy = mapY + Math.round((nz + 1.0F) * 0.5F * radarSize);
            gfx.fill(sx - 2, sy - 2, sx + 3, sy + 3, 0xFFE65CFF);
            int labelX = (sx + 30 > mapX + radarSize) ? (sx - 28) : (sx + 4);
            gfx.drawString(this.font, "MESO", labelX, sy - 4, 0xFFF29CFF, true);
        }

        for (int i = 0; i < tornadoes.size(); i++) {
            ClientTornadoTracker.TrackedTornado t = tornadoes.get(i);
            float nx = (float) ((t.getInterpX(partialTick) - centerX) / worldRange);
            float nz = (float) ((t.getInterpZ(partialTick) - centerZ) / worldRange);
            if (Math.abs(nx) > 0.95F || Math.abs(nz) > 0.95F) continue;

            int tx = mapX + Math.round((nx + 1.0F) * 0.5F * radarSize);
            int ty = mapY + Math.round((nz + 1.0F) * 0.5F * radarSize);

            int ringCol = pulse > 0.5F ? 0xFFFF3838 : 0xFFFFAA38;
            drawCircleOutline(gfx, tx, ty, 5 + (int) (pulse * 2.0F), ringCol);
            gfx.fill(tx - 2, ty - 2, tx + 3, ty + 3, 0xFFFFFFFF);
            String tag = t.getScale().code;
            int labelX = (tx + 24 > mapX + radarSize) ? (tx - 22) : (tx + 6);
            gfx.drawString(this.font, tag, labelX, ty - 4, 0xFFFFFFFF, true);
        }

        gfx.disableScissor();

        // === RIGHT SIDEBAR TEXT & TELEMETRY LIST (strictly bounded above buttons!) ===
        gfx.drawString(this.font, "Refletividade (dBZ)", sideX, mapY, 0xFFBFD4E0, false);
        gfx.drawString(this.font, "20", sideX, barY + barH + 2, 0xFF5ADCF0, false);
        gfx.drawString(this.font, "45", sideX + sideW / 2 - 6, barY + barH + 2, 0xFFF8DC30, false);
        gfx.drawString(this.font, "70+ HOOK", sideX + Math.max(24, sideW - 46), barY + barH + 2, 0xFFF054FF, false);

        int curY = barY + barH + 21;
        int maxListBottom = btnY - 12;

        List<RadarEntry> entries = buildTelemetryList(centerX, centerZ, storms, tornadoes, partialTick);
        if (entries.isEmpty()) {
            gfx.drawString(this.font, "Céu limpo no alcance.", sideX, curY + 4, 0xFF7CA088, false);
            gfx.drawString(this.font, "Nenhuma célula ativa.", sideX, curY + 16, 0xFF607884, false);
        } else {
            int maxEntries = Math.max(0, (maxListBottom - curY) / 22);
            int shown = Math.min(entries.size(), maxEntries);
            for (int i = 0; i < shown; i++) {
                RadarEntry e = entries.get(i);
                int bg = e.isTornado ? 0x60401018 : 0x4518222C;
                gfx.fill(sideX, curY, sideX + sideW, curY + 20, bg);
                gfx.drawString(this.font, e.title, sideX + 3, curY + 2, e.titleColor, false);
                gfx.drawString(this.font, e.detail, sideX + 3, curY + 11, e.detailColor, false);
                curY += 22;
            }
            if (entries.size() > shown && curY + 8 <= btnY - 2) {
                gfx.drawString(this.font, "+" + (entries.size() - shown) + " células no horizonte", sideX + 2, curY, 0xFF7A94A6, false);
            }
        }

        // Compact footer strictly beneath the map (never collides with zoomButton!)
        String footer = "Anéis: " + (int) (worldRange * 0.5F) + "m/" + (int) worldRange + "m | Branco=Tornado";
        if (this.font.width(footer) > radarSize + 4) {
            footer = "Anéis: " + (int) (worldRange * 0.5F) + "m/" + (int) worldRange + "m";
        }
        gfx.drawString(this.font, footer, mapX, mapY + radarSize + 4, 0xFF8CA6B8, false);

        super.render(gfx, mouseX, mouseY, partialTick);
    }

    private static List<RadarEntry> buildTelemetryList(double px, double pz,
                                                       List<ClientStormTracker.TrackedStorm> storms,
                                                       List<ClientTornadoTracker.TrackedTornado> tornadoes,
                                                       float partialTick) {
        List<RadarEntry> list = new ArrayList<>();

        for (int i = 0; i < tornadoes.size(); i++) {
            ClientTornadoTracker.TrackedTornado t = tornadoes.get(i);
            double dx = t.getInterpX(partialTick) - px;
            double dz = t.getInterpZ(partialTick) - pz;
            double dist = Math.hypot(dx, dz);
            String dir = cardinalDirection(dx, dz);
            TornadoScale scale = t.getScale();
            TornadoType type = t.getTornadoType();
            int descPct = Math.round(Mth.clamp(t.getInterpDescent(partialTick), 0.0F, 1.0F) * 100.0F);
            String status = descPct >= 95 ? "EM SOLO" : ("Descendo " + descPct + "%");

            String title = "! TORNADO " + scale.code + " (" + type.label + ")";
            String detail = String.format("%dm %s | %s", Math.round(dist), dir, status);
            list.add(new RadarEntry(true, dist, title, detail, 0xFFFF6666, 0xFFFFD8A8));
        }

        for (int i = 0; i < storms.size(); i++) {
            ClientStormTracker.TrackedStorm s = storms.get(i);
            double dx = s.getInterpX(partialTick) - px;
            double dz = s.getInterpZ(partialTick) - pz;
            double dist = Math.hypot(dx, dz);
            String dir = cardinalDirection(dx, dz);
            StormStage st = s.getStage();

            int titleCol = switch (st) {
                case CUMULUS -> 0xFFDCEEF8;
                case CUMULONIMBUS -> 0xFF5ADCF0;
                case SUPERCELL -> 0xFFF066FF;
                case DISSIPATING -> 0xFF98A4AE;
            };
            String extra = st == StormStage.SUPERCELL
                    ? (s.hasTornado() ? "HOOK + TORNADO" : ("Meso " + Math.round(s.getInterpMesocycloneStrength(partialTick) * 100.0F) + "%"))
                    : (st == StormStage.CUMULONIMBUS ? "Chuva " + Math.round(s.getInterpRainIntensity(partialTick) * 100.0F) + "%"
                    : Math.round(s.getInterpLifecycleProgress(partialTick) * 100.0F) + "% ciclo");

            String title = st.label + (st == StormStage.SUPERCELL ? " [HOOK]" : "");
            String detail = String.format("%dm %s | %s", Math.round(dist), dir, extra);
            list.add(new RadarEntry(false, dist, title, detail, titleCol, 0xFF9EB4C4));
        }

        list.sort(Comparator.comparing((RadarEntry e) -> !e.isTornado).thenComparingDouble(e -> e.distance));
        return list;
    }

    private static String cardinalDirection(double dx, double dz) {
        double deg = Math.toDegrees(Math.atan2(dx, -dz));
        if (deg < 0.0) deg += 360.0;
        String[] dirs = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        int idx = (int) Math.floor((deg + 22.5) / 45.0) & 7;
        return dirs[idx];
    }

    private static void drawCircleOutline(GuiGraphics gfx, int cx, int cy, int r, int argb) {
        if (r <= 1) return;
        int steps = Math.max(24, r * 4);
        for (int i = 0; i < steps; i++) {
            float ang = (i / (float) steps) * Mth.TWO_PI;
            int px = cx + Math.round(Mth.cos(ang) * r);
            int py = cy + Math.round(Mth.sin(ang) * r);
            gfx.fill(px, py, px + 1, py + 1, argb);
        }
    }
}
