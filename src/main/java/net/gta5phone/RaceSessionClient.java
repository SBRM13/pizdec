package net.gta5phone;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.List;

/**
 * Handles active race client visuals & mechanics:
 * - Countdown 3 -> 2 -> 1 -> 0 with one-time W turbo start boost
 * - Personal 3D checkpoint (glowing yellow semicircle + floating cyan arrow pointing to next CP)
 * - Dismount lock during active race
 * - 3-second black respawn screen if vehicle is destroyed or lost
 */
public final class RaceSessionClient {
    public enum Phase {
        INACTIVE,
        COUNTDOWN,
        RACING,
        RESPAWN_BLACK
    }

    private static Phase phase = Phase.INACTIVE;
    private static float countdownTimer = 3.0f;
    private static float zeroWindowTimer = 0.0f;
    private static boolean boostUsed = false;
    private static float boostBannerTimer = 0.0f;
    private static int lastCountdownShown = -1;

    private static float respawnTimer = 0.0f;
    private static int currentCheckpoint = 0;
    private static int lastPassedCheckpoint = 0;
    private static boolean wasRidingCar = false;
    private static long lastNanos = System.nanoTime();
    private static float animTime = 0.0f;

    private RaceSessionClient() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(RaceSessionClient::onTick);
        HudRenderCallback.EVENT.register(RaceSessionClient::onHudRender);
        WorldRenderEvents.AFTER_TRANSLUCENT.register(RaceSessionClient::onWorldRender);
    }

    public static void beginRaceFromBetting(MinecraftClient client) {
        if (client == null) {
            return;
        }
        // Generate track & spawn host into race if running integrated singleplayer server
        MinecraftServer server = client.getServer();
        if (server != null && client.player != null) {
            server.execute(() -> {
                ServerPlayerEntity sp = server.getPlayerManager().getPlayer(client.player.getUuid());
                if (sp != null) {
                    RaceTrackManager.ensureTrackAndStart(server, sp);
                }
            });
        }

        phase = Phase.COUNTDOWN;
        countdownTimer = 3.6f;
        zeroWindowTimer = 0.0f;
        boostUsed = false;
        boostBannerTimer = 0.0f;
        lastCountdownShown = 4;
        currentCheckpoint = 0;
        lastPassedCheckpoint = 0;
        respawnTimer = 0.0f;
        wasRidingCar = false;
        lastNanos = System.nanoTime();
    }

    public static void stopRace() {
        phase = Phase.INACTIVE;
        wasRidingCar = false;
    }

    public static boolean isRaceActive() {
        return phase != Phase.INACTIVE;
    }

    private static void onTick(MinecraftClient client) {
        if (client == null || client.player == null || client.world == null) {
            if (phase != Phase.INACTIVE) {
                phase = Phase.INACTIVE;
            }
            return;
        }

        long now = System.nanoTime();
        float dt = (now - lastNanos) / 1_000_000_000.0f;
        lastNanos = now;
        if (dt < 0.0f) dt = 0.0f;
        if (dt > 0.1f) dt = 0.1f;
        animTime += dt;

        if (phase == Phase.INACTIVE) {
            return;
        }

        // Prevent exiting the vehicle during an active race
        if (client.player.hasVehicle()) {
            wasRidingCar = true;
            client.options.sneakKey.setPressed(false);
        }

        if (phase == Phase.COUNTDOWN) {
            countdownTimer -= dt;
            int shown = Math.max(0, (int) Math.ceil(countdownTimer));
            if (shown != lastCountdownShown && shown <= 3 && shown >= 0) {
                lastCountdownShown = shown;
                PhoneSounds.play(shown == 0 ? PhoneSounds.PHONE_SELECT : PhoneSounds.PHONE_NAV,
                        shown == 0 ? 1.25f : 0.9f, 0.8f);
            }
            if (countdownTimer <= 0.0f) {
                phase = Phase.RACING;
                zeroWindowTimer = 0.55f;
            }
            return;
        }

        if (phase == Phase.RESPAWN_BLACK) {
            respawnTimer -= dt;
            if (respawnTimer <= 0.0f) {
                MinecraftServer server = client.getServer();
                if (server != null) {
                    int cpIdx = lastPassedCheckpoint;
                    server.execute(() -> {
                        ServerPlayerEntity sp = server.getPlayerManager().getPlayer(client.player.getUuid());
                        if (sp != null) {
                            RaceTrackManager.respawnPlayerAtCheckpoint(sp.getServerWorld(), sp, cpIdx);
                        }
                    });
                }
                phase = Phase.RACING;
                wasRidingCar = true;
            }
            return;
        }

        // Phase.RACING
        if (zeroWindowTimer > 0.0f) {
            zeroWindowTimer = Math.max(0.0f, zeroWindowTimer - dt);
            if (!boostUsed && client.options.forwardKey.isPressed()) {
                boostUsed = true;
                boostBannerTimer = 1.4f;
                applyTurboBoost(client);
                PhoneSounds.play(PhoneSounds.PHONE_OPEN, 1.35f, 0.9f);
            }
        }
        if (boostBannerTimer > 0.0f) {
            boostBannerTimer = Math.max(0.0f, boostBannerTimer - dt);
        }

        // Detect vehicle destruction / unexpected exit -> 3s black respawn
        if (wasRidingCar && !client.player.hasVehicle()) {
            phase = Phase.RESPAWN_BLACK;
            respawnTimer = 3.0f;
            wasRidingCar = false;
            return;
        }

        // Advance personal checkpoint when passing within radius
        List<RaceTrackManager.Checkpoint> cps = RaceTrackManager.getCheckpoints();
        if (!cps.isEmpty()) {
            RaceTrackManager.Checkpoint cp = cps.get(currentCheckpoint % cps.size());
            double dist = client.player.getPos().distanceTo(cp.pos());
            if (dist <= 11.5) {
                lastPassedCheckpoint = currentCheckpoint;
                currentCheckpoint = (currentCheckpoint + 1) % cps.size();
                PhoneSounds.play(PhoneSounds.PHONE_SELECT, 1.15f, 0.7f);
            }
        }
    }

    private static void applyTurboBoost(MinecraftClient client) {
        Entity target = client.player.hasVehicle() ? client.player.getVehicle() : client.player;
        if (target == null) {
            return;
        }
        Vec3d look = client.player.getRotationVec(1.0f);
        Vec3d flat = new Vec3d(look.x, 0.0, look.z);
        if (flat.lengthSquared() > 1e-4) {
            flat = flat.normalize().multiply(1.35);
            target.addVelocity(flat.x, 0.05, flat.z);
            target.velocityModified = true;
        }
    }

    private static void onHudRender(DrawContext context, RenderTickCounter tickCounter) {
        if (phase == Phase.INACTIVE) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.textRenderer == null) {
            return;
        }
        int w = context.getScaledWindowWidth();
        int h = context.getScaledWindowHeight();

        if (phase == Phase.RESPAWN_BLACK) {
            context.fill(0, 0, w, h, 0xF2050609);
            drawCenteredBig(context, client, "ВОЗРОЖДЕНИЕ...", w / 2.0f, h / 2.0f - 10, 1.6f, 0xFFFF4BA3);
            String sec = String.format("%.1f с", Math.max(0.0f, respawnTimer));
            drawCenteredBig(context, client, sec, w / 2.0f, h / 2.0f + 12, 1.0f, 0xFFE2E8F0);
            return;
        }

        if (phase == Phase.COUNTDOWN) {
            int val = Math.max(0, (int) Math.ceil(countdownTimer));
            String text = (val > 0) ? String.valueOf(val) : "0";
            int color = (val == 0) ? 0xFF22C55E : (val == 1 ? 0xFFFACC15 : 0xFFFFFFFF);
            drawCenteredBig(context, client, text, w / 2.0f, h / 2.0f - 28, 4.2f, color);
            if (val == 0) {
                drawCenteredBig(context, client, "ЖМИ W!", w / 2.0f, h / 2.0f + 16, 1.2f, 0xFF86EFAC);
            }
            return;
        }

        if (boostBannerTimer > 0.0f) {
            drawCenteredBig(context, client, "СТАРТ!", w / 2.0f, h / 2.0f - 32, 2.4f, 0xFF38BDF8);
        }
    }

    private static void drawCenteredBig(DrawContext context, MinecraftClient client, String text,
                                        float cx, float y, float scale, int color) {
        MatrixStack m = context.getMatrices();
        m.push();
        m.translate(cx, y, 0.0f);
        m.scale(scale, scale, 1.0f);
        int tw = client.textRenderer.getWidth(text);
        context.drawText(client.textRenderer, text, -tw / 2, 0, color, true);
        m.pop();
    }

    /**
     * Renders ONLY the local player's current checkpoint:
     * - Glowing yellow translucent semicircle/arch on the floor (no collision)
     * - Floating cyan-blue arrow above it pointing toward the next checkpoint (like image_f8b60d.png)
     */
    private static void onWorldRender(WorldRenderContext ctx) {
        if (phase != Phase.RACING && phase != Phase.COUNTDOWN) {
            return;
        }
        List<RaceTrackManager.Checkpoint> cps = RaceTrackManager.getCheckpoints();
        if (cps.isEmpty()) {
            return;
        }

        RaceTrackManager.Checkpoint cp = cps.get(currentCheckpoint % cps.size());
        RaceTrackManager.Checkpoint nextCp = cps.get((currentCheckpoint + 1) % cps.size());

        Vec3d cam = ctx.camera().getPos();
        MatrixStack matrices = ctx.matrixStack();
        if (matrices == null) {
            return;
        }

        matrices.push();
        matrices.translate(cp.x() - cam.x, cp.y() - cam.y, cp.z() - cam.z);

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorProgram);

        Matrix4f mat = matrices.peek().getPositionMatrix();
        Tessellator tess = Tessellator.getInstance();

        // 1. Yellow translucent ground ring / semicircle marker
        float radius = 6.2f;
        int segments = 24;
        float pulse = 0.50f + 0.16f * (float) Math.sin(animTime * 4.0f);
        BufferBuilder buf = tess.begin(VertexFormat.DrawMode.TRIANGLE_STRIP, VertexFormats.POSITION_COLOR);
        for (int i = 0; i <= segments; i++) {
            double ang = (i / (double) segments) * Math.PI * 2.0;
            float cx = (float) Math.cos(ang) * radius;
            float cz = (float) Math.sin(ang) * radius;
            buf.vertex(mat, cx, 0.08f, cz).color(1.0f, 0.88f, 0.18f, pulse);
            buf.vertex(mat, cx, 2.2f, cz).color(1.0f, 0.88f, 0.18f, 0.02f);
        }
        BufferRenderer.drawWithGlobalProgram(buf.end());

        // 2. Floating cyan-blue directional arrow pointing toward the NEXT checkpoint
        float bob = 0.35f * (float) Math.sin(animTime * 3.2f);
        double dx = nextCp.x() - cp.x();
        double dz = nextCp.z() - cp.z();
        float angleRad = (float) Math.atan2(dx, dz);

        matrices.push();
        matrices.translate(0.0f, 5.2f + bob, 0.0f);
        matrices.multiply(net.minecraft.util.math.RotationAxis.POSITIVE_Y.rotation(angleRad));
        Matrix4f arrowMat = matrices.peek().getPositionMatrix();

        BufferBuilder ab = tess.begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
        // Shaft (pointing along +Z)
        addFlatQuad(ab, arrowMat, -0.9f, -0.55f, -2.2f, 0.9f, 0.55f, 0.6f, 0.32f, 0.78f, 0.96f, 0.92f);
        BufferRenderer.drawWithGlobalProgram(ab.end());

        BufferBuilder tip = tess.begin(VertexFormat.DrawMode.TRIANGLES, VertexFormats.POSITION_COLOR);
        // Arrow head pointing along +Z
        tip.vertex(arrowMat, -2.1f, 0.0f, 0.5f).color(0.32f, 0.78f, 0.96f, 0.95f);
        tip.vertex(arrowMat,  2.1f, 0.0f, 0.5f).color(0.32f, 0.78f, 0.96f, 0.95f);
        tip.vertex(arrowMat,  0.0f, 0.0f, 3.0f).color(0.55f, 0.90f, 1.0f, 0.98f);
        // Vertical fin thickness
        tip.vertex(arrowMat, -1.8f, 0.75f, 0.5f).color(0.24f, 0.72f, 0.94f, 0.85f);
        tip.vertex(arrowMat, -1.8f, -0.75f, 0.5f).color(0.24f, 0.72f, 0.94f, 0.85f);
        tip.vertex(arrowMat,  0.0f, 0.0f, 3.0f).color(0.55f, 0.90f, 1.0f, 0.95f);
        tip.vertex(arrowMat,  1.8f, 0.75f, 0.5f).color(0.24f, 0.72f, 0.94f, 0.85f);
        tip.vertex(arrowMat,  1.8f, -0.75f, 0.5f).color(0.24f, 0.72f, 0.94f, 0.85f);
        tip.vertex(arrowMat,  0.0f, 0.0f, 3.0f).color(0.55f, 0.90f, 1.0f, 0.95f);
        BufferRenderer.drawWithGlobalProgram(tip.end());

        matrices.pop();
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
        matrices.pop();
    }

    private static void addFlatQuad(BufferBuilder b, Matrix4f m,
                                    float x1, float y1, float z1,
                                    float x2, float y2, float z2,
                                    float r, float g, float bl, float a) {
        b.vertex(m, x1, y2, z1).color(r, g, bl, a);
        b.vertex(m, x2, y2, z1).color(r, g, bl, a);
        b.vertex(m, x2, y2, z2).color(r, g, bl, a);
        b.vertex(m, x1, y2, z2).color(r, g, bl, a);
        b.vertex(m, x1, y1, z1).color(r, g, bl, a);
        b.vertex(m, x2, y1, z1).color(r, g, bl, a);
        b.vertex(m, x2, y1, z2).color(r, g, bl, a);
        b.vertex(m, x1, y1, z2).color(r, g, bl, a);
    }
}
