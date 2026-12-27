package com.tornadostorm.block;

import com.tornadostorm.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * BlockEntity backing the WeatherRadarBlock so WeatherRadarRenderer can project
 * live Doppler reflectivity & Hook Echo telemetry on top of the console block.
 */
public class WeatherRadarBlockEntity extends BlockEntity {

    private final AABB renderBounds;

    public WeatherRadarBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.WEATHER_RADAR.get(), pos, state);
        this.renderBounds = new AABB(
                pos.getX(), pos.getY(), pos.getZ(),
                pos.getX() + 1.0, pos.getY() + 1.5, pos.getZ() + 1.0
        );
    }

    @Override
    public AABB getRenderBoundingBox() {
        return this.renderBounds;
    }
}
