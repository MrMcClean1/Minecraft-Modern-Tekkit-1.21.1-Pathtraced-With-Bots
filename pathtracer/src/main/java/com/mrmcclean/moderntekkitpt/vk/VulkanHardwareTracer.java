package com.mrmcclean.moderntekkitpt.vk;

import com.mrmcclean.moderntekkitpt.PtConfig;
import com.mrmcclean.moderntekkitpt.PtSettings121;
import com.mrmcclean.moderntekkitpt.capture.BlockAtlas121;
import com.mrmcclean.moderntekkitpt.capture.DimensionProfile121;
import com.mrmcclean.moderntekkitpt.capture.EntityAndItemCapture121;
import com.mrmcclean.moderntekkitpt.capture.WorldCapture121;
import com.mrmcclean.moderntekkitpt.vk.core.VkLive;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;

/**
 * Full live Minecraft 1.21.1 NeoForge Path B Vulkan Hardware-RT + NVIDIA SER + Rust FFM engine.
 * Captures vanilla & modded blocks, items, machines, articulated mobs, and all worlds/dimensions,
 * traces live hardware rays via `VkLive`, and composites tone-mapped output directly onto the screen.
 */
public final class VulkanHardwareTracer {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitPT-Vulkan");

    private final BlockAtlas121 atlas = new BlockAtlas121();
    private final WorldCapture121 worldCapture = new WorldCapture121(atlas);
    private final EntityAndItemCapture121 entityCapture = new EntityAndItemCapture121();
    private final GlCompositePass composite = new GlCompositePass();

    private final float[] paramsF = new float[52];
    private final int[] paramsI = new int[16];
    private final float[] mergedLights = new float[256 * 4];
    private int lastMergedLightCount = 0;

    private VkLive vk = null;
    private int vkWidth = 0;
    private int vkHeight = 0;
    private boolean vkOpenedSer = false;
    private int frameCounter = 0;
    private double lastTraceMs = 0.0;

    private boolean vulkanAvailable = false;
    private boolean hwRtSupported = false;
    private boolean serSupported = false;
    private String deviceName = "unknown";
    private boolean activePathB = false;
    private boolean liveInitFailed = false;
    private volatile boolean pendingResourceReload = false;
    private int spirvBytes = 0;

    public void init() {
        PtSettings121.INSTANCE.load();
        probeVulkanLwjgl();
        StreamlineRrBridge.probe();

        String shaderRes = (serSupported && PtConfig.USE_NVIDIA_SER.get() && PtSettings121.INSTANCE.useNvidiaSer)
                ? "/assets/moderntekkitpt/shaders/vk/vkpath_ser.spv"
                : "/assets/moderntekkitpt/shaders/vk/vkpath.spv";
        spirvBytes = readResourceSize(shaderRes);

        boolean irisLoaded = ModList.get().isLoaded("iris");
        if (PtConfig.ENABLED.get() && vulkanAvailable && hwRtSupported && !(irisLoaded && PtConfig.AUTO_YIELD_TO_IRIS.get())) {
            activePathB = spirvBytes > 0;
        }

        LOG.info("Vulkan Hardware-RT init: device='{}', vulkan={}, hwRT={}, SER={}, ReSTIR-GI={}, DLSS-RR='{}', shader='{}' ({} bytes), irisLoaded={}, pathBActive={}",
                deviceName, vulkanAvailable, hwRtSupported, serSupported,
                PtSettings121.INSTANCE.restirGi,
                StreamlineRrBridge.statusLabel(PtSettings121.INSTANCE.dlssRayReconstruction),
                shaderRes, spirvBytes, irisLoaded, activePathB);
    }

    private void probeVulkanLwjgl() {
        VkInstance inst = null;
        try (MemoryStack stack = com.mrmcclean.moderntekkitpt.vk.core.VkLive.vkStackPush()) {
            VkApplicationInfo app = VkApplicationInfo.calloc(stack).sType$Default()
                    .apiVersion(VK12.VK_API_VERSION_1_2);
            VkInstanceCreateInfo ci = VkInstanceCreateInfo.calloc(stack).sType$Default()
                    .pApplicationInfo(app);
            PointerBuffer pInst = stack.mallocPointer(1);
            if (VK10.vkCreateInstance(ci, null, pInst) != VK10.VK_SUCCESS) return;
            final long instH = pInst.get(0);
            inst = com.mrmcclean.moderntekkitpt.vk.core.VkLive.runWithBigLwjglStack(() -> new VkInstance(instH, ci));
            IntBuffer count = stack.mallocInt(1);
            VK10.vkEnumeratePhysicalDevices(inst, count, null);
            int n = count.get(0);
            if (n <= 0) return;
            PointerBuffer devs = stack.mallocPointer(n);
            VK10.vkEnumeratePhysicalDevices(inst, count, devs);
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
            for (int i = 0; i < n; i++) {
                VkPhysicalDevice pd = new VkPhysicalDevice(devs.get(i), inst);
                VK10.vkGetPhysicalDeviceProperties(pd, props);
                String name = props.deviceNameString();
                IntBuffer extCount = stack.mallocInt(1);
                VK10.vkEnumerateDeviceExtensionProperties(pd, (CharSequence) null, extCount, null);
                int ec = extCount.get(0);
                boolean hasRtPipe = false, hasAs = false, hasSer = false;
                try (VkExtensionProperties.Buffer exts = VkExtensionProperties.calloc(ec)) {
                    VK10.vkEnumerateDeviceExtensionProperties(pd, (CharSequence) null, extCount, exts);
                    for (int e = 0; e < ec; e++) {
                        String en = exts.get(e).extensionNameString();
                        if ("VK_KHR_ray_tracing_pipeline".equals(en)) hasRtPipe = true;
                        else if ("VK_KHR_acceleration_structure".equals(en)) hasAs = true;
                        else if ("VK_NV_ray_tracing_invocation_reorder".equals(en)) hasSer = true;
                    }
                }
                boolean rt = hasRtPipe && hasAs;
                if (!vulkanAvailable || (rt && !hwRtSupported)) {
                    vulkanAvailable = true;
                    deviceName = name;
                    hwRtSupported = rt;
                    serSupported = hasSer;
                }
            }
        } catch (Throwable t) {
            LOG.warn("LWJGL Vulkan probe failed: {}", t.toString());
        } finally {
            if (inst != null) VK10.vkDestroyInstance(inst, null);
        }
    }

    public void toggle() {
        setEnabled(!activePathB);
    }

    public void setEnabled(boolean enable) {
        if (enable && (!vulkanAvailable || !hwRtSupported)) {
            LOG.info("Path B Vulkan Hardware-RT unavailable on '{}' (recommended: Path A Iris + Rethinking Voxels)", deviceName);
            return;
        }
        activePathB = enable;
        liveInitFailed = false;
        if (!activePathB) closeVk();
        LOG.info("ModernTekkitPT Path B Vulkan RT set: {}", activePathB ? "ON" : "OFF");
    }

    public void onFrameEnd(Camera camera, org.joml.Matrix4f projMatrix, org.joml.Matrix4f modelViewMatrix, float partialTick) {
        if (!activePathB || liveInitFailed) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || camera == null) return;

        // Apply deferred resource-pack reload immediately on the main render thread!
        // ResourceManagerReloadListener runs on the render thread after BLOCK_ATLAS & GrassColor/FoliageColor finish applying.
        if (pendingResourceReload) {
            pendingResourceReload = false;
            // Clear Minecraft's per-chunk biome grass/foliage tint cache so newly loaded colormap/grass.png & foliage.png apply immediately!
            mc.level.clearTintCaches();
            atlas.invalidateForReload();
            atlas.ensureRealBaseTextures();
            entityCapture.invalidateSkins();
            closeVk();
            LOG.info("ModernTekkitPT completed full Vulkan atlas, skin & colormap reload for active resource packs.");
        }

        PtSettings121 s = PtSettings121.INSTANCE;
        s.onDimension(mc.level.dimension().location().toString());

        int fbW = Math.max(64, mc.getMainRenderTarget().width);
        int fbH = Math.max(64, mc.getMainRenderTarget().height);
        float scale = Math.max(0.5f, Math.min(1.0f, s.renderScale));
        int rtW = Math.max(64, Math.round(fbW * scale));
        int rtH = Math.max(64, Math.round(fbH * scale));
        boolean wantSer = serSupported && PtConfig.USE_NVIDIA_SER.get() && s.useNvidiaSer;

        if (vk == null || rtW != vkWidth || rtH != vkHeight || wantSer != vkOpenedSer) {
            if (!openVk(rtW, rtH, wantSer)) return;
        }

        // 1. Capture dirty/new 1.21.1 chunks (BitStorage fast hash, negative-Y window, 4-corner biome fast path)
        worldCapture.captureAroundCamera(mc.level, mc.player.blockPosition(), vk);
        int yOrigin = worldCapture.currentYOrigin();
        int rtRadiusBlocks = worldCapture.activeRadiusBlocks();

        // 2. Fill dimension-accurate camera, exact projection FOV, sky, fog, waves, godrays, & weather uniforms FIRST
        //    so EntityAndItemCapture121, BlockEntityRenderers (chests!), third-person player, & world lights ALL share
        //    the EXACT same integer uCamBlock (paramsI[4..6]) even when bobView/bobHurt crosses an integer boundary!
        float fov = mc.options.fov().get();
        int curFrame = frameCounter++;
        DimensionProfile121.fillCameraAndWorldParams(
                mc.level, camera, projMatrix, modelViewMatrix, partialTick, fov, yOrigin, rtRadiusBlocks,
                paramsF, paramsI, rtW, rtH, curFrame, 0);

        // 3. Capture live exact-posed entity quads, third-person player, BlockEntity chests, cracks & dynamic lights
        //    using the EXACT uCamBlock origin computed above (eliminates 1-block chest & F5 player jumps while walking!)
        entityCapture.captureAll(mc.level, camera, mc.player, yOrigin, partialTick, paramsI[4], paramsI[5], paramsI[6]);
        entityCapture.flushSkins(vk);
        vk.setMobQuads(
                entityCapture.quadPos(), entityCapture.quadUv(), entityCapture.quadNorm(), entityCapture.quadSkin(),
                entityCapture.quadTint(), entityCapture.quadOverlay(), entityCapture.quadEnt(),
                entityCapture.quadCount());

        // Merge dynamic lights (held torch first!) + nearest static world block lights (placed torches, wall torches,
        // lanterns, glowstone, sea lanterns, lava, shroomlights, campfires, lit furnaces, modded lamps) in camera-block-relative space!
        int dynLights = Math.min(entityCapture.lightCount(), 64);
        if (dynLights > 0) System.arraycopy(entityCapture.lights(), 0, mergedLights, 0, dynLights * 4);
        var camPos = camera.getPosition();
        int totalLights = worldCapture.collectNearestLights(
                camPos.x, camPos.y - yOrigin, camPos.z, paramsI[4], paramsI[5], paramsI[6],
                mergedLights, dynLights, 256);
        paramsI[3] = totalLights;
        lastMergedLightCount = totalLights;

        // 4. Trace hardware rays on Vulkan GPU & run full SVGF temporal + A-Trous + auto-exposure + bloom + tonemap!
        try {
            lastTraceMs = vk.trace(paramsF, paramsI, mergedLights);
            int mcDepthTex = mc.getMainRenderTarget().getDepthTextureId();
            float effectiveRange = s.traceDistance > 0 ? Math.min(rtRadiusBlocks, s.traceDistance) : rtRadiusBlocks;
            float rtFadeEnd = Math.max(48.0f, effectiveRange - 6.0f);
            float rtFadeStart = Math.max(24.0f, rtFadeEnd - 36.0f);
            composite.render(
                    vk.glTextures(), rtW, rtH, fbW, fbH, curFrame & 1,
                    paramsI[4] + paramsF[0], paramsI[5] + paramsF[1], paramsI[6] + paramsF[2],
                    paramsF[4], paramsF[5], paramsF[6],
                    paramsF[8], paramsF[9], paramsF[10],
                    paramsF[12], paramsF[13], paramsF[14],
                    paramsF[3], mcDepthTex, rtFadeStart, rtFadeEnd);
        } catch (Throwable t) {
            LOG.error("Vulkan trace/composite error; disabling Path B until F6 retry: {}", t.toString());
            liveInitFailed = true;
            closeVk();
        }
    }

    private boolean openVk(int w, int h, boolean useSer) {
        closeVk();
        try {
            int[] clouds = new int[256 * 256];
            for (int y = 0; y < 256; y++) {
                for (int x = 0; x < 256; x++) {
                    clouds[y * 256 + x] = (((x / 16 + y / 16) % 3) == 0) ? 0xFFFFFFFF : 0x00000000;
                }
            }
            Map<String, Object> in = new HashMap<>();
            in.put("width", w);
            in.put("height", h);
            in.put("blockInfo", atlas.blockInfo());
            in.put("blockBox", atlas.blockBoxes());
            in.put("blockLum", atlas.blockLum());
            in.put("atlasW", BlockAtlas121.ATLAS_W);
            in.put("atlasH", BlockAtlas121.ATLAS_H);
            in.put("atlas", atlas.atlas());
            in.put("clouds", clouds);
            in.put("atlasS", new int[]{0});
            in.put("atlasN", new int[]{0});
            in.put("ser", useSer);

            vk = (VkLive) VkLive.open(in);
            vkWidth = w;
            vkHeight = h;
            vkOpenedSer = useSer;
            frameCounter = 0;
            worldCapture.reset(null);
            entityCapture.markSkinsNeedUpload();
            composite.invalidateHistory();
            LOG.info("Opened live Vulkan RT surface {}x{} (SER={})", w, h, useSer);
            return true;
        } catch (Throwable t) {
            LOG.warn("Could not open live Vulkan RT surface ({}); falling back to vanilla/Path A", t.toString(), t);
            liveInitFailed = true;
            closeVk();
            return false;
        }
    }

    private void closeVk() {
        worldCapture.reset(vk);
        if (vk != null) {
            try { vk.close(); } catch (Throwable ignored) {}
            vk = null;
        }
        vkWidth = 0;
        vkHeight = 0;
    }

    public void onResourceReload() {
        // Defer GPU atlas/skin/chunk rebuild to main render thread once Minecraft finishes stitching the new BLOCK_ATLAS
        pendingResourceReload = true;
        LOG.info("ModernTekkitPT scheduled full Vulkan atlas, entity skin & colormap reload for active resource packs.");
    }

    public void onWorldUnload() {
        worldCapture.reset(vk);
        composite.invalidateHistory();
    }

    public void shutdown() {
        closeVk();
        composite.close();
        activePathB = false;
    }

    private static int readResourceSize(String path) {
        try (InputStream in = VulkanHardwareTracer.class.getResourceAsStream(path)) {
            return in == null ? 0 : in.readAllBytes().length;
        } catch (Exception e) {
            return 0;
        }
    }

    public boolean isPathBActive() { return activePathB; }
    public boolean isHwRtSupported() { return vulkanAvailable && hwRtSupported; }
    public boolean isSerSupported() { return serSupported; }
    public String deviceName() { return deviceName; }
    public int uploadedChunkCount() { return worldCapture.uploadedSectionCount(); }
    public boolean isReloadPending() { return pendingResourceReload; }
    public void invalidateHistory() { composite.invalidateHistory(); }

    public String summary() {
        return String.format(java.util.Locale.ROOT,
                "PathB=%s, GPU=%s, hwRT=%s, SER=%s, Chunks=%d, Palette=%d, Skins=%d, Entities=%d, Lights=%d, GPU=%.2fms",
                activePathB, deviceName, hwRtSupported, serSupported,
                worldCapture.uploadedSectionCount(), atlas.paletteSize(),
                entityCapture.skinLayerCount(), entityCapture.quadCount(), lastMergedLightCount, lastTraceMs);
    }
}
