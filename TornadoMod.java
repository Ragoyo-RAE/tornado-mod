package com.tornado;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

public class TornadoMod implements ModInitializer {
    private static final List<Tornado> ACTIVE = new ArrayList<>();
    private static int nextId = 1;

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.playS2C().register(TornadoPayload.TYPE, TornadoPayload.CODEC);

        SirenBlock.register();

        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) -> {
            LiteralArgumentBuilder<CommandSourceStack> root =
                    Commands.literal("tornado").requires(s -> s.hasPermission(2));
            for (int i = 0; i <= 5; i++) {
                int ef = i;
                root.then(Commands.literal("EF" + i).executes(c -> spawn(c.getSource(), ef)));
                root.then(Commands.literal("ef" + i).executes(c -> spawn(c.getSource(), ef)));
            }
            root.then(Commands.literal("stop").executes(c -> {
                ACTIVE.forEach(Tornado::dissipate);
                c.getSource().sendSuccess(() -> Component.literal("Tornadoes are roping out..."), false);
                return 1;
            }));
            dispatcher.register(root);
        });

        ServerTickEvents.END_WORLD_TICK.register(level ->
                ACTIVE.removeIf(t -> t.level == level && !t.tick()));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ACTIVE.clear());
    }

    static boolean tornadoNear(ServerLevel level, BlockPos pos) {
        return ACTIVE.stream().anyMatch(t -> t.level == level && t.near(pos));
    }

    private static int spawn(CommandSourceStack source, int ef) {
        if (ACTIVE.size() >= 3) {
            source.sendFailure(Component.literal("Max 3 tornadoes! Use /tornado stop"));
            return 0;
        }
        Vec3 look = Vec3.directionFromRotation(0, source.getRotation().y);
        Vec3 pos = source.getPosition().add(look.scale(80));
        ACTIVE.add(new Tornado(source.getLevel(), nextId++, ef, pos));
        source.getLevel().setWeatherParameters(0, 4000, true, true);
        source.sendSuccess(() -> Component.literal(
                "\u26A0 TORNADO WARNING: EF" + ef + " forming 80 blocks ahead!"), true);
        return 1;
    }
}
