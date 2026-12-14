package com.mrmcclean.moderntekkitpt;

import com.mojang.blaze3d.platform.InputConstants;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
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
    private boolean autotestWindowHidden = false;
    private boolean autotestStartedWorld = false;
    private boolean autotestFinished = false;
    private int autotestFrames = 0;
    private BlockPos autotestAnchor = null;
    private final StringBuilder autotestReport = new StringBuilder();

    public ModernTekkitPT(IEventBus modBus, ModContainer container) {
        org.lwjgl.system.Configuration.STACK_SIZE.set(512);
        container.registerConfig(ModConfig.Type.CLIENT, PtConfig.SPEC);
        java.nio.file.Path gameDir = FMLPaths.GAMEDIR.get();
        this.autotestOut = resolveAutotestOut(gameDir);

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
        if (!prop.isEmpty()) return stripBom(prop);
        try {
            java.nio.file.Path trigger = gameDir.resolve("moderntekkitpt_autotest.txt");
            if (java.nio.file.Files.isRegularFile(trigger)) {
                String out = stripBom(java.nio.file.Files.readString(trigger));
                java.nio.file.Files.deleteIfExists(trigger);
                return out;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static String stripBom(String s) {
        if (s == null) return "";
        String t = s.trim();
        while (!t.isEmpty() && (t.charAt(0) == '\uFEFF' || t.charAt(0) == '\u200B')) {
            t = t.substring(1).trim();
        }
        return t;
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
        if (!autotestOut.isEmpty() && !autotestWindowHidden && mc.getWindow() != null) {
            autotestWindowHidden = true;
            try {
                mc.options.pauseOnLostFocus = false;
                long win = mc.getWindow().getWindow();
                GLFW.glfwSetWindowSize(win, 1280, 720);
                GLFW.glfwHideWindow(win);
                LOG.info("[ModernTekkitPT-Autotest] Running headless player-view client (hidden 1280x720 window) -> {}", autotestOut);
            } catch (Throwable ignored) {}
        }
        if (!autotestOut.isEmpty() && mc.level != null && mc.screen instanceof PauseScreen) {
            mc.setScreen(null);
        }
        if (!autotestOut.isEmpty() && !autotestStartedWorld && mc.level == null && mc.screen != null
                && (mc.screen instanceof TitleScreen
                    || mc.screen instanceof AccessibilityOnboardingScreen
                    || mc.screen.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT).contains("title"))) {
            autotestStartedWorld = true;
            String worldName = "pt_autotest_" + (System.currentTimeMillis() % 100000);
            LOG.info("[ModernTekkitPT-Autotest] Launching real 1.21.1 ATM10 world '{}' for headless player-view RT+DH verification...", worldName);
            GameRules rules = new GameRules();
            rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
            LevelSettings ls = new LevelSettings(worldName, GameType.CREATIVE, false, Difficulty.NORMAL, true, rules, WorldDataConfiguration.DEFAULT);
            WorldOptions wo = new WorldOptions(123456789L, true, false);
            mc.createWorldOpenFlows().createFreshLevel(worldName, ls, wo, WorldPresets::createNormalWorldDimensions, null);
        }
    }

    private void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            tracer.onFrameEnd(event.getCamera(), event.getProjectionMatrix(), event.getPartialTick().getGameTimeDeltaPartialTick(false));
            if (!autotestOut.isEmpty() && !autotestFinished) {
                stepHeadlessPlayerViewTest();
            }
        }
    }

    private long autotestStageSinceMs = 0L;
    private int autotestStage = 0;

    private void stepHeadlessPlayerViewTest() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.screen != null) return;
        // Wait until real ATM10 world chunks have arrived on the client so we never capture an empty loading frame!
        if (autotestStage == 0 && mc.level.getChunkSource().getLoadedChunksCount() < 49) return;

        File dir = new File(autotestOut);
        if (autotestOut.endsWith(".png")) dir = dir.getParentFile() != null ? dir.getParentFile() : new File(".");
        dir.mkdirs();

        long now = System.currentTimeMillis();
        autotestFrames++;
        if (autotestStage == 0) {
            autotestStage = 1;
            autotestStageSinceMs = now;
            mc.options.pauseOnLostFocus = false;
            mc.options.hideGui = true;
            tracer.setEnabled(false);
            var srv = mc.getSingleplayerServer();
            if (srv != null) {
                srv.execute(() -> {
                    ServerLevel sl = srv.overworld();
                    sl.setDayTime(2500L);
                    sl.setWeatherParameters(12000, 0, false, false);
                    BlockPos sp = sl.getSharedSpawnPos();
                    int topY = sl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sp.getX(), sp.getZ());
                    autotestAnchor = new BlockPos(sp.getX(), Math.max(66, topY), sp.getZ());
                    var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
                    if (p != null) {
                        p.teleportTo(autotestAnchor.getX() + 0.5, autotestAnchor.getY() + 6.0, autotestAnchor.getZ() + 0.5);
                        p.setYRot(0f);
                        p.setXRot(12f);
                    }
                });
            }
            return;
        }
        long elapsed = now - autotestStageSinceMs;
        if (autotestStage == 1 && elapsed >= 5500L) {
            // 5.5s lets Sodium + Distant Horizons finish meshing & rendering far LODs!
            lockCamera(mc, 0f, 12f);
            captureShot(dir, "01_vanilla_dh_ref.png");
            tracer.setEnabled(true);
            autotestStage = 2;
            autotestStageSinceMs = now;
        } else if (autotestStage == 2 && elapsed >= 4500L) {
            // 4.5s lets Vulkan upload surrounding chunks + converge 24-frame SVGF + blend DH far LODs!
            lockCamera(mc, 0f, 12f);
            captureShot(dir, "02_pt_on_overworld_dh.png");
            buildShowcaseStageOnServer(mc, false);
            autotestStage = 3;
            autotestStageSinceMs = now;
        } else if (autotestStage == 3 && elapsed >= 4000L) {
            lockCamera(mc, 0f, 16f);
            captureShot(dir, "03_pt_mobs_items_blocks.png");
            buildShowcaseStageOnServer(mc, true);
            autotestStage = 4;
            autotestStageSinceMs = now;
        } else if (autotestStage == 4 && elapsed >= 2500L) {
            lockCamera(mc, 0f, 16f);
            captureShot(dir, "04_pt_live_mutation.png");
            var srv = mc.getSingleplayerServer();
            if (srv != null) srv.execute(() -> srv.overworld().setDayTime(12650L));
            autotestStage = 5;
            autotestStageSinceMs = now;
        } else if (autotestStage == 5 && elapsed >= 3000L) {
            lockCamera(mc, 0f, 8f);
            captureShot(dir, "05_pt_sunset_dh.png");
            var srv = mc.getSingleplayerServer();
            if (srv != null) {
                srv.execute(() -> {
                    srv.overworld().setDayTime(18000L);
                    var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
                    if (p != null) p.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.TORCH, 1));
                });
            }
            autotestStage = 6;
            autotestStageSinceMs = now;
        } else if (autotestStage == 6 && elapsed >= 3000L) {
            lockCamera(mc, 0f, 16f);
            captureShot(dir, "06_pt_night_held_torch.png");
            autotestFinished = true;
            try {
                java.nio.file.Files.writeString(new File(dir, "autotest_report.txt").toPath(), autotestReport.toString());
            } catch (Throwable ignored) {}
            LOG.info("[ModernTekkitPT-Autotest] HEADLESS_CLIENT_PT_COMPLETE: {}", tracer.summary());
            Thread watchdog = new Thread(() -> {
                try { Thread.sleep(8000L); } catch (InterruptedException ignored) {}
                Runtime.getRuntime().halt(0);
            }, "ModernTekkitPT-AutotestExit");
            watchdog.setDaemon(true);
            watchdog.start();
            mc.stop();
        }
    }

    private void lockCamera(Minecraft mc, float yaw, float pitch) {
        if (mc.player != null) {
            mc.player.setYRot(yaw);
            mc.player.setXRot(pitch);
            mc.player.yRotO = yaw;
            mc.player.xRotO = pitch;
        }
    }

    private void buildShowcaseStageOnServer(Minecraft mc, boolean mutate) {
        var srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        BlockPos base = autotestAnchor;
        srv.execute(() -> {
            ServerLevel sl = srv.overworld();
            Block doorBlk = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("biomeswevegone:willow_door")).orElse(Blocks.OAK_DOOR);
            if (!mutate) {
                // Clear a clean flat showcase terrace -2..12 blocks around the player so no trees block the camera!
                for (int dx = -6; dx <= 6; dx++) {
                    for (int dz = -2; dz <= 12; dz++) {
                        sl.setBlockAndUpdate(base.offset(dx, -1, dz), Blocks.GRASS_BLOCK.defaultBlockState());
                        for (int dy = 0; dy <= 10; dy++) {
                            sl.setBlockAndUpdate(base.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
                        }
                    }
                }
                // Planks wall + Glass window + Willow/Oak Door (closed) at z=+8
                for (int dx = -3; dx <= 3; dx++) {
                    for (int dy = 0; dy <= 3; dy++) {
                        BlockState st = (dx == -2 || dx == 2) && dy == 1 ? Blocks.GLASS.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState();
                        if (dx == 0 && (dy == 0 || dy == 1)) continue;
                        sl.setBlockAndUpdate(base.offset(dx, dy, 8), st);
                    }
                }
                BlockState dLo = doorBlk.defaultBlockState().setValue(DoorBlock.FACING, Direction.SOUTH).setValue(DoorBlock.OPEN, false).setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
                BlockState dHi = dLo.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
                sl.setBlockAndUpdate(base.offset(0, 0, 8), dLo);
                sl.setBlockAndUpdate(base.offset(0, 1, 8), dHi);

                // Water pond with submerged waterlogged kelp & seagrass on the left (-5..-2, z=4..7)
                for (int dx = -5; dx <= -2; dx++) {
                    for (int dz = 4; dz <= 7; dz++) {
                        sl.setBlockAndUpdate(base.offset(dx, -2, dz), Blocks.SAND.defaultBlockState());
                        sl.setBlockAndUpdate(base.offset(dx, -1, dz), Blocks.WATER.defaultBlockState());
                    }
                }
                sl.setBlockAndUpdate(base.offset(-3, -1, 5), Blocks.KELP_PLANT.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(-4, -1, 6), Blocks.SEAGRASS.defaultBlockState());

                // Chest + Modded ATM10 Machine + Glowstone + Slab/Stairs + Oak Tree on right (+2..+5)
                sl.setBlockAndUpdate(base.offset(2, 0, 6), Blocks.CHEST.defaultBlockState());
                Block moddedMachine = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("mekanism:metallurgic_infuser"))
                        .or(() -> BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("ae2:controller")))
                        .orElse(Blocks.BLAST_FURNACE);
                sl.setBlockAndUpdate(base.offset(-1, 0, 7), moddedMachine.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(-2, 0, 7), Blocks.GLOWSTONE.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(1, 0, 7), Blocks.OAK_SLAB.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(2, 0, 7), Blocks.OAK_STAIRS.defaultBlockState());
                for (int dy = 0; dy <= 3; dy++) sl.setBlockAndUpdate(base.offset(4, dy, 7), Blocks.OAK_LOG.defaultBlockState());
                for (int lx = 3; lx <= 5; lx++) for (int lz = 6; lz <= 8; lz++) sl.setBlockAndUpdate(base.offset(lx, 4, lz), Blocks.OAK_LEAVES.defaultBlockState());

                // Spawn real skinned mobs (NoAI + Normal difficulty so Creeper & Zombie stay posed!) + 2D sprite & 3D BlockItem drops!
                spawnPoseMob(sl, EntityType.COW, base.getX() - 1.7, base.getY(), base.getZ() + 5.2, 160f);
                spawnPoseMob(sl, EntityType.CREEPER, base.getX() - 0.1, base.getY(), base.getZ() + 5.6, 180f);
                spawnPoseMob(sl, EntityType.ZOMBIE, base.getX() + 1.3, base.getY(), base.getZ() + 5.3, 195f);
                spawnPoseMob(sl, EntityType.SHEEP, base.getX() + 2.9, base.getY(), base.getZ() + 5.8, 210f);
                ItemEntity sword = new ItemEntity(sl, base.getX() - 0.8, base.getY() + 0.3, base.getZ() + 4.2, new ItemStack(Items.DIAMOND_SWORD));
                sword.setDeltaMovement(0, 0, 0); sword.setNeverPickUp(); sl.addFreshEntity(sword);
                ItemEntity torch = new ItemEntity(sl, base.getX() + 0.4, base.getY() + 0.3, base.getZ() + 4.2, new ItemStack(Items.TORCH));
                torch.setDeltaMovement(0, 0, 0); torch.setNeverPickUp(); sl.addFreshEntity(torch);
                ItemEntity blockDrop = new ItemEntity(sl, base.getX() + 1.6, base.getY() + 0.3, base.getZ() + 4.2, new ItemStack(Items.DIAMOND_BLOCK));
                blockDrop.setDeltaMovement(0, 0, 0); blockDrop.setNeverPickUp(); sl.addFreshEntity(blockDrop);

                var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
                if (p != null) p.teleportTo(base.getX() + 0.5, base.getY() + 1.8, base.getZ() + 0.5);
            } else {
                // Live mutation: open door, chop tree, place glowing Sea Lantern!
                BlockState dLo = doorBlk.defaultBlockState().setValue(DoorBlock.FACING, Direction.SOUTH).setValue(DoorBlock.OPEN, true).setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
                sl.setBlockAndUpdate(base.offset(0, 0, 8), dLo);
                sl.setBlockAndUpdate(base.offset(0, 1, 8), dLo.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
                for (int dy = 0; dy <= 4; dy++) {
                    for (int lx = 3; lx <= 5; lx++) for (int lz = 6; lz <= 8; lz++) {
                        sl.setBlockAndUpdate(base.offset(lx, dy, lz), Blocks.AIR.defaultBlockState());
                    }
                }
                sl.setBlockAndUpdate(base.offset(1, 0, 6), Blocks.SEA_LANTERN.defaultBlockState());
            }
        });
    }

    private static <T extends Mob> void spawnPoseMob(ServerLevel sl, EntityType<T> type, double x, double y, double z, float yaw) {
        T mob = type.create(sl);
        if (mob == null) return;
        mob.moveTo(x, y, z, yaw, 0f);
        mob.setYBodyRot(yaw);
        mob.setYHeadRot(yaw);
        mob.setNoAi(true);
        mob.setPersistenceRequired();
        sl.addFreshEntity(mob);
    }

    private void captureShot(File dir, String name) {
        File out = new File(dir, name);
        String line = captureInGameScreenshot(out.getAbsolutePath());
        autotestReport.append(name).append(" | ").append(line).append(" | ").append(tracer.summary()).append('\n');
    }

    private static String captureInGameScreenshot(String outPath) {
        try {
            Minecraft mc = Minecraft.getInstance();
            int w = mc.getMainRenderTarget().width;
            int h = mc.getMainRenderTarget().height;
            GL11C.glFinish();
            ByteBuffer pixels = ByteBuffer.allocateDirect(w * h * 4);
            GL11C.glReadPixels(0, 0, w, h, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            int nonBlack = 0;
            double lumaSum = 0.0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int idx = (y * w + x) * 4;
                    int r = pixels.get(idx) & 0xFF;
                    int g = pixels.get(idx + 1) & 0xFF;
                    int b = pixels.get(idx + 2) & 0xFF;
                    if (r + g + b > 24) nonBlack++;
                    lumaSum += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0;
                    img.setRGB(x, h - 1 - y, (r << 16) | (g << 8) | b);
                }
            }
            File f = new File(outPath);
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            ImageIO.write(img, "PNG", f);
            double avgLuma = lumaSum / Math.max(1, w * h);
            String res = String.format(java.util.Locale.ROOT, "%dx%d nonBlack=%d/%d avgLuma=%.3f", w, h, nonBlack, w * h, avgLuma);
            LOG.info("[ModernTekkitPT-Autotest] CAPTURED {} -> {}", res, f.getAbsolutePath());
            return res;
        } catch (Throwable t) {
            LOG.error("[ModernTekkitPT-Autotest] Screenshot capture error: {}", t.toString());
            return "ERROR: " + t;
        }
    }

    private void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            tracer.onWorldUnload();
        }
    }
}
