package com.tornado;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.DimensionRenderingRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import com.mojang.blaze3d.platform.GlStateManager;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.List;

/** Puddles, droplets, hail and the dark sky. All client side. */
final class Weather {
    private static final ResourceLocation PUDDLE =
            ResourceLocation.fromNamespaceAndPath("tornado", "textures/puddle.png");
    private static final ResourceLocation RING =
            ResourceLocation.fromNamespaceAndPath("tornado", "textures/ring.png");
    private static float wet;
    private static int ticks;
    private static final List<Vec3> puddles = new ArrayList<>();

    private static final ResourceLocation PUFF =
            ResourceLocation.fromNamespaceAndPath("tornado", "textures/puff.png");

    private static final class Stone {
        double x, y, z, vx, vy, vz, floor;
        float size;
        int age, bounces;
    }

    private static final class Strike {
        double x, y, z;
        int age, seed;
        boolean toGround;
    }

    private static final List<Stone> stones = new ArrayList<>();
    private static final List<Strike> strikes = new ArrayList<>();
    private static final Set<Integer> seen = new HashSet<>();

    static void init() {
        // runs after the clouds are drawn, so flashes light them up
        WorldRenderEvents.AFTER_TRANSLUCENT.register(Weather::renderStorm);
        // hide the normal white clouds; ours are drawn instead
        DimensionRenderingRegistry.registerCloudRenderer(Level.OVERWORLD, ctx -> {});
        ClientTickEvents.END_CLIENT_TICK.register(Weather::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> { wet = 0; puddles.clear(); stones.clear(); strikes.clear(); seen.clear(); });
    }

    private static void tick(Minecraft mc) {
        ClientLevel level = mc.level;
        if (level == null || mc.player == null || mc.isPaused()) return;
        ticks++;
        boolean raining = level.getRainLevel(1f) > 0.2f;
        // about 60 seconds to fill, slower to dry
        wet = Mth.clamp(wet + (raining ? 1f / 1200 : -1f / 2400), 0f, 1f);
        BlockPos me = mc.player.blockPosition();
        if (ticks % 20 == 0) findPuddles(level, me);

        if (raining && !puddles.isEmpty()) {
            for (int i = 0; i < 12; i++) {
                Vec3 p = puddles.get(level.random.nextInt(puddles.size()));
                level.addParticle(ParticleTypes.RAIN, p.x + level.random.nextDouble() - 0.5,
                        p.y + 0.05, p.z + level.random.nextDouble() - 0.5, 0, 0, 0);
            }
        }
        boolean storm = TornadoClient.stormNear(me.getX(), me.getZ());
        if (storm) {
            for (int i = 0; i < 25 && stones.size() < 900; i++) {
                double x = me.getX() + (level.random.nextDouble() - 0.5) * 40;
                double z = me.getZ() + (level.random.nextDouble() - 0.5) * 40;
                double floor = level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(x), Mth.floor(z));
                double y = Math.max(floor, me.getY()) + 12 + level.random.nextDouble() * 10;
                Stone h = new Stone();
                h.x = x; h.y = y; h.z = z; h.floor = floor;
                h.vx = 0.12; h.vy = -0.9;
                float r = level.random.nextFloat();
                h.size = 0.04f + r * r * r * 0.14f; // mostly small, a few big ones
                stones.add(h);
            }
        }
        for (Iterator<Stone> it = stones.iterator(); it.hasNext(); ) {
            Stone h = it.next();
            h.age++;
            h.vy -= 0.04;
            h.x += h.vx; h.y += h.vy; h.z += h.vz;
            if (h.y <= h.floor + h.size && h.vy < 0) {
                h.y = h.floor + h.size;
                if (h.bounces++ < 2 && h.vy < -0.15) {
                    h.vy = -h.vy * 0.35;
                    h.vx = (level.random.nextDouble() - 0.5) * 0.25;
                    h.vz = (level.random.nextDouble() - 0.5) * 0.25;
                    if (level.random.nextInt(60) == 0) {
                        level.playLocalSound(h.x, h.y, h.z, SoundEvents.CALCITE_HIT,
                                SoundSource.WEATHER, 0.5f, 1.6f, false);
                    }
                } else {
                    h.vx = h.vy = h.vz = 0;
                }
            }
            if (h.age > 160) it.remove();
        }

        for (Entity e : level.entitiesForRendering()) {
            if (e instanceof LightningBolt && seen.add(e.getId())) {
                addStrike(level, e.getX(), e.getY(), e.getZ(), true);
            }
        }
        if (storm && level.random.nextInt(25) == 0) { // flashes inside the cloud
            addStrike(level, me.getX() + (level.random.nextDouble() - 0.5) * 160, 0,
                    me.getZ() + (level.random.nextDouble() - 0.5) * 160, false);
        }
        strikes.removeIf(k -> ++k.age > 12);
    }

    private static void addStrike(ClientLevel level, double x, double y, double z, boolean ground) {
        Strike k = new Strike();
        k.x = x; k.y = y; k.z = z; k.toGround = ground;
        k.seed = level.random.nextInt(100000);
        strikes.add(k);
    }

    private static void renderStorm(WorldRenderContext ctx) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || stones.isEmpty() && strikes.isEmpty()) return;
        Vec3 cam = ctx.camera().getPosition();
        Matrix4f m = ctx.matrixStack().last().pose();
        float partial = ctx.tickCounter().getGameTimeDeltaPartialTick(false);
        Vector3f right = new Vector3f(1, 0, 0).rotate(ctx.camera().rotation());
        Vector3f up = new Vector3f(0, 1, 0).rotate(ctx.camera().rotation());

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);

        // hail: round ice, stretched into a streak while falling fast
        RenderSystem.setShaderTexture(0, PUDDLE);
        BufferBuilder b = begin();
        for (Stone h : stones) {
            float x = (float) (h.x + h.vx * partial - cam.x);
            float y = (float) (h.y + h.vy * partial - cam.y);
            float z = (float) (h.z + h.vz * partial - cam.z);
            float tall = h.size + (float) Math.max(0, -h.vy - 0.3) * 0.25f;
            quad(b, m, x, y, z, new Vector3f(right).mul(h.size), new Vector3f(0, tall, 0),
                    230, 240, 255, 235);
        }
        end(b);

        // lightning: additive blending makes it glow
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        RenderSystem.setShaderTexture(0, PUFF);
        b = begin();
        for (Strike k : strikes) {
            float fade = flicker(k, partial);
            for (int i = 0; i < 14; i++) {
                float spread = i < 3 ? 6 : 30;
                float x = (float) (k.x - cam.x) + (TornadoClient.rand(k.seed + i, 30) - 0.5f) * spread;
                float y = (float) (148 - cam.y) + TornadoClient.rand(k.seed + i, 31) * 12;
                float z = (float) (k.z - cam.z) + (TornadoClient.rand(k.seed + i, 32) - 0.5f) * spread;
                float size = i < 3 ? 14 : 20;
                quad(b, m, x, y, z, new Vector3f(right).mul(size), new Vector3f(up).mul(size),
                        255, i < 3 ? 245 : 190, i < 3 ? 215 : 120, (int) ((i < 3 ? 230 : 120) * fade));
            }
        }
        end(b);
        RenderSystem.setShaderTexture(0, PUDDLE);
        b = begin();
        for (Strike k : strikes) {
            if (!k.toGround) continue;
            int alpha = (int) (255 * flicker(k, partial));
            Vec3 top = new Vec3(k.x - cam.x, 148 - cam.y, k.z - cam.z);
            Vec3 bottom = new Vec3(k.x - cam.x, k.y - cam.y, k.z - cam.z);
            fork(b, m, top, bottom, 0.9f, k.seed, 2, alpha);
        }
        end(b);

        RenderSystem.defaultBlendFunc();
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    private static float flicker(Strike k, float partial) {
        float fade = Math.max(0, 1 - (k.age + partial) / 12f);
        return k.age % 4 == 2 ? fade * 0.35f : fade;
    }

    /** A jagged bolt that splits into thinner branches. */
    private static void fork(BufferBuilder b, Matrix4f m, Vec3 from, Vec3 to, float width,
                             int seed, int depth, int alpha) {
        Vec3 last = from;
        int steps = 12;
        for (int i = 1; i <= steps; i++) {
            double jag = from.distanceTo(to) * 0.05;
            Vec3 next = from.lerp(to, i / (double) steps);
            if (i < steps) {
                next = next.add((TornadoClient.rand(seed + i, 33) - 0.5) * jag * 2,
                        (TornadoClient.rand(seed + i, 34) - 0.5) * jag,
                        (TornadoClient.rand(seed + i, 35) - 0.5) * jag * 2);
            }
            Vec3 side = next.subtract(last).cross(last).normalize().scale(width);
            corner(b, m, last.subtract(side), 0, 0.5f, alpha);
            corner(b, m, last.add(side), 1, 0.5f, alpha);
            corner(b, m, next.add(side), 1, 0.5f, alpha);
            corner(b, m, next.subtract(side), 0, 0.5f, alpha);
            if (depth > 0 && i % 3 == 0 && i < steps) {
                double len = from.distanceTo(to) * 0.3;
                Vec3 tip = next.add((TornadoClient.rand(seed + i, 36) - 0.5) * len * 2, -len * 0.7,
                        (TornadoClient.rand(seed + i, 37) - 0.5) * len * 2);
                fork(b, m, next, tip, width * 0.5f, seed + i * 101, depth - 1, alpha);
            }
            last = next;
        }
    }

    private static void corner(BufferBuilder b, Matrix4f m, Vec3 p, float u, float v, int alpha) {
        b.addVertex(m, (float) p.x, (float) p.y, (float) p.z).setUv(u, v).setColor(235, 235, 255, alpha);
    }

    private static BufferBuilder begin() {
        return Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
    }

    private static void end(BufferBuilder b) {
        MeshData mesh = b.build();
        if (mesh != null) BufferUploader.drawWithShader(mesh);
    }

    private static void quad(BufferBuilder b, Matrix4f m, float x, float y, float z, Vector3f r, Vector3f u,
                             int red, int green, int blue, int alpha) {
        b.addVertex(m, x - r.x - u.x, y - r.y - u.y, z - r.z - u.z).setUv(0, 1).setColor(red, green, blue, alpha);
        b.addVertex(m, x - r.x + u.x, y - r.y + u.y, z - r.z + u.z).setUv(0, 0).setColor(red, green, blue, alpha);
        b.addVertex(m, x + r.x + u.x, y + r.y + u.y, z + r.z + u.z).setUv(1, 0).setColor(red, green, blue, alpha);
        b.addVertex(m, x + r.x - u.x, y + r.y - u.y, z + r.z - u.z).setUv(1, 1).setColor(red, green, blue, alpha);
    }

    private static void findPuddles(ClientLevel level, BlockPos me) {
        puddles.clear();
        if (wet <= 0) return;
        for (int x = me.getX() - 28; x <= me.getX() + 28; x++) {
            for (int z = me.getZ() - 28; z <= me.getZ() + 28; z++) {
                if (TornadoClient.rand(x * 31 + z * 7919, 20) > 0.05f
                        && TornadoClient.rand((x >> 2) * 31 + (z >> 2) * 7919, 29) > 0.18f) continue;
                if (TornadoClient.rand(x * 31 + z * 7919, 38) > 0.55f) continue;
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                BlockPos below = new BlockPos(x, y - 1, z);
                BlockState s = level.getBlockState(below);
                if (s.getFluidState().isEmpty() && s.isFaceSturdy(level, below, Direction.UP)) {
                    puddles.add(new Vec3(x + 0.5, y, z + 0.5));
                }
            }
        }
    }

    private static void flat(BufferBuilder b, Matrix4f m, float x, float y, float z, float size,
                             int red, int green, int blue, int alpha) {
        quad(b, m, x, y, z, new Vector3f(size, 0, 0), new Vector3f(0, 0, size), red, green, blue, alpha);
    }

    static void renderGroundAndSky(WorldRenderContext ctx, List<TornadoClient.Puff> puffs) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || level.dimension() != Level.OVERWORLD) return;
        Vec3 cam = ctx.camera().getPosition();
        float time = ticks + ctx.tickCounter().getGameTimeDeltaPartialTick(false);

        // sky: same puffs and colour as the tornado cloud
        double drift = time * 0.04;
        int cx = Mth.floor((cam.x - drift) / 24), cz = Mth.floor(cam.z / 24);
        for (int gx = cx - 7; gx <= cx + 7; gx++) {
            for (int gz = cz - 7; gz <= cz + 7; gz++) {
                int id = gx * 73856 + gz * 19349;
                if (TornadoClient.rand(id, 21) > 0.65f) continue;
                for (int i = 0; i < 6; i++) {
                    TornadoClient.add(puffs,
                            (float) (gx * 24 + TornadoClient.rand(id + i, 22) * 24 + drift - cam.x),
                            (float) (145 + TornadoClient.rand(id + i, 23) * 10 - cam.y),
                            (float) (gz * 24 + TornadoClient.rand(id + i, 24) * 24 - cam.z),
                            9 + TornadoClient.rand(id + i, 25) * 7,
                            45 + (int) (TornadoClient.rand(id + i, 26) * 35), 150);
                }
            }
        }

        if (puddles.isEmpty()) return;

        Matrix4f m = ctx.matrixStack().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        draw(m, cam, PUDDLE, time, false);
        if (level.getRainLevel(1f) > 0.2f) draw(m, cam, RING, time, true);
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    private static void draw(Matrix4f m, Vec3 cam, ResourceLocation tex, float time, boolean ripple) {
        RenderSystem.setShaderTexture(0, tex);
        BufferBuilder b = Tesselator.getInstance()
                .begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        Vec3 sky = Minecraft.getInstance().level.getSkyColor(cam, 0);
        for (Vec3 p : puddles) {
            int id = Mth.floor(p.x) * 31 + Mth.floor(p.z) * 7919;
            float full = wet * (0.55f + TornadoClient.rand(id, 27) * 0.55f);
            float px = (float) (p.x - cam.x), pz = (float) (p.z - cam.z);
            float py = (float) (p.y - cam.y) + 0.01f + TornadoClient.rand(id, 39) * 0.004f;
            if (ripple) {
                for (int i = 0; i < 4; i++) {
                    float t = time / 14f + TornadoClient.rand(id + i, 28);
                    int cycle = id + i * 977 + (int) t;
                    float life = t % 1f;
                    flat(b, m, px + (TornadoClient.rand(cycle, 40) - 0.5f) * full,
                            py + 0.012f, pz + (TornadoClient.rand(cycle, 41) - 0.5f) * full,
                            0.05f + life * 0.35f, 225, 235, 250, (int) (220 * (1 - life)));
                }
            } else {
                // dark wet edge, then a brighter sheet tinted by the sky
                flat(b, m, px, py, pz, full * 1.15f, 25, 30, 38, 150);
                flat(b, m, px, py + 0.004f, pz, full * 0.85f,
                        (int) (60 + sky.x * 150), (int) (65 + sky.y * 150), (int) (75 + sky.z * 160), 165);
            }
        }
        BufferUploader.drawWithShader(b.buildOrThrow());
    }
}
