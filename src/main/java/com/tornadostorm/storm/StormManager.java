package com.tornadostorm.storm;

import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.network.ModNetwork;
import com.tornadostorm.network.StormSyncPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * Per-dimension SavedData manager that simulates 4–10 organic convective clouds/storms
 * (Cumulus -> Cumulonimbus -> Supercell -> Dissipating) around players up to 900 blocks away,
 * pairs /tornado commands with live Supercells, and syncs StormSyncPacket to clients.
 */
public class StormManager extends SavedData {

    private static final String DATA_NAME = "tornadostorm_storms";
    private static final int MIN_AMBIENT_STORMS = 6;
    private static final int MAX_AMBIENT_STORMS = 10;
    private static final double AMBIENT_MIN_RADIUS = 175.0;
    private static final double AMBIENT_MAX_RADIUS = 820.0;
    private static final double DESPAWN_RADIUS = 1150.0;
    private static final double MIN_STORM_SPACING = 175.0;

    private static volatile int cachedTimeMultiplier = 1;

    private final List<StormCell> storms = new ArrayList<>();
    private int nextStormId = 1;
    private int instanceTimeMultiplier = 1;
    private int spawnCooldown = 0;
    private boolean seededInitialSky = false;
    private boolean hadStormsLastSync = false;

    public static int getTimeMultiplier() {
        return cachedTimeMultiplier;
    }

    public static void setTimeMultiplier(int mult) {
        cachedTimeMultiplier = Mth.clamp(mult, 1, 60);
    }

    public static int getTimeMultiplier(ServerLevel level) {
        if (level != null && supportsStorms(level)) {
            return get(level).getLocalTimeMultiplier();
        }
        return cachedTimeMultiplier;
    }

    public static void setTimeMultiplier(ServerLevel level, int mult) {
        int clamped = Mth.clamp(mult, 1, 60);
        cachedTimeMultiplier = clamped;
        if (level != null && supportsStorms(level)) {
            get(level).setLocalTimeMultiplier(clamped);
        }
    }

    public int getLocalTimeMultiplier() {
        return this.instanceTimeMultiplier;
    }

    public void setLocalTimeMultiplier(int mult) {
        int clamped = Mth.clamp(mult, 1, 60);
        this.instanceTimeMultiplier = clamped;
        cachedTimeMultiplier = clamped;
        setDirty();
    }

    public static boolean supportsStorms(ServerLevel level) {
        return level.dimensionType().hasSkyLight() && !level.dimensionType().hasCeiling();
    }

    public static StormManager get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(StormManager::load, StormManager::createFresh, DATA_NAME);
    }

    private static StormManager createFresh() {
        StormManager manager = new StormManager();
        manager.instanceTimeMultiplier = 1;
        cachedTimeMultiplier = 1;
        return manager;
    }

    public StormManager() {}

    public static StormManager load(CompoundTag tag) {
        StormManager manager = new StormManager();
        manager.nextStormId = Math.max(1, tag.getInt("NextStormId"));
        manager.seededInitialSky = tag.getBoolean("SeededInitialSky");
        int savedMult = tag.contains("TimeMultiplier") ? Mth.clamp(tag.getInt("TimeMultiplier"), 1, 60) : 1;
        manager.instanceTimeMultiplier = savedMult;
        cachedTimeMultiplier = savedMult;
        ListTag list = tag.getList("Storms", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            StormCell cell = StormCell.load(list.getCompound(i));
            manager.storms.add(cell);
            if (cell.getId() >= manager.nextStormId) {
                manager.nextStormId = cell.getId() + 1;
            }
        }
        return manager;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        tag.putInt("NextStormId", this.nextStormId);
        tag.putBoolean("SeededInitialSky", this.seededInitialSky);
        tag.putInt("TimeMultiplier", this.instanceTimeMultiplier);
        ListTag list = new ListTag();
        for (StormCell cell : this.storms) {
            list.add(cell.save());
        }
        tag.put("Storms", list);
        return tag;
    }

    public void tick(ServerLevel level) {
        if (!supportsStorms(level)) {
            return;
        }
        List<ServerPlayer> players = level.players();
        if (players.isEmpty()) {
            return;
        }

        int mult = this.instanceTimeMultiplier;
        cachedTimeMultiplier = mult;
        boolean changed = false;

        // Tick all active storm cells and remove finished or too-far ambient cells
        Iterator<StormCell> it = this.storms.iterator();
        while (it.hasNext()) {
            StormCell cell = it.next();
            boolean alive = cell.tick(level, mult);
            if (!alive) {
                it.remove();
                changed = true;
                continue;
            }
            if (!cell.hasTornado() && !cell.isCommandLocked() && isBeyondAllPlayers(cell, players, DESPAWN_RADIUS)) {
                it.remove();
                changed = true;
            }
        }

        // Seed an organic initial sky around players when world first loads with few/no storms
        if (!this.seededInitialSky && this.storms.size() < MIN_AMBIENT_STORMS) {
            seedInitialSky(level, players);
            this.seededInitialSky = true;
            changed = true;
        }

        // Maintain 6..10 natural convective cells around players
        if (this.spawnCooldown > 0) {
            this.spawnCooldown--;
        } else {
            int ambientCount = countAmbientStorms();
            if (ambientCount < MIN_AMBIENT_STORMS) {
                if (trySpawnAmbientStorm(level, players, StormStage.CUMULUS)) {
                    changed = true;
                }
                this.spawnCooldown = 40;
            } else if (ambientCount < MAX_AMBIENT_STORMS && level.getRandom().nextFloat() < 0.02F * mult) {
                if (trySpawnAmbientStorm(level, players, StormStage.CUMULUS)) {
                    changed = true;
                }
                this.spawnCooldown = 160;
            }
        }

        if (changed || level.getGameTime() % 100 == 0) {
            setDirty();
        }

        if (level.getGameTime() % 5 == 0) {
            syncToDimension(level);
        }
    }

    private void seedInitialSky(ServerLevel level, List<ServerPlayer> players) {
        RandomSource rand = level.getRandom();
        // Populate an authentic horizon: 4 cumulus, 2 cumulonimbus, 1 developing supercell
        StormStage[] initialMix = {
                StormStage.CUMULUS,
                StormStage.CUMULUS,
                StormStage.CUMULUS,
                StormStage.CUMULUS,
                StormStage.CUMULONIMBUS,
                StormStage.CUMULONIMBUS,
                StormStage.SUPERCELL
        };
        for (StormStage stage : initialMix) {
            if (this.storms.size() >= MAX_AMBIENT_STORMS) break;
            trySpawnAmbientStorm(level, players, stage);
        }
        // Slight randomization of initial spacing
        this.spawnCooldown = 80 + rand.nextInt(80);
    }

    private boolean trySpawnAmbientStorm(ServerLevel level, List<ServerPlayer> players, StormStage initialStage) {
        if (players.isEmpty()) return false;
        RandomSource rand = level.getRandom();
        ServerPlayer anchor = players.get(rand.nextInt(players.size()));

        double minR = initialStage == StormStage.SUPERCELL ? 340.0 : AMBIENT_MIN_RADIUS;
        double maxR = AMBIENT_MAX_RADIUS;

        for (int attempt = 0; attempt < 8; attempt++) {
            double ang = rand.nextDouble() * Mth.TWO_PI;
            double dist = Mth.lerp(Math.sqrt(rand.nextDouble()), minR, maxR);
            double sx = anchor.getX() + Math.cos(ang) * dist;
            double sz = anchor.getZ() + Math.sin(ang) * dist;

            if (isTooCloseToOtherStorm(sx, sz, MIN_STORM_SPACING)) {
                continue;
            }

            double cloudY = computeCloudBaseY(level, anchor, sx, sz, rand);

            // Prevailing synoptic wind roughly WSW -> ENE with natural variation
            float windAngle = (float) (-0.35 + (rand.nextDouble() - 0.5) * 0.65);
            float dirX = Mth.cos(windAngle);
            float dirZ = Mth.sin(windAngle);
            float moveSpeed = 0.045F + rand.nextFloat() * 0.055F;
            float sizeScale = 0.82F + rand.nextFloat() * 0.44F;

            // Natural distribution of peak maturity:
            // If spawned as SUPERCELL, obviously maxStage = SUPERCELL.
            // Otherwise ~45% full supercell, ~35% cumulonimbus, ~20% fair-weather cumulus.
            int maxStage;
            if (initialStage == StormStage.SUPERCELL) {
                maxStage = StormStage.SUPERCELL.id;
            } else if (initialStage == StormStage.CUMULONIMBUS) {
                maxStage = rand.nextFloat() < 0.55F ? StormStage.SUPERCELL.id : StormStage.CUMULONIMBUS.id;
            } else {
                float roll = rand.nextFloat();
                if (roll < 0.22F) maxStage = StormStage.CUMULUS.id;
                else if (roll < 0.56F) maxStage = StormStage.CUMULONIMBUS.id;
                else maxStage = StormStage.SUPERCELL.id;
            }

            float peakMeso = 0.62F + rand.nextFloat() * 0.36F;
            int potentialScale = pickNaturalTornadoScale(rand);

            StormCell cell = new StormCell(
                    this.nextStormId++,
                    sx, cloudY, sz,
                    initialStage, maxStage,
                    dirX, dirZ, moveSpeed,
                    sizeScale, peakMeso, potentialScale
            );
            this.storms.add(cell);
            return true;
        }
        return false;
    }

    private static int pickNaturalTornadoScale(RandomSource rand) {
        float r = rand.nextFloat();
        if (r < 0.24F) return 0; // EF0
        if (r < 0.52F) return 1; // EF1
        if (r < 0.74F) return 2; // EF2
        if (r < 0.88F) return 3; // EF3
        if (r < 0.96F) return 4; // EF4
        return 5;                // EF5
    }

    private static double computeCloudBaseY(ServerLevel level, ServerPlayer anchor, double x, double z, RandomSource rand) {
        double refGroundY = anchor != null ? anchor.getY() : 64.0;
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        BlockPos probe = new BlockPos(bx, Mth.floor(refGroundY), bz);
        if (level.isLoaded(probe)) {
            int surf = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
            if (surf > level.getMinBuildHeight() + 2) {
                refGroundY = surf;
            }
        }
        // Keep LCL cloud base realistically 70..86 blocks above local terrain (works on both normal & superflat!)
        return refGroundY + 72.0 + rand.nextDouble() * 14.0;
    }

    /**
     * Spawns a storm cell at a specific stage via /tornado storm spawn.
     */
    public StormCell spawnStorm(ServerLevel level, StormStage stage, double x, double z, ServerPlayer refPlayer) {
        RandomSource rand = level.getRandom();
        double cloudY = computeCloudBaseY(level, refPlayer, x, z, rand);
        float windAngle = (float) (-0.30 + (rand.nextDouble() - 0.5) * 0.5);
        float dirX = Mth.cos(windAngle);
        float dirZ = Mth.sin(windAngle);
        float moveSpeed = 0.055F + rand.nextFloat() * 0.045F;
        float sizeScale = 1.05F + rand.nextFloat() * 0.25F;
        float peakMeso = 0.80F + rand.nextFloat() * 0.18F;
        int potentialScale = Math.max(1, pickNaturalTornadoScale(rand));

        StormCell cell = new StormCell(
                this.nextStormId++,
                x, cloudY, z,
                stage,
                StormStage.SUPERCELL.id, // Command-spawned storms always have full supercell potential
                dirX, dirZ, moveSpeed,
                sizeScale, peakMeso, potentialScale
        );
        this.storms.add(cell);
        setDirty();
        syncToDimension(level);
        return cell;
    }

    /**
     * Creates a paired SUPERCELL above a command-spawned TornadoEntity.
     */
    public StormCell createStormForTornado(ServerLevel level, TornadoEntity tornado) {
        StormCell cell = StormCell.createForTornado(this.nextStormId++, tornado, level.getRandom());
        this.storms.add(cell);
        setDirty();
        syncToDimension(level);
        return cell;
    }

    public StormCell getStormById(int id) {
        for (int i = 0; i < this.storms.size(); i++) {
            StormCell c = this.storms.get(i);
            if (c.getId() == id) {
                return c;
            }
        }
        return null;
    }

    public List<StormCell> getStorms() {
        return Collections.unmodifiableList(this.storms);
    }

    public int clearAllStorms(ServerLevel level) {
        int count = this.storms.size();
        for (StormCell cell : this.storms) {
            if (cell.getLinkedTornadoUuid() != null) {
                Entity e = level.getEntity(cell.getLinkedTornadoUuid());
                if (e instanceof TornadoEntity tornado && tornado.isAlive()) {
                    tornado.startDissipating();
                }
            }
        }
        this.storms.clear();
        this.spawnCooldown = 200; // Brief calm before natural ambient clouds begin forming again
        setDirty();
        syncToDimension(level);
        return count;
    }

    public void notifyTornadoCleared(ServerLevel level, TornadoEntity tornado) {
        int parentId = tornado.getParentStormId();
        if (parentId >= 0) {
            StormCell storm = getStormById(parentId);
            if (storm != null && storm.isCommandLocked()) {
                storm.forceDissipate();
                setDirty();
            }
        }
    }

    public void syncToDimension(ServerLevel level) {
        if (this.storms.isEmpty()) {
            if (this.hadStormsLastSync) {
                ModNetwork.sendToDimension(level, new StormSyncPacket(Collections.emptyList()));
                this.hadStormsLastSync = false;
            }
            return;
        }
        List<StormSyncPacket.StormSummary> summaries = buildSummaries();
        ModNetwork.sendToDimension(level, new StormSyncPacket(summaries));
        this.hadStormsLastSync = true;
    }

    public void syncToPlayer(ServerPlayer player) {
        if (this.storms.isEmpty()) {
            ModNetwork.sendToPlayer(player, new StormSyncPacket(Collections.emptyList()));
        } else {
            ModNetwork.sendToPlayer(player, new StormSyncPacket(buildSummaries()));
        }
    }

    private List<StormSyncPacket.StormSummary> buildSummaries() {
        List<StormSyncPacket.StormSummary> summaries = new ArrayList<>(this.storms.size());
        for (int i = 0; i < this.storms.size(); i++) {
            summaries.add(this.storms.get(i).toSummary());
        }
        return summaries;
    }

    private int countAmbientStorms() {
        int count = 0;
        for (int i = 0; i < this.storms.size(); i++) {
            if (!this.storms.get(i).isCommandLocked()) {
                count++;
            }
        }
        return count;
    }

    private boolean isTooCloseToOtherStorm(double x, double z, double minSpacing) {
        double minSq = minSpacing * minSpacing;
        for (int i = 0; i < this.storms.size(); i++) {
            StormCell other = this.storms.get(i);
            double dx = other.getX() - x;
            double dz = other.getZ() - z;
            if (dx * dx + dz * dz < minSq) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBeyondAllPlayers(StormCell cell, List<ServerPlayer> players, double maxDist) {
        double maxSq = maxDist * maxDist;
        for (int i = 0; i < players.size(); i++) {
            ServerPlayer p = players.get(i);
            double dx = p.getX() - cell.getX();
            double dz = p.getZ() - cell.getZ();
            if (dx * dx + dz * dz <= maxSq) {
                return false;
            }
        }
        return true;
    }
}
