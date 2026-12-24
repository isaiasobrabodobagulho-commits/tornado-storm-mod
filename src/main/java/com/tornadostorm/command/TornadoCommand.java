package com.tornadostorm.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.tornadostorm.config.TornadoPerformance;
import com.tornadostorm.entity.DebrisBlockEntity;
import com.tornadostorm.entity.TornadoEntity;
import com.tornadostorm.tornado.TornadoScale;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Registers the /tornado command with full EF0-EF5 support, tab-completion,
 * performance controls (Helio G99 / mobile friendly), and world management.
 */
public final class TornadoCommand {

    private static final SuggestionProvider<CommandSourceStack> SCALE_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    new String[]{"EF0", "EF1", "EF2", "EF3", "EF4", "EF5"}, builder
            );

    private static final SuggestionProvider<CommandSourceStack> PERF_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    new String[]{"low", "medium", "high"}, builder
            );

    private TornadoCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("tornado")
                .requires(source -> source.hasPermission(2))

                // Quick shortcut: /tornado <EF0..EF5>
                .then(Commands.argument("escala", StringArgumentType.word())
                        .suggests(SCALE_SUGGESTIONS)
                        .executes(ctx -> spawnInFront(
                                ctx.getSource(),
                                StringArgumentType.getString(ctx, "escala"),
                                120,
                                false
                        )))

                // Full spawn: /tornado spawn <EF0..EF5> [pos] [duracaoSegundos] [parado]
                .then(Commands.literal("spawn")
                        .then(Commands.argument("escala", StringArgumentType.word())
                                .suggests(SCALE_SUGGESTIONS)
                                .executes(ctx -> spawnInFront(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "escala"),
                                        120,
                                        false
                                ))
                                .then(Commands.argument("pos", Vec3Argument.vec3())
                                        .executes(ctx -> spawnAt(
                                                ctx.getSource(),
                                                StringArgumentType.getString(ctx, "escala"),
                                                Vec3Argument.getVec3(ctx, "pos"),
                                                120,
                                                false
                                        ))
                                        .then(Commands.argument("duracao", IntegerArgumentType.integer(10, 1200))
                                                .executes(ctx -> spawnAt(
                                                        ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "escala"),
                                                        Vec3Argument.getVec3(ctx, "pos"),
                                                        IntegerArgumentType.getInteger(ctx, "duracao"),
                                                        false
                                                ))
                                                .then(Commands.argument("parado", BoolArgumentType.bool())
                                                        .executes(ctx -> spawnAt(
                                                                ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "escala"),
                                                                Vec3Argument.getVec3(ctx, "pos"),
                                                                IntegerArgumentType.getInteger(ctx, "duracao"),
                                                                BoolArgumentType.getBool(ctx, "parado")
                                                        )))))))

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

    private static int spawnInFront(CommandSourceStack source, String scaleStr, int durationSec, boolean stationary) {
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
            spawnPos = base.add(flatLook.scale(22.0));
        } else {
            spawnPos = base;
        }
        return spawnAt(source, scaleStr, spawnPos, durationSec, stationary);
    }

    private static int spawnAt(CommandSourceStack source, String scaleStr, Vec3 pos, int durationSec, boolean stationary) {
        TornadoScale scale = TornadoScale.parse(scaleStr);
        if (scale == null) {
            source.sendFailure(Component.literal("Escala inválida! Use EF0, EF1, EF2, EF3, EF4 ou EF5."));
            return 0;
        }

        ServerLevel level = source.getLevel();
        TornadoEntity tornado = TornadoEntity.spawn(level, scale, pos, durationSec, stationary);

        source.sendSuccess(() -> Component.literal("🌪 ")
                .withStyle(ChatFormatting.GRAY)
                .append(Component.literal("Tornado " + scale.code + " (" + scale.label + ")")
                        .withStyle(scale.color, ChatFormatting.BOLD))
                .append(Component.literal(" formado em [" +
                        Math.round(tornado.getX()) + ", " +
                        Math.round(tornado.getY()) + ", " +
                        Math.round(tornado.getZ()) + "] • Ventos: " + scale.windSpeed)
                        .withStyle(ChatFormatting.WHITE)), true);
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
            int remainingSec = Math.max(0, (t.getMaxLifetime() - t.getAgeTicks()) / 20);
            source.sendSuccess(() -> Component.literal("• " + s.code + " (" + s.label + ") ")
                    .withStyle(s.color, ChatFormatting.BOLD)
                    .append(Component.literal("em [" + Math.round(t.getX()) + ", " + Math.round(t.getY()) + ", " + Math.round(t.getZ()) + "] — resta " + remainingSec + "s")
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
        source.sendSuccess(() -> Component.literal("Sistema de nuvens fofas do céu: ")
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
        source.sendSuccess(() -> Component.literal("=== Tornado Storm v4.1 — Supercell & Chunkloader ===")
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD), false);
        for (TornadoScale s : TornadoScale.values()) {
            source.sendSuccess(() -> Component.literal(s.code + " ")
                    .withStyle(s.color, ChatFormatting.BOLD)
                    .append(Component.literal("[" + s.label + "] • " + s.windSpeed + " • Raio: " + Math.round(s.pullRadius) + "m")
                            .withStyle(ChatFormatting.GRAY)), false);
        }
        source.sendSuccess(() -> Component.literal("Uso: /tornado <EF0..EF5> | spawn | list | clear | griefing | perf | effects | clouds | chunkloader")
                .withStyle(ChatFormatting.YELLOW), false);
        return 1;
    }
}
