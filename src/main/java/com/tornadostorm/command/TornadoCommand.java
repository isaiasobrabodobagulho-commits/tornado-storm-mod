package com.tornadostorm.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.entity.DebrisBlockEntity;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.registry.ModItems;
import com.tornadostorm.storm.StormCell;
import com.tornadostorm.storm.StormManager;
import com.tornadostorm.storm.StormStage;
import com.tornadostorm.tornado.TornadoScale;
import com.tornadostorm.tornado.TornadoType;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.coordinates.ColumnPosArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ColumnPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Registers the /tornado command for Tornado Storm v5.0.0:
 * - /tornado <EF0..EF5> [tipo]
 * - /tornado spawn <EF0..EF5> [x y z] [duracao] [parado] [tipo]
 * - /tornado storm spawn <cumulus|cumulonimbus|supercell> [x z]
 * - /tornado storm speed <1..60>
 * - /tornado storm clear | list
 * - /tornado radar
 * - /tornado clear | list | griefing | perf | effects | clouds | chunkloader | info
 */
public final class TornadoCommand {

    private static final SuggestionProvider<CommandSourceStack> SCALE_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    new String[]{"EF0", "EF1", "EF2", "EF3", "EF4", "EF5"}, builder
            );

    private static final SuggestionProvider<CommandSourceStack> TYPE_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    new String[]{"rope", "cone", "stovepipe", "wedge", "multivortex"}, builder
            );

    private static final SuggestionProvider<CommandSourceStack> STORM_STAGE_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    new String[]{"cumulus", "cumulonimbus", "supercell"}, builder
            );

    private static final SuggestionProvider<CommandSourceStack> PERF_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    new String[]{"low", "medium", "high"}, builder
            );

    private TornadoCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("tornado")
                .requires(source -> source.hasPermission(2))

                // Quick shortcut: /tornado <EF0..EF5> [tipo]
                .then(Commands.argument("escala", StringArgumentType.word())
                        .suggests(SCALE_SUGGESTIONS)
                        .executes(ctx -> spawnInFront(
                                ctx.getSource(),
                                StringArgumentType.getString(ctx, "escala"),
                                null,
                                120,
                                false
                        ))
                        .then(Commands.argument("tipo", StringArgumentType.word())
                                .suggests(TYPE_SUGGESTIONS)
                                .executes(ctx -> spawnInFront(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "escala"),
                                        StringArgumentType.getString(ctx, "tipo"),
                                        120,
                                        false
                                ))))

                // Full spawn: /tornado spawn <EF0..EF5> [pos] [duracaoSegundos] [parado] [tipo]
                .then(Commands.literal("spawn")
                        .then(Commands.argument("escala", StringArgumentType.word())
                                .suggests(SCALE_SUGGESTIONS)
                                .executes(ctx -> spawnInFront(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "escala"),
                                        null,
                                        120,
                                        false
                                ))
                                .then(Commands.argument("pos", Vec3Argument.vec3())
                                        .executes(ctx -> spawnAt(
                                                ctx.getSource(),
                                                StringArgumentType.getString(ctx, "escala"),
                                                null,
                                                Vec3Argument.getVec3(ctx, "pos"),
                                                120,
                                                false
                                        ))
                                        .then(Commands.argument("duracao", IntegerArgumentType.integer(15, 1200))
                                                .executes(ctx -> spawnAt(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "escala"),
                                                        null,
                                                        Vec3Argument.getVec3(ctx, "pos"),
                                                        IntegerArgumentType.getInteger(ctx, "duracao"),
                                                        false
                                                ))
                                                .then(Commands.argument("parado", BoolArgumentType.bool())
                                                        .executes(ctx -> spawnAt(
                                                                ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "escala"),
                                                                null,
                                                                Vec3Argument.getVec3(ctx, "pos"),
                                                                IntegerArgumentType.getInteger(ctx, "duracao"),
                                                                BoolArgumentType.getBool(ctx, "parado")
                                                        ))
                                                        .then(Commands.argument("tipo", StringArgumentType.word())
                                                                .suggests(TYPE_SUGGESTIONS)
                                                                .executes(ctx -> spawnAt(
                                                                        ctx.getSource(),
                                                                        StringArgumentType.getString(ctx, "escala"),
                                                                        StringArgumentType.getString(ctx, "tipo"),
                                                                        Vec3Argument.getVec3(ctx, "pos"),
                                                                        IntegerArgumentType.getInteger(ctx, "duracao"),
                                                                        BoolArgumentType.getBool(ctx, "parado")
                                                                ))))))))

                // /tornado storm <spawn|speed|clear|list>
                .then(Commands.literal("storm")
                        .then(Commands.literal("spawn")
                                .then(Commands.argument("estagio", StringArgumentType.word())
                                        .suggests(STORM_STAGE_SUGGESTIONS)
                                        .executes(ctx -> spawnStormInFront(
                                                ctx.getSource(),
                                                StringArgumentType.getString(ctx, "estagio")
                                        ))
                                        .then(Commands.argument("pos", ColumnPosArgument.columnPos())
                                                .executes(ctx -> {
                                                    ColumnPos col = ColumnPosArgument.getColumnPos(ctx, "pos");
                                                    return spawnStormAt(
                                                            ctx.getSource(),
                                                            StringArgumentType.getString(ctx, "estagio"),
                                                            col.x() + 0.5,
                                                            col.z() + 0.5
                                                    );
                                                }))))
                        .then(Commands.literal("speed")
                                .then(Commands.argument("multiplicador", IntegerArgumentType.integer(1, 60))
                                        .executes(ctx -> setStormSpeed(
                                                ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "multiplicador")
                                        ))))
                        .then(Commands.literal("clear")
                                .executes(ctx -> clearStorms(ctx.getSource())))
                        .then(Commands.literal("list")
                                .executes(ctx -> listStorms(ctx.getSource()))))

                // /tornado radar
                .then(Commands.literal("radar")
                        .executes(ctx -> giveRadarKit(ctx.getSource())))

                // /tornado clear
                .then(Commands.literal("clear")
                        .executes(ctx -> clearAll(ctx.getSource())))

                // /tornado list
                .then(Commands.literal("list")
                        .executes(ctx -> listTornadoes(ctx.getSource())))

                // /tornado griefing <true|false>
                .then(Commands.literal("griefing")
                        .then(Commands.argument("ativo", BoolArgumentType.bool())
                                .executes(ctx -> setGriefing(
                                        ctx.getSource(),
                                        BoolArgumentType.getBool(ctx, "ativo")
                                ))))

                // /tornado perf <low|medium|high>
                .then(Commands.literal("perf")
                        .then(Commands.argument("qualidade", StringArgumentType.word())
                                .suggests(PERF_SUGGESTIONS)
                                .executes(ctx -> setPerformance(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "qualidade")
                                ))))

                // /tornado effects <true|false>
                .then(Commands.literal("effects")
                        .then(Commands.argument("ativo", BoolArgumentType.bool())
                                .executes(ctx -> setEffects(
                                        ctx.getSource(),
                                        BoolArgumentType.getBool(ctx, "ativo")
                                ))))

                // /tornado clouds <true|false>
                .then(Commands.literal("clouds")
                        .then(Commands.argument("ativo", BoolArgumentType.bool())
                                .executes(ctx -> setClouds(
                                        ctx.getSource(),
                                        BoolArgumentType.getBool(ctx, "ativo")
                                ))))

                // /tornado chunkloader <true|false>
                .then(Commands.literal("chunkloader")
                        .then(Commands.argument("ativo", BoolArgumentType.bool())
                                .executes(ctx -> setChunkLoader(
                                        ctx.getSource(),
                                        BoolArgumentType.getBool(ctx, "ativo")
                                ))))

                // /tornado info
                .then(Commands.literal("info")
                        .executes(ctx -> showInfo(ctx.getSource())))
        );
    }

    private static int spawnInFront(CommandSourceStack source, String scaleStr, String typeStr, int durationSec, boolean stationary) {
        Vec3 base = source.getPosition();
        Entity executor = source.getEntity();
        Vec3 spawnPos;
        if (executor != null) {
            Vec3 look = executor.getLookAngle();
            Vec3 flatLook = new Vec3(look.x, 0.0, look.z);
            if (flatLook.lengthSqr() < 0.001) {
                flatLook = new Vec3(1.0, 0.0, 0.0);
            } else {
                flatLook = flatLook.normalize();
            }
            spawnPos = base.add(flatLook.scale(26.0));
        } else {
            spawnPos = base;
        }
        return spawnAt(source, scaleStr, typeStr, spawnPos, durationSec, stationary);
    }

    private static int spawnAt(
            CommandSourceStack source,
            String scaleStr,
            String typeStr,
            Vec3 pos,
            int durationSec,
            boolean stationary
    ) {
        TornadoScale scale = TornadoScale.parse(scaleStr);
        if (scale == null) {
            source.sendFailure(Component.literal("Escala inválida! Use EF0, EF1, EF2, EF3, EF4 ou EF5."));
            return 0;
        }

        ServerLevel level = source.getLevel();
        TornadoType type;
        if (typeStr != null) {
            type = TornadoType.parse(typeStr);
            if (type == null) {
                source.sendFailure(Component.literal("Tipo inválido! Use: rope, cone, stovepipe, wedge ou multivortex."));
                return 0;
            }
        } else {
            type = TornadoType.defaultForScale(scale, level.getRandom());
        }

        TornadoEntity tornado = TornadoEntity.spawn(level, scale, type, pos, durationSec, stationary);

        source.sendSuccess(() -> Component.literal("🌪 ")
                .withStyle(ChatFormatting.GRAY)
                .append(Component.literal("Tornado " + scale.code + " " + type.label + " (" + scale.label + ")")
                        .withStyle(scale.color, ChatFormatting.BOLD))
                .append(Component.literal(" descendo em [" +
                        Math.round(tornado.getX()) + ", " +
                        Math.round(tornado.getY()) + ", " +
                        Math.round(tornado.getZ()) + "] • Ventos: " + scale.windSpeed)
                        .withStyle(ChatFormatting.WHITE)), true);
        return 1;
    }

    private static int spawnStormInFront(CommandSourceStack source, String stageStr) {
        Vec3 base = source.getPosition();
        Entity executor = source.getEntity();
        double sx = base.x;
        double sz = base.z;
        if (executor != null) {
            Vec3 look = executor.getLookAngle();
            Vec3 flatLook = new Vec3(look.x, 0.0, look.z);
            if (flatLook.lengthSqr() < 0.001) {
                flatLook = new Vec3(1.0, 0.0, 0.0);
            } else {
                flatLook = flatLook.normalize();
            }
            sx = base.x + flatLook.x * 135.0;
            sz = base.z + flatLook.z * 135.0;
        }
        return spawnStormAt(source, stageStr, sx, sz);
    }

    private static int spawnStormAt(CommandSourceStack source, String stageStr, double x, double z) {
        ServerLevel level = source.getLevel();
        if (!StormManager.supportsStorms(level)) {
            source.sendFailure(Component.literal("Tempestades só podem se formar em dimensões com céu aberto (ex: Overworld)."));
            return 0;
        }
        StormStage stage = StormStage.parse(stageStr);
        if (stage == null || stage == StormStage.DISSIPATING) {
            source.sendFailure(Component.literal("Estágio inválido! Use: cumulus, cumulonimbus ou supercell."));
            return 0;
        }

        ServerPlayer refPlayer = source.getEntity() instanceof ServerPlayer sp ? sp : null;
        StormCell cell = StormManager.get(level).spawnStorm(level, stage, x, z, refPlayer);

        source.sendSuccess(() -> Component.literal("⛈ ")
                .withStyle(ChatFormatting.GRAY)
                .append(Component.literal("Célula #" + cell.getId() + " (" + stage.label + ")")
                        .withStyle(stage.color, ChatFormatting.BOLD))
                .append(Component.literal(" criada em [" +
                        Math.round(cell.getX()) + ", " +
                        Math.round(cell.getY()) + ", " +
                        Math.round(cell.getZ()) + "] • Raio: " + Math.round(cell.getRadius()) + "m")
                        .withStyle(ChatFormatting.WHITE)), true);
        return 1;
    }

    private static int setStormSpeed(CommandSourceStack source, int speed) {
        ServerLevel level = source.getLevel();
        StormManager.setTimeMultiplier(level, speed);
        int activeSpeed = StormManager.getTimeMultiplier(level);
        double cycleMinutes = 20.0 / activeSpeed;
        String durationStr = cycleMinutes >= 1.0
                ? String.format("%.1f min", cycleMinutes)
                : String.format("%.0f seg", cycleMinutes * 60.0);
        source.sendSuccess(() -> Component.literal("Velocidade do ciclo de tempestades: ")
                .withStyle(ChatFormatting.WHITE)
                .append(Component.literal(activeSpeed + "x")
                        .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
                .append(Component.literal(" (ciclo completo em ~" + durationStr + ")")
                        .withStyle(ChatFormatting.GRAY)), true);
        return 1;
    }

    private static int clearStorms(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        if (!StormManager.supportsStorms(level)) {
            source.sendSuccess(() -> Component.literal("Nenhuma tempestade nesta dimensão.").withStyle(ChatFormatting.YELLOW), false);
            return 0;
        }
        int cleared = StormManager.get(level).clearAllStorms(level);
        source.sendSuccess(() -> Component.literal("Removidas " + cleared + " célula(s) de tempestade.")
                .withStyle(ChatFormatting.GREEN), true);
        return cleared;
    }

    private static int listStorms(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        if (!StormManager.supportsStorms(level)) {
            source.sendSuccess(() -> Component.literal("Esta dimensão não possui tempestades atmosféricas.")
                    .withStyle(ChatFormatting.YELLOW), false);
            return 0;
        }
        List<StormCell> storms = StormManager.get(level).getStorms();
        if (storms.isEmpty()) {
            source.sendSuccess(() -> Component.literal("Nenhuma célula de tempestade ativa no momento.")
                    .withStyle(ChatFormatting.YELLOW), false);
            return 0;
        }

        Vec3 origin = source.getPosition();
        source.sendSuccess(() -> Component.literal("=== Células Atmosféricas (" + storms.size() + ") • Velocidade: "
                        + StormManager.getTimeMultiplier(level) + "x ===")
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD), false);

        for (StormCell cell : storms) {
            StormStage st = cell.getStage();
            int dist = (int) Math.round(Math.hypot(cell.getX() - origin.x, cell.getZ() - origin.z));
            int lifePct = Math.round(cell.getLifecycleProgress() * 100.0F);
            int mesoPct = Math.round(cell.getMesocycloneStrength() * 100.0F);
            String tornadoTag = cell.hasTornado()
                    ? " [TORNADO " + TornadoScale.byLevel(cell.getTornadoScaleLevel()).code + "]"
                    : "";
            source.sendSuccess(() -> Component.literal("• #" + cell.getId() + " " + st.label)
                    .withStyle(st.color, ChatFormatting.BOLD)
                    .append(Component.literal(" (" + lifePct + "% • Meso " + mesoPct + "%) em ["
                            + Math.round(cell.getX()) + ", " + Math.round(cell.getZ()) + "] • " + dist + "m" + tornadoTag)
                            .withStyle(ChatFormatting.GRAY)), false);
        }
        return storms.size();
    }

    private static int giveRadarKit(CommandSourceStack source) {
        Entity executor = source.getEntity();
        if (!(executor instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Este comando precisa ser executado por um jogador."));
            return 0;
        }

        ItemStack blockRadar = new ItemStack(ModItems.WEATHER_RADAR.get(), 1);
        ItemStack handheldRadar = new ItemStack(ModItems.DOPPLER_RADAR.get(), 1);

        if (!player.getInventory().add(blockRadar)) {
            player.drop(blockRadar, false);
        }
        if (!player.getInventory().add(handheldRadar)) {
            player.drop(handheldRadar, false);
        }

        source.sendSuccess(() -> Component.literal("📡 ")
                .withStyle(ChatFormatting.GREEN)
                .append(Component.literal("Kit Radar Doppler entregue! ")
                        .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
                .append(Component.literal("(1x Estação de Radar + 1x Radar Doppler Portátil)")
                        .withStyle(ChatFormatting.GRAY)), false);
        return 1;
    }

    private static int clearAll(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        int tornadoes = 0;
        int debris = 0;

        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof TornadoEntity tornado) {
                tornado.startDissipating();
                tornadoes++;
            } else if (entity instanceof DebrisBlockEntity) {
                entity.discard();
                debris++;
            }
        }

        final int tCount = tornadoes;
        final int dCount = debris;
        source.sendSuccess(() -> Component.literal("Dissipando " + tCount + " tornado(s) e limpando " + dCount + " detrito(s).")
                .withStyle(ChatFormatting.GREEN), true);
        return tCount;
    }

    private static int listTornadoes(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        List<TornadoEntity> active = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof TornadoEntity tornado && tornado.isAlive()) {
                active.add(tornado);
            }
        }

        if (active.isEmpty()) {
            source.sendSuccess(() -> Component.literal("Nenhum tornado ativo no momento.")
                    .withStyle(ChatFormatting.YELLOW), false);
            return 0;
        }

        source.sendSuccess(() -> Component.literal("=== Tornados Ativos (" + active.size() + ") ===")
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD), false);

        for (TornadoEntity t : active) {
            TornadoScale s = t.getScale();
            TornadoType type = t.getTornadoType();
            int remainingSec = Math.max(0, (t.getMaxLifetime() - t.getAgeTicks()) / 20);
            int descentPct = Math.round(t.getDescentProgress(0.0F) * 100.0F);
            source.sendSuccess(() -> Component.literal("• " + s.code + " " + type.label + " (" + s.label + ") ")
                    .withStyle(s.color, ChatFormatting.BOLD)
                    .append(Component.literal("em [" + Math.round(t.getX()) + ", " + Math.round(t.getY()) + ", " + Math.round(t.getZ())
                            + "] • Descida " + descentPct + "% • resta " + remainingSec + "s")
                            .withStyle(ChatFormatting.GRAY)), false);
        }
        return active.size();
    }

    private static int setGriefing(CommandSourceStack source, boolean enabled) {
        TornadoPerformance.setGriefingEnabled(enabled);
        source.sendSuccess(() -> Component.literal("Destruição de blocos por tornados: ")
                .withStyle(ChatFormatting.WHITE)
                .append(Component.literal(enabled ? "ATIVADA" : "DESATIVADA")
                        .withStyle(enabled ? ChatFormatting.RED : ChatFormatting.GREEN, ChatFormatting.BOLD)), true);
        return 1;
    }

    private static int setPerformance(CommandSourceStack source, String qualityStr) {
        TornadoPerformance.Quality quality = TornadoPerformance.Quality.parseOrNull(qualityStr);
        if (quality == null) {
            source.sendFailure(Component.literal("Qualidade inválida! Use: low, medium ou high."));
            return 0;
        }
        TornadoPerformance.setQuality(quality);
        source.sendSuccess(() -> Component.literal("Modo gráfico dos tornados: ")
                .withStyle(ChatFormatting.WHITE)
                .append(Component.literal(quality.id.toUpperCase())
                        .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
                .append(Component.literal(" (máx " + quality.maxDebrisPerTornado + " detritos, " + quality.radialSegments + " segmentos)")
                        .withStyle(ChatFormatting.GRAY)), true);
        return 1;
    }

    private static int setEffects(CommandSourceStack source, boolean enabled) {
        TornadoPerformance.setEffectsEnabled(enabled);
        source.sendSuccess(() -> Component.literal("Efeitos atmosféricos (céu escuro + neblina + tremor): ")
                .withStyle(ChatFormatting.WHITE)
                .append(Component.literal(enabled ? "ATIVADOS" : "DESATIVADOS")
                        .withStyle(enabled ? ChatFormatting.AQUA : ChatFormatting.YELLOW, ChatFormatting.BOLD)), true);
        return 1;
    }

    private static int setClouds(CommandSourceStack source, boolean enabled) {
        TornadoPerformance.setCustomCloudsEnabled(enabled);
        source.sendSuccess(() -> Component.literal("Sistema de nuvens atmosféricas: ")
                .withStyle(ChatFormatting.WHITE)
                .append(Component.literal(enabled ? "ATIVADO" : "DESATIVADO")
                        .withStyle(enabled ? ChatFormatting.AQUA : ChatFormatting.YELLOW, ChatFormatting.BOLD)), true);
        return 1;
    }

    private static int setChunkLoader(CommandSourceStack source, boolean enabled) {
        TornadoPerformance.setChunkLoaderEnabled(enabled);
        if (!enabled) {
            ServerLevel level = source.getLevel();
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof TornadoEntity tornado) {
                    tornado.releaseForcedChunks(level);
                }
            }
        }
        source.sendSuccess(() -> Component.literal("Chunkloader dos tornados (3x3 chunks): ")
                .withStyle(ChatFormatting.WHITE)
                .append(Component.literal(enabled ? "ATIVADO" : "DESATIVADO")
                        .withStyle(enabled ? ChatFormatting.GREEN : ChatFormatting.YELLOW, ChatFormatting.BOLD)), true);
        return 1;
    }

    private static int showInfo(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal("=== Tornado Storm v5.0.0 — Supercells, 5 Tipos & Radar Doppler ===")
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD), false);
        for (TornadoScale s : TornadoScale.values()) {
            source.sendSuccess(() -> Component.literal(s.code + " ")
                    .withStyle(s.color, ChatFormatting.BOLD)
                    .append(Component.literal("[" + s.label + "] • " + s.windSpeed + " • Raio: " + Math.round(s.pullRadius) + "m")
                            .withStyle(ChatFormatting.GRAY)), false);
        }
        source.sendSuccess(() -> Component.literal("Tipos: rope | cone | stovepipe | wedge | multivortex")
                .withStyle(ChatFormatting.GREEN), false);
        source.sendSuccess(() -> Component.literal("Uso: /tornado <EF0..EF5> [tipo] | spawn | storm <spawn|speed|list|clear> | radar | list | clear | griefing | perf | effects | clouds | chunkloader")
                .withStyle(ChatFormatting.YELLOW), false);
        return 1;
    }
}
