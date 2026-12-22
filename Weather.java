package com.tornado;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.DimensionRenderingRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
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

    static void init() {
        // hide the normal white clouds; ours are drawn instead
        DimensionRenderingRegistry.registerCloudRenderer(Level.OVERWORLD, ctx -> {});
        ClientTickEvents.END_CLIENT_TICK.register(Weather::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> { wet = 0; puddles.clear(); });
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
        if (TornadoClient.stormNear(me.getX(), me.getZ())) {
            ItemParticleOption hail = new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(Items.SNOWBALL));
            for (int i = 0; i < 40; i++) {
                double x = me.getX() + (level.random.nextDouble() - 0.5) * 36;
                double z = me.getZ() + (level.random.nextDouble() - 0.5) * 36;
                double y = me.getY() + 10 + level.random.nextDouble() * 6;
                if (level.canSeeSky(BlockPos.containing(x, y, z))) {
                    level.addParticle(hail, x, y, z, 0, -0.9, 0);
                }
            }
        }
    }

    private static void findPuddles(ClientLevel level, BlockPos me) {
        puddles.clear();
        if (wet <= 0) return;
        for (int x = me.getX() - 28; x <= me.getX() + 28; x++) {
            for (int z = me.getZ() - 28; z <= me.getZ() + 28; z++) {
                if (TornadoClient.rand(x * 31 + z * 7919, 20) > 0.07f) continue;
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                BlockPos below = new BlockPos(x, y - 1, z);
                BlockState s = level.getBlockState(below);
                if (s.getFluidState().isEmpty() && s.isFaceSturdy(level, below, Direction.UP)) {
                    puddles.add(new Vec3(x + 0.5, y, z + 0.5));
                }
            }
        }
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
        for (Vec3 p : puddles) {
            int id = Mth.floor(p.x) * 31 + Mth.floor(p.z) * 7919;
            float size = wet * (0.4f + TornadoClient.rand(id, 27) * 0.5f);
            int alpha = 170;
            if (ripple) {
                float life = (time / 16f + TornadoClient.rand(id, 28)) % 1f;
                size *= life * 0.8f;
                alpha = (int) (200 * (1 - life));
            }
            float x = (float) (p.x - cam.x), z = (float) (p.z - cam.z);
            float y = (float) (p.y - cam.y) + (ripple ? 0.02f : 0.01f);
            b.addVertex(m, x - size, y, z - size).setUv(0, 0).setColor(150, 175, 205, alpha);
            b.addVertex(m, x - size, y, z + size).setUv(0, 1).setColor(150, 175, 205, alpha);
            b.addVertex(m, x + size, y, z + size).setUv(1, 1).setColor(150, 175, 205, alpha);
            b.addVertex(m, x + size, y, z - size).setUv(1, 0).setColor(150, 175, 205, alpha);
        }
        BufferUploader.drawWithShader(b.buildOrThrow());
    }
}
