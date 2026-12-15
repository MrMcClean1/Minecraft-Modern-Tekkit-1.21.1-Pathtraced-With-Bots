package com.mrmcclean.moderntekkitpt.capture;

import com.mrmcclean.moderntekkitpt.PtSettings121;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Computes dimension-accurate sky, fog, sun/moon direction, wetness, cloud altitude,
 * and negative-Y section windowing (`yOrigin`) for ALL Minecraft 1.21.1 dimensions:
 * Overworld (Y=-64..319), Nether, End, The Aether, The Twilight Forest, and custom modded worlds.
 */
public final class DimensionProfile121 {
    private DimensionProfile121() {}

    /**
     * Computes a section-aligned vertical origin `yOrigin` so `worldY - yOrigin` stays inside `[0, 255]`
     * even in 1.21.1 Overworld (`-64..319`, 384 blocks tall) without thrashing on every Y step.
     */
    public static int computeYOrigin(int cameraY, int minBuildY, int maxBuildY) {
        int height = maxBuildY - minBuildY;
        if (height <= 256) {
            return minBuildY;
        }
        int desired = (cameraY - 128) & ~15; // snap to 16-block section boundary
        int maxOrigin = (maxBuildY - 256) & ~15;
        return Math.max(minBuildY, Math.min(maxOrigin, desired));
    }

    /** BetaPT FX_* bitflags consumed by vkpath_body.glsl (`P.ifx.x = uEffects`). */
    public static final int FX_WET = 1, FX_HAZE = 2, FX_SPARKLE = 4, FX_GODRAYS = 8,
            FX_WAVING = 16, FX_WAVES = 32, FX_CINEMATIC = 64, FX_CINEMATIC_SKY = 128;

    /**
     * Populates the 52-float `paramsF` and 16-int `paramsI` uniform blocks consumed by `vkpath.spv` / `vkpath_ser.spv`.
     */
    public static void fillCameraAndWorldParams(
            ClientLevel level,
            Camera camera,
            Matrix4f projMatrix,
            float partialTick,
            float fovDeg,
            int yOrigin,
            int rtRadiusBlocks,
            float[] f,
            int[] iv,
            int width,
            int height,
            int frame,
            int lightCount
    ) {
        Vec3 pos = camera.getPosition();
        double wy = pos.y - yOrigin;
        int bx = (int) Math.floor(pos.x);
        int by = (int) Math.floor(wy);
        int bz = (int) Math.floor(pos.z);

        Vector3f look = camera.getLookVector();
        Vector3f left = camera.getLeftVector();
        Vector3f up = camera.getUpVector();
        // Right = -left
        float rx = -left.x, ry = -left.y, rz = -left.z;

        // Extract exact tanHalfFov from Minecraft's live projection matrix (matches sprint/underwater/zoom FOV pixel-for-pixel!)
        float tanHalfFov;
        if (projMatrix != null && projMatrix.m11() > 0.1f) {
            tanHalfFov = 1.0f / projMatrix.m11();
        } else {
            tanHalfFov = (float) Math.tan(Math.toRadians(Math.max(30f, Math.min(120f, fovDeg)) * 0.5));
        }

        PtSettings121 s = PtSettings121.INSTANCE;
        float traceLimit = s.traceDistance > 0 ? (float) s.traceDistance : (float) rtRadiusBlocks;
        float maxDist = Math.max(64.0f, traceLimit + 48.0f);
        // Blend far ocean/horizon smoothly into sky fog before the chunk border ends (no sharp dark navy edge!)
        float fogStart = Math.max(40.0f, traceLimit * 0.56f);
        float fogEnd = Math.max(fogStart + 36.0f, traceLimit * 0.98f);

        f[0] = (float) (pos.x - bx);
        f[1] = (float) (wy - by);
        f[2] = (float) (pos.z - bz);
        f[3] = tanHalfFov;

        f[4] = look.x; f[5] = look.y; f[6] = look.z; f[7] = maxDist;
        f[8] = rx;     f[9] = ry;     f[10] = rz;    f[11] = fogStart;
        f[12] = up.x;  f[13] = up.y;  f[14] = up.z;  f[15] = fogEnd;

        String dim = level.dimension().location().toString();
        float timeOfDay = level.getTimeOfDay(partialTick); // 0=noon, 0.25=sunset, 0.5=midnight, 0.75=sunrise
        float sunAngle = (float) (timeOfDay * Math.PI * 2.0);
        float sunY = (float) Math.cos(sunAngle);
        float sunX = (float) Math.sin(sunAngle);
        float sunZ = 0.25f;
        float slen = (float) Math.sqrt(sunX * sunX + sunY * sunY + sunZ * sunZ) + 1e-6f;
        sunX /= slen; sunY /= slen; sunZ /= slen;

        float rain = level.getRainLevel(partialTick);
        float daylight = Math.max(0f, Math.min(1f, sunY * 1.6f + 0.35f));
        Vec3 sky = level.getSkyColor(pos, partialTick);
        float sr = (float) sky.x, sg = (float) sky.y, sb = (float) sky.z;
        float fr = sr * 0.85f + 0.12f, fg = sg * 0.85f + 0.12f, fb = sb * 0.85f + 0.14f;
        float realism = s.realism;
        float ambient = 0.08f - 0.045f * realism;
        if (s.darkNights && daylight < 0.25f) {
            ambient *= 0.35f;
        }
        float skyFill = 0.28f + 0.16f * realism;
        float cloudY = 192f - yOrigin;
        float cloudStrength = 1.0f;
        float lavaGlow = 0.85f + 0.40f * realism;

        if ("minecraft:the_nether".equals(dim) || level.dimensionType().hasCeiling()) {
            sr = 0.28f; sg = 0.06f; sb = 0.05f;
            fr = 0.32f; fg = 0.07f; fb = 0.05f;
            daylight = 0.02f;
            ambient = 0.18f;
            skyFill = 0.05f;
            cloudStrength = 0.0f;
            lavaGlow = 1.85f;
            sunX = 0f; sunY = -1f; sunZ = 0f;
        } else if ("minecraft:the_end".equals(dim)) {
            sr = 0.06f; sg = 0.03f; sb = 0.11f;
            fr = 0.08f; fg = 0.04f; fb = 0.14f;
            daylight = 0.10f;
            ambient = 0.24f;
            skyFill = 0.14f;
            cloudStrength = 0.0f;
            sunX = 0.3f; sunY = -0.35f; sunZ = 0.3f;
        } else if (dim.contains("aether")) {
            sr = 0.48f; sg = 0.74f; sb = 1.0f;
            fr = 0.70f; fg = 0.86f; fb = 1.0f;
            daylight = 1.0f;
            ambient = 0.12f;
            skyFill = 0.55f;
            cloudY = 160f - yOrigin;
            sunX = 0.45f; sunY = 0.82f; sunZ = 0.35f;
        } else if (dim.contains("twilight")) {
            sr = 0.12f; sg = 0.28f; sb = 0.34f;
            fr = 0.16f; fg = 0.32f; fb = 0.36f;
            daylight = 0.38f;
            ambient = 0.14f;
            skyFill = 0.40f;
            sunX = 0.75f; sunY = 0.45f; sunZ = 0.48f;
        }

        float moonGlow = daylight < 0.15f ? (s.darkNights ? 0.14f : 0.38f) : 0f;
        float skySat = 0.85f + 0.25f * realism;
        f[16] = sr; f[17] = sg; f[18] = sb; f[19] = daylight;
        f[20] = fr; f[21] = fg; f[22] = fb; f[23] = rain;
        f[24] = 0f; f[25] = 0f; f[26] = 0f; f[27] = 0f;
        f[28] = sunX; f[29] = sunY; f[30] = sunZ; f[31] = ambient;
        f[32] = moonGlow; f[33] = 0.12f; f[34] = skySat; f[35] = skyFill;
        f[36] = 0f; f[37] = 0f; f[38] = s.cloudShadows; f[39] = lavaGlow;
        f[40] = (level.getGameTime() * 0.02f) % 256f; f[41] = cloudY; f[42] = cloudStrength; f[43] = 0f;
        f[44] = (level.getGameTime() % 24000L) / 20.0f; f[45] = 0.25f; f[46] = rain; f[47] = 0f;

        boolean isNether = "minecraft:the_nether".equals(dim) || level.dimensionType().hasCeiling();
        boolean isEnd = "minecraft:the_end".equals(dim);

        // Underground cave detection via real Minecraft sky light: eliminate blue daytime valley mist in dark caves
        // while keeping the exact outdoor sky, valley mist, and god rays untouched on the surface!
        BlockPos camBp = BlockPos.containing(pos.x, pos.y, pos.z);
        int camSkyLight = Math.max(
                level.getBrightness(LightLayer.SKY, camBp),
                level.getBrightness(LightLayer.SKY, camBp.above()));
        boolean underground = !isNether && !isEnd && camSkyLight <= 2;
        if (underground) {
            fogStart = Math.max(96.0f, traceLimit * 0.85f);
            fogEnd = Math.max(fogStart + 44.0f, traceLimit * 1.18f);
            f[11] = fogStart;
            f[15] = fogEnd;
            fr = 0.012f;
            fg = 0.014f;
            fb = 0.020f;
            f[20] = fr;
            f[21] = fg;
            f[22] = fb;
        }

        int effects = 0;
        if (s.fxWet) effects |= FX_WET;
        if (s.fxHaze) effects |= FX_HAZE;
        if (s.fxSparkle) effects |= FX_SPARKLE;
        if (s.fxGodRays) effects |= FX_GODRAYS;
        if (s.fxWaving) effects |= FX_WAVING;
        if (s.fxWaves) effects |= FX_WAVES;
        if (s.fxCinematic) effects |= (FX_CINEMATIC | FX_CINEMATIC_SKY);
        if (isNether || isEnd || underground) {
            effects &= ~(FX_WET | FX_GODRAYS | FX_HAZE | FX_CINEMATIC_SKY);
        }

        iv[0] = width;
        iv[1] = height;
        iv[2] = frame;
        iv[3] = lightCount;
        iv[4] = bx;
        iv[5] = by;
        iv[6] = bz;
        iv[7] = 0;
        iv[8] = frame & 1;
        iv[9] = s.reflections;
        iv[10] = 0;
        iv[11] = Math.max(1, Math.min(3, s.bounces));
        iv[12] = effects;
        iv[13] = 0; // uHandEnt
        iv[14] = s.fastLeaves ? 0 : (BlockAtlas121.GRASS_SIDE_OVERLAY_TILE + 1); // uGrassOverlay (Fancy grass side trim)
        iv[15] = (camera.getFluidInCamera() == FogType.WATER) ? 1 : 0; // uCamInWater
    }
}
