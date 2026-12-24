package com.tornadostorm.registry;

import com.tornadostorm.TornadoStormMod;
import com.tornadostorm.entity.DebrisBlockEntity;
import com.tornadostorm.entity.TornadoEntity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class ModEntities {

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, TornadoStormMod.MOD_ID);

    public static final RegistryObject<EntityType<TornadoEntity>> TORNADO =
            ENTITY_TYPES.register("tornado",
                    () -> EntityType.Builder.<TornadoEntity>of(TornadoEntity::new, MobCategory.MISC)
                            .sized(3.0F, 12.0F)
                            .fireImmune()
                            .clientTrackingRange(16)
                            .updateInterval(2)
                            .build(TornadoStormMod.MOD_ID + ":tornado"));

    public static final RegistryObject<EntityType<DebrisBlockEntity>> DEBRIS_BLOCK =
            ENTITY_TYPES.register("debris_block",
                    () -> EntityType.Builder.<DebrisBlockEntity>of(DebrisBlockEntity::new, MobCategory.MISC)
                            .sized(0.85F, 0.85F)
                            .fireImmune()
                            .clientTrackingRange(10)
                            .updateInterval(2)
                            .build(TornadoStormMod.MOD_ID + ":debris_block"));

    private ModEntities() {}

    public static void register(IEventBus eventBus) {
        ENTITY_TYPES.register(eventBus);
    }
}
