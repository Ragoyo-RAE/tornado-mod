package com.tornado;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.*;

/** Client-only rain drops, round hail, and rippling puddles. */
final class WeatherFx {
    // lower these if FPS drops
    private static final int MAX_DROPS = 500, MAX_HAIL = 120, MAX_PUDDLES = 45;
    private static final int SIDES = 32, RINGS = 8;

    private static final class Drop { double x, y, z, py, floor, speed; }
    private static final class Hail { double x, y, z, px, py, pz, vx, vy, vz, floor; int bounces; float size; }
    private static final class Ripple { double x, z; float max; int age; }
    private static final class Puddle {
        double x, y, z;
        float size;                      // 0 = dry, 1 = full
        final float[] edge = new float[SIDES];
        final List<Ripple> ripples = new ArrayList<>();
    }

    private static final List<Drop> DROPS = new ArrayList<>();
    private static final List<Hail> HAIL = new ArrayList<>();
    private static final List<Puddle> PUDDLES = new ArrayList<>();
    private static final RandomSource RAND = RandomSource.create();
    private static ClientLevel world;
    private static int time;

    static void clear() {
        DROPS.clear();
        HAIL.clear();
        PUDDLES.clear();
    }

    private static int top(ClientLevel level, double x, double z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(x), Mth.floor(z));
    }

    /** Is there a flat, solid, dry surface at exactly height y here? */
    private static boolean flat(ClientLevel level, double x, double y, double z) {
        if (top(level, x, z) != Mth.floor(y)) return false;
        BlockPos below = BlockPos.containing(x, y - 1, z);
        BlockState s = level.getBlockState(below);
        return s.getFluidState().isEmpty() && s.isFaceSturdy(level, below, Direction.UP);
    }

    static void tick(Minecraft mc, float storm) {
        ClientLevel level = mc.level;
        if (level != world) { clear(); world = level; }
        if (level == null || mc.player == null) return;
        time++;
        double cx = mc.player.getX(), cy = mc.player.getY(), cz = mc.player.getZ();
        boolean raining = storm > 0.05f;

        // rain: 0.375 to 0.5 blocks a tick, about the pace of vanilla rain
        for (int i = 0; raining && i < 40 && DROPS.size() < MAX_DROPS * storm; i++) {
            Drop d = new Drop();
            d.x = cx + (RAND.nextDouble() - 0.5) * 30;
            d.z = cz + (RAND.nextDouble() - 0.5) * 30;
            d.floor = top(level, d.x, d.z);
            d.y = d.py = cy + 6 + RAND.nextDouble() * 12;
            d.speed = 0.375 + RAND.nextDouble() * 0.125;
            if (d.y > d.floor) DROPS.add(d);
        }
        DROPS.removeIf(d -> {
            d.py = d.y;
            d.y -= d.speed;
            return d.y <= d.floor || d.y < cy - 12;
        });

        // hail
        for (int i = 0; storm > 0.4f && i < 4 && HAIL.size() < MAX_HAIL; i++) {
            Hail h = new Hail();
            h.x = h.px = cx + (RAND.nextDouble() - 0.5) * 30;
            h.z = h.pz = cz + (RAND.nextDouble() - 0.5) * 30;
            h.floor = top(level, h.x, h.z);
            h.y = h.py = cy + 8 + RAND.nextDouble() * 12;
            h.vy = -0.6;
            h.size = 0.05f + RAND.nextFloat() * 0.06f;
            if (h.y > h.floor) HAIL.add(h);
        }
        HAIL.removeIf(h -> {
            h.px = h.x; h.py = h.y; h.pz = h.z;
            h.vy -= 0.04;
            h.x += h.vx; h.y += h.vy; h.z += h.vz;
            if (h.y < h.floor + h.size) {
                h.y = h.floor + h.size;
                h.vy = -h.vy * 0.3;
                h.vx = (RAND.nextDouble() - 0.5) * 0.2;
                h.vz = (RAND.nextDouble() - 0.5) * 0.2;
                h.bounces++;
            }
            return h.bounces > 2 || h.y < cy - 20;
        });

        // new puddles with a wobbly outline
        if (raining && time % 8 == 0 && PUDDLES.size() < MAX_PUDDLES) makePuddle(level, cx, cz);

        for (Puddle p : PUDDLES) {
            p.size = Mth.clamp(p.size + (raining ? 0.0025f : -0.0008f), 0, 1);
            p.ripples.removeIf(r -> ++r.age > 14);
            if (raining && p.ripples.size() < 7 && RAND.nextFloat() < 0.5f) {
                float a = RAND.nextFloat() * Mth.TWO_PI;
                int side = (int) (a / Mth.TWO_PI * SIDES) % SIDES;
                float reach = p.edge[side] * p.size;
                float dist = Mth.sqrt(RAND.nextFloat()) * reach * 0.8f;
                Ripple r = new Ripple();
                r.x = p.x + Mth.cos(a) * dist;
                r.z = p.z + Mth.sin(a) * dist;
                r.max = Math.min(0.35f, (reach - dist) * 0.8f);   // stay inside the water
                if (r.max > 0.08f) p.ripples.add(r);
            }
        }
        // remove dried, far away, or destroyed puddles
        PUDDLES.removeIf(p -> (!raining && p.size <= 0)
                || Math.abs(p.x - cx) > 40 || Math.abs(p.z - cz) > 40
                || (time % 20 == 0 && !flat(level, p.x, p.y, p.z)));
    }

    private static void makePuddle(ClientLevel level, double cx, double cz) {
        Puddle p = new Puddle();
        p.x = cx + (RAND.nextDouble() - 0.5) * 40;
        p.z = cz + (RAND.nextDouble() - 0.5) * 40;
        p.y = top(level, p.x, p.z);
        if (!flat(level, p.x, p.y, p.z)) return;
        for (Puddle o : PUDDLES) {
            double dx = o.x - p.x, dz = o.z - p.z;
            if (dx * dx + dz * dz < 9) return;   // do not stack
        }
        float base = 0.7f + RAND.nextFloat() * 0.9f;
        float s1 = RAND.nextFloat() * Mth.TWO_PI, s2 = RAND.nextFloat() * Mth.TWO_PI;
        for (int i = 0; i < SIDES; i++) {
            float a = i * Mth.TWO_PI / SIDES;
            float want = base * (1 + 0.25f * Mth.sin(2 * a + s1) + 0.15f * Mth.sin(5 * a + s2));
            float r = 0;
            // stop at steps, holes and walls so water never floats
            while (r < want) {
                float next = Math.min(want, r + 0.2f);
                if (!flat(level, p.x + Mth.cos(a) * next, p.y, p.z + Mth.sin(a) * next)) break;
                r = next;
            }
            p.edge[i] = r;
        }
        PUDDLES.add(p);
    }

    static void render(WorldRenderContext ctx) {
        if (world == null || DROPS.isEmpty() && HAIL.isEmpty() && PUDDLES.isEmpty()) return;
        Vec3 cam = ctx.camera().getPosition();
        float partial = ctx.tickCounter().getGameTimeDeltaPartialTick(false);
        Matrix4f m = ctx.matrixStack().last().pose();
        Vector3f right = new Vector3f(1, 0, 0).rotate(ctx.camera().rotation());
        Vector3f up = new Vector3f(0, 1, 0).rotate(ctx.camera().rotation());
        Vec3 sky = world.getSkyColor(cam, partial);
        float light = world.getSkyDarken(partial);
        float t = (time + partial) / 20f;

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferBuilder b = Tesselator.getInstance()
                .begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);

        for (Puddle p : PUDDLES) puddle(b, m, p, cam, sky, light, t);

        for (Puddle p : PUDDLES) {
            float y = (float) (p.y + 0.02 - cam.y);
            for (Ripple r : p.ripples) {
                float life = (r.age + partial) / 15f;
                int alpha = (int) (150 * Mth.clamp(1 - life, 0, 1));
                ring(b, m, (float) (r.x - cam.x), y, (float) (r.z - cam.z), r.max * life, light, alpha);
            }
        }

        for (Drop d : DROPS) {
            float x = (float) (d.x - cam.x), z = (float) (d.z - cam.z);
            float y = (float) (Mth.lerp(partial, d.py, d.y) - cam.y);
            float wx = right.x * 0.012f, wz = right.z * 0.012f;
            int r = (int) (170 * light), g = (int) (195 * light), bl = (int) (235 * light);
            v(b, m, x - wx, y, z - wz, r, g, bl, 170);
            v(b, m, x + wx, y, z + wz, r, g, bl, 170);
            v(b, m, x, y + 0.55f, z, r, g, bl, 0);
        }

        for (Hail h : HAIL) {
            float x = (float) (Mth.lerp(partial, h.px, h.x) - cam.x);
            float y = (float) (Mth.lerp(partial, h.py, h.y) - cam.y);
            float z = (float) (Mth.lerp(partial, h.pz, h.z) - cam.z);
            int c = (int) (235 * light), e = (int) (165 * light);
            for (int i = 0; i < 12; i++) {       // round disc facing the camera
                float a = i * Mth.TWO_PI / 12, a2 = (i + 1) * Mth.TWO_PI / 12;
                v(b, m, x, y, z, c, c, c, 255);
                for (float g : new float[]{a, a2}) {
                    float u = Mth.cos(g) * h.size, w = Mth.sin(g) * h.size;
                    v(b, m, x + right.x * u + up.x * w, y + right.y * u + up.y * w,
                            z + right.z * u + up.z * w, e, e, (int) (185 * light), 255);
                }
            }
        }

        MeshData mesh = b.build();
        if (mesh != null) BufferUploader.drawWithShader(mesh);
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    private static void puddle(BufferBuilder b, Matrix4f m, Puddle p, Vec3 cam, Vec3 sky,
                               float light, float t) {
        for (int ring = 0; ring < RINGS; ring++) {
            for (int i = 0; i < SIDES; i++) {
                int j = (i + 1) % SIDES;
                water(b, m, p, ring, i, cam, sky, light, t);
                water(b, m, p, ring + 1, i, cam, sky, light, t);
                water(b, m, p, ring + 1, j, cam, sky, light, t);
                water(b, m, p, ring, i, cam, sky, light, t);
                water(b, m, p, ring + 1, j, cam, sky, light, t);
                water(b, m, p, ring, j, cam, sky, light, t);
            }
        }
    }

    /** One water vertex: dark when seen from above, sky-bright at low angles, with glints. */
    private static void water(BufferBuilder b, Matrix4f m, Puddle p, int ring, int side, Vec3 cam,
                              Vec3 sky, float light, float t) {
        float f = ring / (float) RINGS;
        float a = side * Mth.TWO_PI / SIDES;
        double wx = p.x + Mth.cos(a) * p.edge[side] * p.size * f;
        double wz = p.z + Mth.sin(a) * p.edge[side] * p.size * f;

        // tilted surface from two crossing waves
        float nx = 0.07f * Mth.sin((float) (wx * 5.3) + t * 3.1f);
        float nz = 0.07f * Mth.sin((float) (wz * 6.1) - t * 2.6f);
        Vec3 n = new Vec3(nx, 1, nz).normalize();
        Vec3 view = new Vec3(cam.x - wx, cam.y - p.y, cam.z - wz).normalize();
        double facing = Math.max(0, n.dot(view));
        double fresnel = 0.08 + 0.92 * Math.pow(1 - facing, 3);
        Vec3 bounce = n.scale(2 * facing).subtract(view);
        double glint = Math.pow(Math.max(0, bounce.dot(new Vec3(0.3, 0.9, 0.3).normalize())), 80) * light;

        int r = color(Mth.lerp(fresnel, 0.05 * light, sky.x) + glint);
        int g = color(Mth.lerp(fresnel, 0.09 * light, sky.y) + glint);
        int bl = color(Mth.lerp(fresnel, 0.12 * light, sky.z) + glint);
        int alpha = ring == RINGS ? 0 : (int) (255 * Math.min(0.9, 0.45 + fresnel * 0.5 + glint));
        v(b, m, (float) (wx - cam.x), (float) (p.y + 0.012 - cam.y), (float) (wz - cam.z), r, g, bl, alpha);
    }

    private static void ring(BufferBuilder b, Matrix4f m, float x, float y, float z, float radius,
                             float light, int alpha) {
        int r = (int) (200 * light), g = (int) (220 * light), bl = (int) (240 * light);
        float in = Math.max(0, radius - 0.025f);
        for (int i = 0; i < 16; i++) {
            float a = i * Mth.TWO_PI / 16, c = (i + 1) * Mth.TWO_PI / 16;
            float ax = Mth.cos(a), az = Mth.sin(a), cx = Mth.cos(c), cz = Mth.sin(c);
            v(b, m, x + ax * in, y, z + az * in, r, g, bl, 0);
            v(b, m, x + ax * radius, y, z + az * radius, r, g, bl, alpha);
            v(b, m, x + cx * radius, y, z + cz * radius, r, g, bl, alpha);
            v(b, m, x + ax * in, y, z + az * in, r, g, bl, 0);
            v(b, m, x + cx * radius, y, z + cz * radius, r, g, bl, alpha);
            v(b, m, x + cx * in, y, z + cz * in, r, g, bl, 0);
        }
    }

    private static int color(double c) {
        return (int) (Mth.clamp(c, 0, 1) * 255);
    }

    private static void v(BufferBuilder b, Matrix4f m, float x, float y, float z,
                          int r, int g, int bl, int a) {
        b.addVertex(m, x, y, z).setColor(r, g, bl, a);
    }
}
