package com.tornado;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.*;

public class TornadoClient implements ClientModInitializer {
    private static final ResourceLocation PUFF =
            ResourceLocation.fromNamespaceAndPath("tornado", "textures/puff.png");
    // particle counts: funnel, ground dust, storm cloud. Lower these if FPS drops.
    private static final int FUNNEL = 1800, DUST = 700, CLOUD = 600;
    private static final float HEIGHT = 75;

    private static final class View {
        double x, y, z, px, py, pz, tx, ty, tz;
        float form, targetForm;
        int ef, age;
    }

    record Puff(float x, float y, float z, float size, int shade, int alpha, double dist) {}

    private static final Map<Integer, View> VIEWS = new HashMap<>();

    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(TornadoPayload.TYPE, (p, ctx) -> {
            if (!p.alive()) { VIEWS.remove(p.id()); return; }
            View v = VIEWS.computeIfAbsent(p.id(), k -> {
                View n = new View();
                n.x = n.px = p.x(); n.y = n.py = p.y(); n.z = n.pz = p.z();
                n.form = p.form();
                return n;
            });
            v.tx = p.x(); v.ty = p.y(); v.tz = p.z();
            v.ef = p.ef(); v.targetForm = p.form();
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.isPaused()) return;
            float storm = 0;
            for (View v : VIEWS.values()) storm = Math.max(storm, v.targetForm);
            WeatherFx.tick(mc, storm);
            for (View v : VIEWS.values()) {
                v.age++;
                v.px = v.x; v.py = v.y; v.pz = v.z;
                v.x += (v.tx - v.x) * 0.5;
                v.y += (v.ty - v.y) * 0.5;
                v.z += (v.tz - v.z) * 0.5;
                v.form += (v.targetForm - v.form) * 0.3f;
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> {
            VIEWS.clear();
            WeatherFx.clear();
        });
        WorldRenderEvents.AFTER_TRANSLUCENT.register(TornadoClient::render);
        Weather.init();
    }

    static boolean stormNear(double x, double z) {
        return VIEWS.values().stream().anyMatch(v -> Math.hypot(v.x - x, v.z - z) < 150);
    }

    static float rand(int i, int salt) {
        int h = i * 374761393 + salt * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 0xFFFF) / 65535f;
    }

    private static void render(WorldRenderContext ctx) {
        Camera camera = ctx.camera();
        Vec3 cam = camera.getPosition();
        float partial = ctx.tickCounter().getGameTimeDeltaPartialTick(false);
        List<Puff> puffs = new ArrayList<>();
        Weather.renderGroundAndSky(ctx, puffs);
        WeatherFx.render(ctx);

        for (View v : VIEWS.values()) {
            float ox = (float) (Mth.lerp(partial, v.px, v.x) - cam.x);
            float oy = (float) (Mth.lerp(partial, v.py, v.y) - cam.y);
            float oz = (float) (Mth.lerp(partial, v.pz, v.z) - cam.z);
            float t = (v.age + partial) / 20f;
            float radius = Tornado.RADIUS[v.ef];
            float spin = 0.5f + v.ef * 0.14f;

            // stage 1: cloud gathers. stage 2: funnel drops. stage 3: dust + widening
            float cloud = Mth.clamp(v.form / 0.3f, 0, 1);
            float drop = Mth.clamp((v.form - 0.25f) / 0.4f, 0, 1);
            float wide = Mth.clamp((v.form - 0.55f) / 0.45f, 0, 1);

            for (int i = 0; i < CLOUD; i++) {
                float r = Mth.sqrt(rand(i, 1)) * (radius * 2.5f + 15);
                float a = rand(i, 2) * Mth.TWO_PI + t * spin * 0.15f;
                add(puffs, ox + Mth.cos(a) * r, oy + HEIGHT + rand(i, 3) * 10, oz + Mth.sin(a) * r,
                        7 + rand(i, 4) * 6, 45 + (int) (rand(i, 5) * 35), (int) (150 * cloud));
            }
            for (int i = 0; i < FUNNEL; i++) {
                float h = (rand(i, 6) + t * 0.08f * spin) % 1f;   // dust rises
                if (h < 1 - drop) continue;                       // not reached the ground yet
                float core = radius * (0.12f + 0.3f * wide) + radius * 1.1f * h * h;
                float r = core * (0.7f + 0.4f * rand(i, 7));
                float a = rand(i, 8) * Mth.TWO_PI + t * spin * (2.2f - h);
                float sway = h * (1 - h) * 14;
                add(puffs, ox + Mth.cos(a) * r + Mth.sin(t * 0.4f + h * 3) * sway,
                        oy + h * HEIGHT,
                        oz + Mth.sin(a) * r + Mth.cos(t * 0.3f + h * 4) * sway,
                        1.2f + core * 0.22f + rand(i, 9),
                        70 + (int) (h * -20 + rand(i, 10) * 50), 170);
            }
            for (int i = 0; i < DUST; i++) {
                float life = (rand(i, 11) + t * 0.25f) % 1f;
                float r = radius * (0.3f + rand(i, 12) * 1.4f);
                float a = rand(i, 13) * Mth.TWO_PI + t * spin * 1.6f;
                add(puffs, ox + Mth.cos(a) * r, oy + life * life * radius * 0.8f, oz + Mth.sin(a) * r,
                        1.5f + life * radius * 0.2f,
                        95 + (int) (rand(i, 14) * 40), (int) (140 * wide * (1 - life)));
            }
        }
        if (puffs.isEmpty()) return;
        puffs.sort(Comparator.comparingDouble(Puff::dist).reversed());

        Vector3f right = new Vector3f(1, 0, 0).rotate(camera.rotation());
        Vector3f up = new Vector3f(0, 1, 0).rotate(camera.rotation());
        Matrix4f m = ctx.matrixStack().last().pose();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        RenderSystem.setShaderTexture(0, PUFF);
        BufferBuilder b = Tesselator.getInstance()
                .begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        for (Puff p : puffs) {
            corner(b, m, p, right, up, -1, -1, 0, 1);
            corner(b, m, p, right, up, -1, 1, 0, 0);
            corner(b, m, p, right, up, 1, 1, 1, 0);
            corner(b, m, p, right, up, 1, -1, 1, 1);
        }
        BufferUploader.drawWithShader(b.buildOrThrow());
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    static void add(List<Puff> list, float x, float y, float z, float size, int shade, int alpha) {
        if (alpha > 3) list.add(new Puff(x, y, z, size, shade, alpha, x * x + y * y + z * z));
    }

    private static void corner(BufferBuilder b, Matrix4f m, Puff p, Vector3f r, Vector3f u,
                               int sr, int su, float tu, float tv) {
        float s = p.size();
        b.addVertex(m, p.x() + (r.x * sr + u.x * su) * s,
                        p.y() + (r.y * sr + u.y * su) * s,
                        p.z() + (r.z * sr + u.z * su) * s)
                .setUv(tu, tv)
                .setColor(p.shade(), (int) (p.shade() * 0.95f), (int) (p.shade() * 0.9f), p.alpha());
    }
}
