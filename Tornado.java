package com.tornado;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

public class Tornado {
    static final float[] RADIUS = {5, 8, 12, 18, 26, 36};
    private static final double[] SPEED = {0.05, 0.07, 0.09, 0.12, 0.15, 0.18};
    private static final int[] SAMPLES = {150, 300, 600, 1100, 1900, 3000};
    private static final double[] PULL = {0.07, 0.12, 0.18, 0.25, 0.34, 0.45};
    private static final int FORM_TICKS = 1000, LIFE_TICKS = 3600, FADE_TICKS = 300, MAX_DEBRIS = 600;

    final ServerLevel level;
    private final int id, ef;
    private double x, y, z, heading;
    private int age, fadeAge = -1;
    private final List<FallingBlockEntity> debris = new ArrayList<>();

    Tornado(ServerLevel level, int id, int ef, Vec3 pos) {
        this.level = level;
        this.id = id;
        this.ef = ef;
        this.x = pos.x;
        this.z = pos.z;
        this.y = groundHeight(pos.y);
        this.heading = level.random.nextDouble() * Math.PI * 2;
    }

    boolean near(BlockPos pos) {
        double dx = pos.getX() - x, dz = pos.getZ() - z;
        return fadeAge < 0 && dx * dx + dz * dz < 220 * 220;
    }

    void dissipate() {
        if (fadeAge < 0) fadeAge = 0;
    }

    private double groundHeight(double fallback) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!level.hasChunk(bx >> 4, bz >> 4)) return fallback;
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
    }

    /** Returns false once the tornado is gone. */
    boolean tick() {
        age++;
        if (age > LIFE_TICKS) dissipate();
        if (fadeAge >= 0) fadeAge++;

        float form = Math.min(1f, age / (float) FORM_TICKS);
        if (fadeAge >= 0) form *= Math.max(0f, 1f - fadeAge / (float) FADE_TICKS);
        boolean alive = fadeAge < FADE_TICKS;

        if (age > FORM_TICKS / 2) {
            heading += (level.random.nextDouble() - 0.5) * 0.08;
            x += Math.cos(heading) * SPEED[ef];
            z += Math.sin(heading) * SPEED[ef];
        }
        y += (groundHeight(y) - y) * 0.03;

        // lightning: visual only, so it never starts fires
        if (alive && form > 0.2f && level.random.nextInt(50) == 0) {
            LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
            if (bolt != null) {
                double lx = x + (level.random.nextDouble() - 0.5) * 140;
                double lz = z + (level.random.nextDouble() - 0.5) * 140;
                int bx = (int) Math.floor(lx), bz = (int) Math.floor(lz);
                if (level.hasChunk(bx >> 4, bz >> 4)) {
                    bolt.moveTo(lx, level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz), lz);
                    bolt.setVisualOnly(true);
                    level.addFreshEntity(bolt);
                }
            }
        }

        // the funnel only touches down (and does damage) once it is mostly formed
        if (alive && form > 0.65f) {
            destroyBlocks(form);
            pullEntities(form);
        }

        if (age % 40 == 1 && alive) {
            level.playSound(null, x, y + 5, z, SoundEvents.ELYTRA_FLYING, SoundSource.WEATHER,
                    (2f + ef) * form, 0.5f);
        }
        if (age % 2 == 0 || !alive) {
            TornadoPayload p = new TornadoPayload(id, x, y, z, ef, form, alive);
            for (ServerPlayer player : level.players()) ServerPlayNetworking.send(player, p);
        }
        return alive;
    }

    /** Lowest EF rating able to rip this block off. 99 = never. */
    private int requiredEF(BlockState s, BlockPos pos) {
        float hard = s.getDestroySpeed(level, pos);
        if (s.isAir() || !s.getFluidState().isEmpty() && !s.blocksMotion()) return 99;
        if (hard < 0 || hard >= 50 || s.hasBlockEntity() && !s.is(BlockTags.BEDS)) return 99;
        if (s.is(BlockTags.BASE_STONE_OVERWORLD)) return 99;
        if (s.is(BlockTags.DIRT) || s.is(BlockTags.SAND)) return 5;
        if (s.is(BlockTags.LEAVES) || s.canBeReplaced() || hard <= 0.3f) return 0;
        if (s.is(BlockTags.WOOL) || s.is(BlockTags.WOODEN_DOORS) || s.is(BlockTags.WOODEN_FENCES)
                || s.is(BlockTags.WOODEN_TRAPDOORS) || s.is(BlockTags.WOODEN_STAIRS)
                || s.is(BlockTags.WOODEN_SLABS) || s.is(BlockTags.BEDS)
                || s.is(BlockTags.PLANKS) || s.is(BlockTags.LOGS)) return 1;
        if (hard <= 2f) return 2;
        if (hard <= 5f) return 3;
        return 4;
    }

    private void destroyBlocks(float form) {
        double radius = RADIUS[ef] * form;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int broken = 0, limit = 40 + ef * 70;
        for (int i = 0; i < SAMPLES[ef] && broken < limit; i++) {
            double a = level.random.nextDouble() * Math.PI * 2;
            double r = level.random.nextDouble() * radius;
            int bx = (int) Math.floor(x + Math.cos(a) * r);
            int bz = (int) Math.floor(z + Math.sin(a) * r);
            if (!level.hasChunk(bx >> 4, bz >> 4)) continue;
            int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz) - 1;
            pos.set(bx, top - level.random.nextInt(18), bz);
            BlockState state = level.getBlockState(pos);

            // ground scouring
            if (ef >= 2 && state.is(Blocks.GRASS_BLOCK) && r < radius * 0.5
                    && level.random.nextInt(8) < ef) {
                level.setBlock(pos, Blocks.COARSE_DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
                continue;
            }
            // winds are weaker at the edge
            int local = r > radius * 0.7 ? ef - 1 : ef;
            if (requiredEF(state, pos) > local || !exposed(pos)) continue;

            broken++;
            if (debris.size() < MAX_DEBRIS && state.isSolidRender(level, pos) && level.random.nextInt(2) == 0) {
                FallingBlockEntity f = FallingBlockEntity.fall(level, pos.immutable(), state);
                f.dropItem = false;
                debris.add(f);
            } else {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(),
                        Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            }
        }
    }

    private boolean exposed(BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (d != Direction.DOWN && !level.getBlockState(pos.relative(d)).isSolidRender(level, pos.relative(d))) {
                return true;
            }
        }
        return false;
    }

    private void pullEntities(float form) {
        debris.removeIf(Entity::isRemoved);
        double reach = RADIUS[ef] * 3.0 * form;
        AABB box = new AABB(x - reach, y - 10, z - reach, x + reach, y + 60, z + reach);
        for (Entity e : level.getEntitiesOfClass(Entity.class, box)) {
            if (e.isSpectator() || e instanceof ServerPlayer p && p.getAbilities().flying) continue;
            double dx = x - e.getX(), dz = z - e.getZ();
            double dist = Math.max(0.5, Math.sqrt(dx * dx + dz * dz));
            if (dist > reach) continue;
            double power = PULL[ef] * (1 - dist / reach) * form * 2;
            double nx = dx / dist, nz = dz / dist;
            // inward + swirl + lift; things high up get flung outward
            double height = e.getY() - y;
            double in = height > 30 ? -1.0 : 0.6;
            Vec3 v = e.getDeltaMovement().add(
                    (nx * in - nz * 1.3) * power,
                    dist < reach * 0.6 && height < 35 ? power * 0.9 + 0.03 : 0,
                    (nz * in + nx * 1.3) * power);
            if (v.length() > 2.0) v = v.normalize().scale(2.0);
            e.setDeltaMovement(v);
            e.hurtMarked = true;
        }
    }
}
