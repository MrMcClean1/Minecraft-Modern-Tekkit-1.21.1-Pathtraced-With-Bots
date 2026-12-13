package com.mrmcclean.moderntekkitpt;

import com.mojang.blaze3d.platform.InputConstants;
import com.mrmcclean.moderntekkitpt.ffi.PtRustBridge;
import com.mrmcclean.moderntekkitpt.gui.PathTracerOptionsScreen121;
import com.mrmcclean.moderntekkitpt.vk.VulkanHardwareTracer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;

/**
 * Modern Tekkit Path Tracer (Minecraft 1.21.1 NeoForge client mod).
 * Ports the Vulkan Hardware-RT + SER pipeline onto Java 21 + LWJGL 3.3.3 + Rust FFM.
 */
@Mod(value = ModernTekkitPT.MOD_ID, dist = Dist.CLIENT)
public final class ModernTekkitPT {
    public static final String MOD_ID = "moderntekkitpt";
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitPT");

    private static final KeyMapping KEY_TOGGLE_PT = new KeyMapping(
            "key.moderntekkitpt.toggle",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F6,
            "key.categories.moderntekkitpt"
    );

    private final VulkanHardwareTracer tracer = new VulkanHardwareTracer();
    private final String autotestOut;
    private boolean autotestStartedWorld = false;
    private boolean autotestCaptured = false;
    private int autotestFrames = 0;

    public ModernTekkitPT(IEventBus modBus, ModContainer container) {
        org.lwjgl.system.Configuration.STACK_SIZE.set(512);
        container.registerConfig(ModConfig.Type.CLIENT, PtConfig.SPEC);
        java.nio.file.Path gameDir = FMLPaths.GAMEDIR.get();
        this.autotestOut = resolveAutotestOut(gameDir);
        PtRustBridge.init(gameDir);

        modBus.addListener(this::onClientSetup);
        modBus.addListener(this::onRegisterKeys);
        modBus.addListener(this::onRegisterReloadListeners);
        NeoForge.EVENT_BUS.addListener(this::onRenderLevelStage);
        NeoForge.EVENT_BUS.addListener(this::onClientTick);
        NeoForge.EVENT_BUS.addListener(this::onLevelUnload);
        NeoForge.EVENT_BUS.addListener(this::onScreenInit);
    }

    private void onScreenInit(ScreenEvent.Init.Post event) {
        var scr = event.getScreen();
        String cls = scr.getClass().getSimpleName();
        boolean isPauseOrOpt = (scr instanceof PauseScreen) || (scr instanceof OptionsScreen);
        boolean isVideoOrPack = (scr instanceof VideoSettingsScreen)
                || cls.contains("SodiumOptions")
                || "PackOptionsScreen".equals(cls);
        if (isPauseOrOpt || isVideoOrPack) {
            // Sit cleanly beside the "ATM10 PT..." button (width - 118) on Pause/Options, or top-right on Video/Pack screens
            int x = isPauseOrOpt ? (scr.width - 234) : (scr.width - 118);
            int y = 8;
            event.addListener(Button.builder(Component.literal("Path Tracer..."),
                    b -> Minecraft.getInstance().setScreen(new PathTracerOptionsScreen121(scr, tracer)))
                    .bounds(x, y, 110, 20).build());
        }
    }

    private static String resolveAutotestOut(java.nio.file.Path gameDir) {
        String prop = System.getProperty("moderntekkitpt.autotest", "");
        if (!prop.isEmpty()) return prop;
        try {
            java.nio.file.Path trigger = gameDir.resolve("moderntekkitpt_autotest.txt");
            if (java.nio.file.Files.isRegularFile(trigger)) {
                String out = java.nio.file.Files.readString(trigger).trim();
                java.nio.file.Files.deleteIfExists(trigger);
                return out;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private void onClientSetup(FMLClientSetupEvent event) {
        tracer.init();
    }

    private void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(KEY_TOGGLE_PT);
    }

    private void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) rm -> tracer.onResourceReload());
    }

    private void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        while (KEY_TOGGLE_PT.consumeClick()) {
            tracer.toggle();
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal("[ModernTekkitPT] " + tracer.summary()), true);
            }
        }
        if (!autotestOut.isEmpty() && !autotestStartedWorld && mc.level == null && mc.screen != null
                && (mc.screen instanceof TitleScreen
                    || mc.screen instanceof AccessibilityOnboardingScreen
                    || mc.screen.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT).contains("title"))) {
            autotestStartedWorld = true;
            String worldName = "pt_autotest_" + (System.currentTimeMillis() % 100000);
            LOG.info("[ModernTekkitPT-Autotest] Launching real 1.21.1 world '{}' for live in-game RT verification...", worldName);
            LevelSettings ls = new LevelSettings(worldName, GameType.CREATIVE, false, Difficulty.NORMAL, true, new GameRules(), WorldDataConfiguration.DEFAULT);
            WorldOptions wo = new WorldOptions(123456789L, true, false);
            mc.createWorldOpenFlows().createFreshLevel(worldName, ls, wo, WorldPresets::createNormalWorldDimensions, null);
        }
    }

    private void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            tracer.onFrameEnd(event.getCamera(), event.getProjectionMatrix(), event.getPartialTick().getGameTimeDeltaPartialTick(false));
            if (!autotestOut.isEmpty() && !autotestCaptured) {
                Minecraft mc = Minecraft.getInstance();
                if (autotestFrames == 15 && mc.player != null) {
                    mc.player.setYRot(140f);
                    mc.player.setXRot(18f);
                    mc.player.setPos(mc.player.getX(), mc.player.getY() + 6.0, mc.player.getZ());
                }
                autotestFrames++;
                if (autotestFrames == 60) {
                    autotestCaptured = true;
                    captureInGameScreenshot(autotestOut);
                    LOG.info("[ModernTekkitPT-Autotest] LIVE_INGAME_SUMMARY: {}", tracer.summary());
                    mc.stop();
                }
            }
        }
    }

    private static void captureInGameScreenshot(String outPath) {
        try {
            Minecraft mc = Minecraft.getInstance();
            int w = mc.getMainRenderTarget().width;
            int h = mc.getMainRenderTarget().height;
            GL11C.glFinish();
            ByteBuffer pixels = ByteBuffer.allocateDirect(w * h * 4);
            GL11C.glReadPixels(0, 0, w, h, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            int nonBlack = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int idx = (y * w + x) * 4;
                    int r = pixels.get(idx) & 0xFF;
                    int g = pixels.get(idx + 1) & 0xFF;
                    int b = pixels.get(idx + 2) & 0xFF;
                    if (r + g + b > 24) nonBlack++;
                    img.setRGB(x, h - 1 - y, (r << 16) | (g << 8) | b);
                }
            }
            File f = new File(outPath);
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            ImageIO.write(img, "PNG", f);
            LOG.info("[ModernTekkitPT-Autotest] CAPTURED_INGAME_PNG {}x{} nonBlack={}/{} -> {}", w, h, nonBlack, w * h, f.getAbsolutePath());
        } catch (Throwable t) {
            LOG.error("[ModernTekkitPT-Autotest] Screenshot capture error: {}", t.toString());
        }
    }

    private void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            tracer.onWorldUnload();
        }
    }
}
