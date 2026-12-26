package com.mrmcclean.moderntekkitpt;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mrmcclean.moderntekkitpt.capture.BlockAtlas121;
import com.mrmcclean.moderntekkitpt.capture.EntityAndItemCapture121;
import com.mrmcclean.moderntekkitpt.gui.PathTracerOptionsScreen121;
import com.mrmcclean.moderntekkitpt.vk.VulkanHardwareTracer;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.world.level.ClipContext;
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
 * Path B Vulkan Hardware Ray Tracing + NVIDIA SER + SVGF + Distant Horizons depth composite.
 * Also includes a comprehensive real-client player-view test harness (headless or forefront visible)
 * capturing doors, machines, pipes, blocks, mobs, trees, held items, lighting, settings/GUI,
 * structures, underground caves, and all 5 worlds (Overworld, Nether, End, Twilight Forest, Aether).
 */
@Mod(value = ModernTekkitPT.MOD_ID, dist = Dist.CLIENT)
public final class ModernTekkitPT {
    public static final String MOD_ID = "moderntekkitpt";
    public static final Logger LOG = LoggerFactory.getLogger("ModernTekkitPT");

    public static final KeyMapping KEY_TOGGLE_PT = new KeyMapping(
            "key.moderntekkitpt.toggle",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F6,
            "key.categories.moderntekkitpt"
    );

    public static final KeyMapping KEY_F5_CAMERA_STYLE = new KeyMapping(
            "key.moderntekkitpt.f5_camera_style",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F8,
            "key.categories.moderntekkitpt"
    );

    private final VulkanHardwareTracer tracer = new VulkanHardwareTracer();
    private final String autotestOut;
    private final boolean autotestVisible;
    private final boolean autotestPackMode;
    private java.util.List<String> savedResourcePacks = null;
    private boolean autotestStartedWorld = false;
    private boolean autotestWindowConfigured = false;
    private boolean autotestFinished = false;
    private net.minecraft.world.item.Item lastChestItem = null;
    private File autotestPendingScreenFile = null;
    private String autotestPendingScreenName = null;
    private boolean autotestScreenCaptured = false;
    private long autotestStageSinceMs = 0L;
    private int autotestStage = 0;
    private BlockPos autotestAnchor = null;
    private final StringBuilder autotestReport = new StringBuilder();

    public ModernTekkitPT(IEventBus modBus, ModContainer container) {
        org.lwjgl.system.Configuration.STACK_SIZE.set(512);
        container.registerConfig(ModConfig.Type.CLIENT, PtConfig.SPEC);
        java.nio.file.Path gameDir = FMLPaths.GAMEDIR.get();
        String rawTrigger = resolveAutotestOut(gameDir);
        if (rawTrigger.startsWith("PACKTEST|")) {
            this.autotestVisible = true;
            this.autotestPackMode = true;
            this.autotestOut = rawTrigger.substring("PACKTEST|".length()).trim();
        } else if (rawTrigger.startsWith("VISIBLE|")) {
            this.autotestVisible = true;
            this.autotestPackMode = false;
            this.autotestOut = rawTrigger.substring("VISIBLE|".length()).trim();
        } else {
            this.autotestVisible = false;
            this.autotestPackMode = false;
            this.autotestOut = rawTrigger;
        }

        modBus.addListener(this::onClientSetup);
        modBus.addListener(this::onRegisterKeys);
        modBus.addListener(this::onRegisterReloadListeners);
        NeoForge.EVENT_BUS.addListener(this::onRenderLevelStage);
        NeoForge.EVENT_BUS.addListener(this::onRenderFramePost);
        NeoForge.EVENT_BUS.addListener(this::onClientTick);
        NeoForge.EVENT_BUS.addListener(this::onScreenRenderPost);
        NeoForge.EVENT_BUS.addListener(this::onLevelUnload);
        NeoForge.EVENT_BUS.addListener(this::onScreenInit);
    }

    private void onScreenInit(ScreenEvent.Init.Post event) {
        var scr = event.getScreen();
        String cls = scr.getClass().getSimpleName();
        boolean isPauseOrOpt = (scr instanceof PauseScreen) || (scr instanceof OptionsScreen);
        boolean isVideoOrPack = (scr instanceof VideoSettingsScreen)
                || cls.contains("SodiumOptions")
                || ("PackOptionsScreen".equals(cls) && scr.width >= 440);
        if (isPauseOrOpt || isVideoOrPack) {
            int[] rect = com.mrmcclean.moderntekkitpt.gui.UiLayout121.placeTopRight(event, 104, 20);
            event.addListener(Button.builder(Component.literal("Path Tracer..."),
                    b -> Minecraft.getInstance().setScreen(new PathTracerOptionsScreen121(scr, tracer)))
                    .bounds(rect[0], rect[1], rect[2], rect[3]).build());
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
        while (!t.isEmpty() && t.charAt(0) == '\uFEFF') t = t.substring(1).trim();
        return t;
    }

    private void onClientSetup(FMLClientSetupEvent event) {
        tracer.init();
        LOG.info("ModernTekkitPT ready: {}", tracer.summary());
    }

    private void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(KEY_TOGGLE_PT);
        event.register(KEY_F5_CAMERA_STYLE);
    }

    private void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) rm -> tracer.onResourceReload());
    }

    private void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        // 121-08 (MC-101376): Immediately resync cape/Elytra cloak interpolation when chest equipment changes
        if (mc.player != null) {
            net.minecraft.world.item.Item chest = mc.player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).getItem();
            if (chest != lastChestItem) {
                lastChestItem = chest;
                mc.player.xCloakO = mc.player.xCloak = mc.player.getX();
                mc.player.yCloakO = mc.player.yCloak = mc.player.getY();
                mc.player.zCloakO = mc.player.zCloak = mc.player.getZ();
            }
        }
        while (KEY_TOGGLE_PT.consumeClick()) {
            tracer.toggle();
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal("[ModernTekkitPT] " + tracer.summary()), true);
            }
        }
        while (KEY_F5_CAMERA_STYLE.consumeClick()) {
            PtSettings121 s = PtSettings121.INSTANCE;
            s.thirdPersonStyle = (s.thirdPersonStyle + 1) % 3;
            s.save();
            if (mc.player != null) {
                String label = s.thirdPersonStyle == PtSettings121.F5_SHOULDER_RIGHT ? "Shoulder Right (Alpha 1.0.16)"
                        : (s.thirdPersonStyle == PtSettings121.F5_SHOULDER_LEFT ? "Shoulder Left" : "Behind-the-Back");
                mc.player.displayClientMessage(Component.literal("[F5 Camera] " + label), true);
            }
        }
        if (!autotestOut.isEmpty() && !autotestWindowConfigured && mc.getWindow() != null) {
            autotestWindowConfigured = true;
            try {
                mc.options.pauseOnLostFocus = false;
                long win = mc.getWindow().getWindow();
                GLFW.glfwSetWindowSize(win, 1280, 720);
                if (autotestVisible) {
                    GLFW.glfwShowWindow(win);
                    GLFW.glfwRestoreWindow(win);
                    GLFW.glfwFocusWindow(win);
                    LOG.info("[ModernTekkitPT-Autotest] Running FOREFRONT visible 1280x720 player-view test -> {}", autotestOut);
                } else {
                    GLFW.glfwHideWindow(win);
                    LOG.info("[ModernTekkitPT-Autotest] Running HEADLESS hidden 1280x720 player-view test -> {}", autotestOut);
                }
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
            LOG.info("[ModernTekkitPT-Autotest] Launching real 1.21.1 ATM10 world '{}'...", worldName);
            GameRules rules = new GameRules();
            rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
            rules.getRule(GameRules.RULE_DOFIRETICK).set(false, null);
            LevelSettings ls = new LevelSettings(worldName, GameType.CREATIVE, false, Difficulty.NORMAL, true, rules, WorldDataConfiguration.DEFAULT);
            WorldOptions wo = new WorldOptions(123456789L, true, false);
            mc.createWorldOpenFlows().createFreshLevel(worldName, ls, wo, WorldPresets::createNormalWorldDimensions, null);
        }
    }

    private void onRenderLevelStage(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        RenderLevelStageEvent.Stage targetStage = (mc != null && mc.options != null
                && mc.options.graphicsMode().get() == GraphicsStatus.FABULOUS)
                ? RenderLevelStageEvent.Stage.AFTER_LEVEL
                : RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS;
        if (event.getStage() == targetStage) {
            tracer.onFrameEnd(event.getCamera(), event.getProjectionMatrix(), event.getModelViewMatrix(), event.getPartialTick().getGameTimeDeltaPartialTick(false));
            if (tracer.isPathBActive()) {
                renderTargetedBlockOutline(mc, event);
            }
        }
    }

    /** Re-draws the crisp vanilla block-selection wireframe outline over the path-traced block under the crosshair. */
    private static void renderTargetedBlockOutline(Minecraft mc, RenderLevelStageEvent event) {
        if (mc == null || mc.level == null || mc.cameraEntity == null || mc.options.hideGui) return;
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) return;
        BlockPos bp = bhr.getBlockPos();
        BlockState st = mc.level.getBlockState(bp);
        if (st.isAir() || !mc.level.getWorldBorder().isWithinBounds(bp)) return;
        VoxelShape shape = st.getShape(mc.level, bp, CollisionContext.of(mc.cameraEntity));
        if (shape.isEmpty()) return;

        Vec3 camPos = event.getCamera().getPosition();
        double ox = bp.getX() - camPos.x;
        double oy = bp.getY() - camPos.y;
        double oz = bp.getZ() - camPos.z;
        PoseStack ps = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer vc = buffers.getBuffer(RenderType.lines());
        PoseStack.Pose pose = ps.last();
        shape.forAllEdges((x0, y0, z0, x1, y1, z1) -> {
            float dx = (float) (x1 - x0), dy = (float) (y1 - y0), dz = (float) (z1 - z0);
            float len = Mth.sqrt(dx * dx + dy * dy + dz * dz);
            if (len < 1e-6f) return;
            dx /= len; dy /= len; dz /= len;
            vc.addVertex(pose, (float) (x0 + ox), (float) (y0 + oy), (float) (z0 + oz))
                    .setColor(0.0f, 0.0f, 0.0f, 0.45f).setNormal(pose, dx, dy, dz);
            vc.addVertex(pose, (float) (x1 + ox), (float) (y1 + oy), (float) (z1 + oz))
                    .setColor(0.0f, 0.0f, 0.0f, 0.45f).setNormal(pose, dx, dy, dz);
        });
        buffers.endBatch(RenderType.lines());
    }

    /** Captures at RenderFrameEvent.Post so first-person held items, HUD, and open PT Options GUIs are included! */
    private void onRenderFramePost(RenderFrameEvent.Post event) {
        if (!autotestOut.isEmpty() && !autotestFinished) {
            stepComprehensivePlayerViewTest();
        }
    }

    private void stepComprehensivePlayerViewTest() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        // Allow stage 9 (open PathTracerOptionsScreen121) to run while a GUI screen is open!
        if (mc.screen != null && (autotestPackMode || autotestStage != 9)) return;
        if (mc.getOverlay() != null) {
            // Keep resetting stage timer while resource-pack reload overlay is active so settle time starts AFTER reload completes!
            if (autotestPackMode) autotestStageSinceMs = System.currentTimeMillis();
            return;
        }
        if (autotestStage == 0 && mc.level.getChunkSource().getLoadedChunksCount() < 49) return;

        File dir = new File(autotestOut);
        if (autotestOut.endsWith(".png")) dir = dir.getParentFile() != null ? dir.getParentFile() : new File(".");
        dir.mkdirs();

        if (autotestPackMode) {
            stepNostalgiaPackTest(mc, dir);
            return;
        }

        long now = System.currentTimeMillis();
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
                    sl.setWeatherParameters(24000, 0, false, false);
                    BlockPos sp = sl.getSharedSpawnPos();
                    int topY = sl.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sp.getX(), sp.getZ());
                    autotestAnchor = new BlockPos(sp.getX(), Math.max(66, topY), sp.getZ());
                    var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
                    if (p != null) {
                        p.teleportTo(autotestAnchor.getX() + 0.5, autotestAnchor.getY() + 8.0, autotestAnchor.getZ() + 0.5);
                        p.setYRot(0f);
                        p.setXRot(12f);
                    }
                });
            }
            return;
        }
        long elapsed = now - autotestStageSinceMs;

        if (autotestStage == 1 && elapsed >= 5000L) {
            // Shot 01: Vanilla + Distant Horizons reference vista
            lockCamera(mc, 0f, 12f);
            captureShot(dir, "01_overworld_vanilla_dh.png");
            tracer.setEnabled(true);
            autotestStage = 2;
            autotestStageSinceMs = now;
        } else if (autotestStage == 2 && elapsed >= 4500L) {
            // Shot 02: Path-Traced Overworld + Distant Horizons vista
            lockCamera(mc, 0f, 12f);
            captureShot(dir, "02_overworld_pt_dh.png");
            mc.options.hideGui = false;
            buildShowcaseStageOnServer(mc, false);
            setPlayerHeldItem(mc, new ItemStack(Items.DIAMOND_SWORD, 1));
            autotestStage = 3;
            autotestStageSinceMs = now;
        } else if (autotestStage == 3 && elapsed >= 5200L) {
            // Shot 03: Doors, Machines, Pipes, Chests, Slabs/Stairs, Horizontal Logs, 6 Mobs, Ground Items + Held Sword!
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "03_showcase_doors_machines_pipes_mobs_items.png");
            buildShowcaseStageOnServer(mc, true);
            autotestStage = 4;
            autotestStageSinceMs = now;
        } else if (autotestStage == 4 && elapsed >= 2500L) {
            // Shot 04: Live mutation (doors open, tree chopped, Sea Lantern placed)
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "04_live_mutation_doors_tree_lantern.png");
            setWorldTime(mc, 18000L);
            setPlayerHeldItem(mc, ItemStack.EMPTY);
            autotestStage = 5;
            autotestStageSinceMs = now;
        } else if (autotestStage == 5 && elapsed >= 3000L) {
            // Shot 05: Midnight with EMPTY hand (baseline darkness + emissive GI)
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "05_night_empty_hand.png");
            setPlayerHeldItem(mc, new ItemStack(Items.TORCH, 1));
            autotestStage = 6;
            autotestStageSinceMs = now;
        } else if (autotestStage == 6 && elapsed >= 2500L) {
            // Shot 06: Midnight with TORCH IN HAND (first-person torch + live foreground illumination!)
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "06_night_held_torch.png");
            setWorldTime(mc, 12650L);
            setPlayerHeldItem(mc, ItemStack.EMPTY);
            mc.options.hideGui = true;
            autotestStage = 7;
            autotestStageSinceMs = now;
        } else if (autotestStage == 7 && elapsed >= 3000L) {
            // Shot 07: Golden-hour sunset atmosphere
            lockCamera(mc, 0f, 8f);
            captureShot(dir, "07_sunset_golden_hour.png");
            setWorldTime(mc, 3500L);
            PtSettings121.StylePreset.BETA.apply(PtSettings121.INSTANCE);
            tracer.invalidateHistory();
            autotestStage = 8;
            autotestStageSinceMs = now;
        } else if (autotestStage == 8 && elapsed >= 2500L) {
            // Shot 08: Path Tracer Settings -> Beta Style Preset comparison
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "08_option_beta_style.png");
            PtSettings121.StylePreset.REALISTIC.apply(PtSettings121.INSTANCE);
            tracer.invalidateHistory();
            mc.options.hideGui = false;
            mc.setScreen(new PathTracerOptionsScreen121(null, tracer));
            autotestStage = 9;
            autotestStageSinceMs = now;
        } else if (autotestStage == 9 && elapsed >= 1800L) {
            // Shot 09: Live PathTracerOptionsScreen121 GUI open over path-traced world!
            captureShot(dir, "09_option_gui_pt_options.png");
            mc.setScreen(null);
            mc.options.hideGui = true;
            // Run 100%-exhaustive registry audit over ALL ~15,000+ Blocks, ALL Ores, ALL ~25,000+ Items, & ALL ~400+ EntityTypes!
            String blkAudit = BlockAtlas121.auditAllRegisteredBlocks();
            String entAudit = EntityAndItemCapture121.auditAllRegisteredItemsAndEntities(mc.level);
            LOG.info("[ModernTekkitPT-Autotest] {}", blkAudit);
            LOG.info("[ModernTekkitPT-Autotest] {}", entAudit);
            try {
                java.nio.file.Files.writeString(new File(dir, "registry_audit_report.txt").toPath(), blkAudit + "\n" + entAudit + "\n");
            } catch (Throwable ignored) {}
            buildOreAndMineralGallery(mc);
            autotestStage = 10;
            autotestStageSinceMs = System.currentTimeMillis();
        } else if (autotestStage == 10 && elapsed >= 3200L) {
            // Shot 10: Exhaustive Ore & Mineral Gallery (vanilla + AllTheOres Zinc/Tin/Uranium/etc. + reflective metals)
            lockCamera(mc, 0f, 8f);
            captureShot(dir, "10_ore_and_mineral_gallery.png");
            buildTorchesAndBlockEntityGallery(mc);
            autotestStage = 11;
            autotestStageSinceMs = now;
        } else if (autotestStage == 11 && elapsed >= 3200L) {
            // Shot 11: Wall Torches (all 4 dirs), Soul/Redstone Torches, Lit vs Unlit Furnace/Lamp, Beds, Signs, Banners, Pot, Bell, Anvil, Spawner
            lockCamera(mc, 0f, 10f);
            captureShot(dir, "11_torches_blocks_and_be_gallery.png");
            buildExtendedMobAndObjectZoo(mc);
            autotestStage = 12;
            autotestStageSinceMs = now;
        } else if (autotestStage == 12 && elapsed >= 3500L) {
            // Shot 12: Extended Mob & Object Zoo (Skeleton, Bogged, Enderman, Blaze, Iron Golem, Wolf, Horse, Boat, Minecart, Armor Stand, Squid)
            lockCamera(mc, 0f, 10f);
            captureShot(dir, "12_extended_mob_and_object_zoo.png");
            buildUndergroundCaveAndTeleport(mc, false);
            autotestStage = 13;
            autotestStageSinceMs = now;
        } else if (autotestStage == 13 && elapsed >= 3000L) {
            // Shot 13: Sealed Underground Deepslate Cave (Y=-48) with ZERO torches (verifying true darkness & zero cave fog!)
            lockCamera(mc, 0f, 12f);
            captureShot(dir, "13_unlit_dark_cave.png");
            buildUndergroundCaveAndTeleport(mc, true);
            autotestStage = 14;
            autotestStageSinceMs = now;
        } else if (autotestStage == 14 && elapsed >= 3000L) {
            // Shot 14: Same Underground Deepslate Cave WITH Tilted Wall Torches + Standing Torch + Lava + Ores!
            lockCamera(mc, 0f, 12f);
            captureShot(dir, "14_lit_cave_wall_torches.png");
            teleportToNearestVillage(mc);
            autotestStage = 15;
            autotestStageSinceMs = now;
        } else if (autotestStage == 15 && elapsed >= 5500L && (tracer.uploadedChunkCount() >= 90 || elapsed >= 18000L)) {
            // Shot 15: Real Generated Structure (nearest Overworld Village + DH)
            lockCamera(mc, 0f, 22f);
            captureShot(dir, "15_structure_village_pt.png");
            teleportToDimensionWithStage(mc, Level.NETHER, "nether");
            autotestStage = 16;
            autotestStageSinceMs = now;
        } else if (autotestStage == 16 && elapsed >= 5500L && (tracer.uploadedChunkCount() >= 25 || elapsed >= 15000L)) {
            // Shot 16: Real Nether Dimension
            lockCamera(mc, 0f, 12f);
            captureShot(dir, "16_dim_nether_pt.png");
            teleportToDimensionWithStage(mc, Level.END, "end");
            autotestStage = 17;
            autotestStageSinceMs = now;
        } else if (autotestStage == 17 && elapsed >= 5500L && (tracer.uploadedChunkCount() >= 25 || elapsed >= 15000L)) {
            // Shot 17: Real The End Dimension
            lockCamera(mc, 0f, 12f);
            captureShot(dir, "17_dim_end_pt.png");
            teleportToDimensionWithStage(mc, ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse("twilightforest:twilight_forest")), "twilight");
            autotestStage = 18;
            autotestStageSinceMs = now;
        } else if (autotestStage == 18 && elapsed >= 6500L && (tracer.uploadedChunkCount() >= 25 || elapsed >= 15000L)) {
            // Shot 18: Real Twilight Forest Dimension
            lockCamera(mc, 0f, 10f);
            captureShot(dir, "18_dim_twilight_forest_pt.png");
            teleportToDimensionWithStage(mc, ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse("aether:the_aether")), "aether");
            autotestStage = 19;
            autotestStageSinceMs = now;
        } else if (autotestStage == 19 && elapsed >= 6500L && (tracer.uploadedChunkCount() >= 20 || elapsed >= 15000L)) {
            // Shot 19: Real The Aether Dimension (on a real floating Aether island!)
            lockCamera(mc, 0f, 18f);
            captureShot(dir, "19_dim_aether_pt.png");
            // Return to Overworld showcase, spawn live companion bots, and test Alpha 1.0.16 Shoulder Right F5!
            var srv = mc.getSingleplayerServer();
            if (srv != null && autotestAnchor != null) {
                srv.execute(() -> {
                    ServerLevel ov = srv.overworld();
                    ov.setDayTime(3500L);
                    var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
                    if (p != null) {
                        p.teleportTo(ov, autotestAnchor.getX() + 0.5, autotestAnchor.getY() + 1.0, autotestAnchor.getZ() + 0.5, 180f, 0f);
                        try {
                            srv.getCommands().performPrefixedCommand(p.createCommandSourceStack(), "bot spawn Ada");
                            srv.getCommands().performPrefixedCommand(p.createCommandSourceStack(), "bot spawn Steve");
                        } catch (Throwable ignored) {}
                        p.teleportTo(ov, autotestAnchor.getX() + 0.5, autotestAnchor.getY() + 1.0, autotestAnchor.getZ() - 4.0, 0f, 10f);
                    }
                });
            }
            mc.options.hideGui = false;
            mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
            PtSettings121.INSTANCE.thirdPersonStyle = PtSettings121.F5_SHOULDER_RIGHT;
            PtSettings121.INSTANCE.restirGi = true;
            tracer.invalidateHistory();
            autotestStage = 20;
            autotestStageSinceMs = now;
        } else if (autotestStage == 20 && elapsed >= 5000L) {
            // Shot 20: Alpha 1.0.16 Over-the-Shoulder Right F5 Camera + Live Companion Bots + ReSTIR GI!
            lockCamera(mc, 0f, 10f);
            captureShot(dir, "20_f5_shoulder_right_and_bots.png");
            PtSettings121.INSTANCE.thirdPersonStyle = PtSettings121.F5_BEHIND;
            tracer.invalidateHistory();
            autotestStage = 21;
            autotestStageSinceMs = now;
        } else if (autotestStage == 21 && elapsed >= 2800L) {
            // Shot 21: Behind-the-Back F5 Camera + Live Companion Bots!
            lockCamera(mc, 0f, 10f);
            captureShot(dir, "21_f5_behind_and_bots.png");
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            var srv = mc.getSingleplayerServer();
            if (srv != null) {
                srv.execute(() -> {
                    var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
                    if (p != null) {
                        try {
                            srv.getCommands().performPrefixedCommand(p.createCommandSourceStack(), "spectate Ada");
                        } catch (Throwable ignored) {}
                    }
                });
            }
            tracer.invalidateHistory();
            autotestStage = 22;
            autotestStageSinceMs = now;
        } else if (autotestStage == 22 && elapsed >= 3200L) {
            // Shot 22: Live /spectate Ada view (then verify /spectate world + /spectate return cleanly!)
            captureShot(dir, "22_spectate_bot_view.png");
            var srv = mc.getSingleplayerServer();
            if (srv != null) {
                srv.execute(() -> {
                    var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
                    if (p != null) {
                        try {
                            srv.getCommands().performPrefixedCommand(p.createCommandSourceStack(), "spectate world");
                            srv.getCommands().performPrefixedCommand(p.createCommandSourceStack(), "spectate return");
                        } catch (Throwable ignored) {}
                    }
                });
            }
            autotestFinished = true;
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            PtSettings121.INSTANCE.resetDefaults();
            try {
                java.nio.file.Files.writeString(new File(dir, "autotest_report.txt").toPath(), autotestReport.toString());
            } catch (Throwable ignored) {}
            LOG.info("[ModernTekkitPT-Autotest] COMPREHENSIVE_22_SHOT_PT_COMPLETE: {}", tracer.summary());
            Thread watchdog = new Thread(() -> {
                try { Thread.sleep(8000L); } catch (InterruptedException ignored) {}
                Runtime.getRuntime().halt(0);
            }, "ModernTekkitPT-AutotestExit");
            watchdog.setDaemon(true);
            watchdog.start();
            mc.stop();
        }
    }

    /** Comprehensive 15-shot visible 3-pack + all-mods test (Default 1.21.1, Alpha 1.1.2_01, Beta 1.6.6):
     *  water+kelp pool, ATM10 8.8 modded machines/ores, chests, mobs, F5 3rd-person, vista+DH fog, night torches, & Mod Guide UI! */
    private void stepNostalgiaPackTest(Minecraft mc, File dir) {
        long now = System.currentTimeMillis();
        if (autotestStage == 0) {
            mc.options.pauseOnLostFocus = false;
            mc.options.hideGui = false;
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            mc.gui.getChat().clearMessages(false);
            savedResourcePacks = new java.util.ArrayList<>(mc.getResourcePackRepository().getSelectedIds());
            tracer.setEnabled(true);
            buildNostalgiaPackShowcase(mc);
            setPlayerHeldItem(mc, new ItemStack(Items.TORCH, 1));
            equipClassicTestArmor(mc);
            // Start with pure Default 1.21.1 + ATM10 textures (no Alpha/Beta pack)
            switchNostalgiaPack(mc, "");
            autotestStage = 1;
            autotestStageSinceMs = now;
            return;
        }
        mc.gui.getChat().clearMessages(false);
        if (autotestStage == 2 || autotestStage == 7 || autotestStage == 12) {
            lockCamera(mc, 0f, 18f);
        } else if (autotestStage != 5) {
            lockCamera(mc, 0f, 14f);
        }
        if (tracer.isReloadPending()) {
            autotestStageSinceMs = now;
            return;
        }
        long elapsed = now - autotestStageSinceMs;

        // ==================== PACK 1: DEFAULT 1.21.1 + ATM10 8.8 ====================
        if (autotestStage == 1 && elapsed >= 4500L && tracer.uploadedChunkCount() >= 40) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "01_default_pt_showcase_mods.png");
            appendPackRegistryAudit(mc, dir, "DEFAULT_1.21.1");
            teleportToPackOverworldVista(mc);
            autotestStage = 2;
            autotestStageSinceMs = now;
        } else if (autotestStage == 2 && elapsed >= 4000L) {
            lockCamera(mc, 0f, 18f);
            captureShot(dir, "02_default_pt_overworld_vista.png");
            mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
            movePlayerOntoBoundary(mc, 0.015, 0.0, -0.015);
            autotestStage = 3;
            autotestStageSinceMs = now;
        } else if (autotestStage == 3 && elapsed >= 3000L) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "03_default_pt_third_person.png");
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            teleportToPackShowcasePos(mc);
            setWorldTime(mc, 18000L);
            autotestStage = 4;
            autotestStageSinceMs = now;
        } else if (autotestStage == 4 && elapsed >= 3000L) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "04_default_pt_night_torches.png");
            setWorldTime(mc, 3000L);
            openModGuideForTest(mc);
            autotestScreenCaptured = false;
            autotestPendingScreenFile = dir;
            autotestPendingScreenName = "05_default_mod_guide_ui.png";
            autotestStage = 5;
            autotestStageSinceMs = now;
        } else if (autotestStage == 5 && (autotestScreenCaptured || elapsed >= 3000L)) {
            if (!autotestScreenCaptured) captureShot(dir, "05_default_mod_guide_ui.png");
            autotestPendingScreenFile = null;
            autotestPendingScreenName = null;
            mc.setScreen(null);
            switchNostalgiaPack(mc, "file/Alpha-1.1.2_01-1.21.1.zip");
            autotestStage = 6;
            autotestStageSinceMs = now;

        // ==================== PACK 2: ALPHA 1.1.2_01 ====================
        } else if (autotestStage == 6 && elapsed >= 4500L && tracer.uploadedChunkCount() >= 40) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "06_alpha_pt_showcase_mods.png");
            appendPackRegistryAudit(mc, dir, "ALPHA_1.1.2_01");
            teleportToPackOverworldVista(mc);
            autotestStage = 7;
            autotestStageSinceMs = now;
        } else if (autotestStage == 7 && elapsed >= 4000L) {
            lockCamera(mc, 0f, 18f);
            captureShot(dir, "07_alpha_pt_overworld_vista.png");
            mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
            movePlayerOntoBoundary(mc, 0.015, 0.0, -0.015);
            autotestStage = 8;
            autotestStageSinceMs = now;
        } else if (autotestStage == 8 && elapsed >= 3000L) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "08_alpha_pt_third_person.png");
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            teleportToPackShowcasePos(mc);
            setWorldTime(mc, 18000L);
            autotestStage = 9;
            autotestStageSinceMs = now;
        } else if (autotestStage == 9 && elapsed >= 3000L) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "09_alpha_pt_night_torches.png");
            setWorldTime(mc, 3000L);
            tracer.setEnabled(false);
            autotestStage = 10;
            autotestStageSinceMs = now;
        } else if (autotestStage == 10 && elapsed >= 2500L) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "10_alpha_vanilla_compare.png");
            tracer.setEnabled(true);
            switchNostalgiaPack(mc, "file/Beta-1.6.6-1.21.1.zip");
            autotestStage = 11;
            autotestStageSinceMs = now;

        // ==================== PACK 3: BETA 1.6.6 ====================
        } else if (autotestStage == 11 && elapsed >= 4500L && tracer.uploadedChunkCount() >= 40) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "11_beta166_pt_showcase_mods.png");
            appendPackRegistryAudit(mc, dir, "BETA_1.6.6");
            teleportToPackOverworldVista(mc);
            autotestStage = 12;
            autotestStageSinceMs = now;
        } else if (autotestStage == 12 && elapsed >= 4000L) {
            lockCamera(mc, 0f, 18f);
            captureShot(dir, "12_beta166_pt_overworld_vista.png");
            mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_BACK);
            movePlayerOntoBoundary(mc, 0.015, 0.0, -0.015);
            autotestStage = 13;
            autotestStageSinceMs = now;
        } else if (autotestStage == 13 && elapsed >= 3000L) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "13_beta166_pt_third_person.png");
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            teleportToPackShowcasePos(mc);
            setWorldTime(mc, 18000L);
            autotestStage = 14;
            autotestStageSinceMs = now;
        } else if (autotestStage == 14 && elapsed >= 3000L) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "14_beta166_pt_night_torches.png");
            setWorldTime(mc, 3000L);
            tracer.setEnabled(false);
            autotestStage = 15;
            autotestStageSinceMs = now;
        } else if (autotestStage == 15 && elapsed >= 2500L) {
            lockCamera(mc, 0f, 14f);
            captureShot(dir, "15_beta166_vanilla_compare.png");
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            if (savedResourcePacks != null) {
                mc.getResourcePackRepository().setSelected(savedResourcePacks);
                mc.options.updateResourcePacks(mc.getResourcePackRepository());
                mc.options.save();
            }
            autotestFinished = true;
            try {
                java.nio.file.Files.writeString(new File(dir, "autotest_report.txt").toPath(), autotestReport.toString());
            } catch (Throwable ignored) {}
            LOG.info("[ModernTekkitPT-PackTest] ALL_3_PACKS_15_SHOT_TEST_COMPLETE: {}", tracer.summary());
            Thread watchdog = new Thread(() -> {
                try { Thread.sleep(8000L); } catch (InterruptedException ignored) {}
                Runtime.getRuntime().halt(0);
            }, "ModernTekkitPT-PackTestExit");
            watchdog.setDaemon(true);
            watchdog.start();
            mc.stop();
        }
    }

    private void onScreenRenderPost(net.neoforged.neoforge.client.event.ScreenEvent.Render.Post event) {
        if (autotestPendingScreenFile != null && autotestPendingScreenName != null && !autotestScreenCaptured
                && (System.currentTimeMillis() - autotestStageSinceMs) >= 900L) {
            autotestScreenCaptured = true;
            captureShot(autotestPendingScreenFile, autotestPendingScreenName);
            autotestPendingScreenFile = null;
            autotestPendingScreenName = null;
        }
    }

    private void appendPackRegistryAudit(Minecraft mc, File dir, String packLabel) {
        try {
            String blk = com.mrmcclean.moderntekkitpt.capture.BlockAtlas121.auditAllRegisteredBlocks();
            StringBuilder sb = new StringBuilder();
            sb.append("[").append(packLabel).append("] ").append(blk).append("\n");
            // Run the full 1,440-entity & 65,282-item live instantiation audit once (on DEFAULT) so 3x pack reloads stay fast & well under 10GB heap
            if ("DEFAULT_1.21.1".equals(packLabel)) {
                String ent = com.mrmcclean.moderntekkitpt.capture.EntityAndItemCapture121.auditAllRegisteredItemsAndEntities(mc.level);
                sb.append("[").append(packLabel).append("] ").append(ent).append("\n");
            }
            java.nio.file.Files.writeString(
                    new File(dir, "registry_audit_report.txt").toPath(),
                    sb.toString(),
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND
            );
        } catch (Throwable t) {
            LOG.warn("[ModernTekkitPT-PackTest] Registry audit error for {}: {}", packLabel, t.toString());
        }
    }

    private static void openModGuideForTest(Minecraft mc) {
        try {
            Class<?> cls = Class.forName("com.mrmcclean.moderntekkitbots.client.DigitalGuideScreen");
            Object scr = cls.getConstructor(net.minecraft.client.gui.screens.Screen.class).newInstance((Object) null);
            if (scr instanceof net.minecraft.client.gui.screens.Screen s) {
                mc.setScreen(s);
            }
        } catch (Throwable ignored) {}
    }

    private void equipClassicTestArmor(Minecraft mc) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null) return;
        srv.execute(() -> {
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) {
                p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
                p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
                p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
            }
        });
    }

    private void movePlayerOntoBoundary(Minecraft mc, double dx, double dy, double dz) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        srv.execute(() -> {
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) {
                p.teleportTo(srv.overworld(), autotestAnchor.getX() + dx, autotestAnchor.getY() + 1.0 + dy, autotestAnchor.getZ() - 1.0 + dz, 0f, 12f);
            }
        });
    }

    private void switchNostalgiaPack(Minecraft mc, String targetPackId) {
        var repo = mc.getResourcePackRepository();
        repo.reload();
        java.util.List<String> sel = new java.util.ArrayList<>();
        for (String id : repo.getSelectedIds()) {
            if (!id.contains("Alpha-1.1.2_01") && !id.contains("Beta-1.6.6")) sel.add(id);
        }
        if (targetPackId != null && !targetPackId.isEmpty()) {
            if (repo.getAvailableIds().contains(targetPackId)) {
                sel.add(targetPackId);
            } else {
                LOG.warn("[ModernTekkitPT-PackTest] Pack '{}' not found in available packs: {}", targetPackId, repo.getAvailableIds());
            }
        }
        repo.setSelected(sel);
        mc.options.updateResourcePacks(repo);
        mc.reloadResourcePacks();
    }

    private void teleportToPackShowcasePos(Minecraft mc) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        srv.execute(() -> {
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) p.teleportTo(srv.overworld(), autotestAnchor.getX() + 0.5, autotestAnchor.getY() + 1.2, autotestAnchor.getZ() - 1.5, 0f, 12f);
        });
    }

    private void teleportToPackOverworldVista(Minecraft mc) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        srv.execute(() -> {
            ServerLevel sl = srv.overworld();
            int vx = autotestAnchor.getX() + 14;
            int vz = autotestAnchor.getZ() - 8;
            int topY = sl.getHeight(Heightmap.Types.MOTION_BLOCKING, vx, vz);
            int camY = Math.max(autotestAnchor.getY() + 10, topY + 6);
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) p.teleportTo(sl, vx + 0.5, camY, vz + 0.5, 0f, 18f);
        });
    }

    private void buildNostalgiaPackShowcase(Minecraft mc) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null) return;
        srv.execute(() -> {
            ServerLevel sl = srv.overworld();
            sl.setDayTime(3000L);
            sl.setWeatherParameters(24000, 0, false, false);
            BlockPos sp = sl.getSharedSpawnPos();
            int topY = sl.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sp.getX(), sp.getZ());
            autotestAnchor = new BlockPos(sp.getX(), Math.max(66, topY), sp.getZ());
            BlockPos base = autotestAnchor;

            // Grass meadow platform with oak tree & tall grass + short grass + flowers
            for (int dx = -8; dx <= 8; dx++) {
                for (int dz = -3; dz <= 10; dz++) {
                    sl.setBlockAndUpdate(base.offset(dx, -1, dz), Blocks.GRASS_BLOCK.defaultBlockState());
                    for (int dy = 0; dy <= 7; dy++) sl.setBlockAndUpdate(base.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
                }
            }
            // Oak tree on left (-5, 0, 5) + short/tall grass & classic flowers
            for (int y = 0; y < 4; y++) sl.setBlockAndUpdate(base.offset(-5, y, 5), Blocks.OAK_LOG.defaultBlockState());
            for (int lx = -7; lx <= -3; lx++) for (int lz = 3; lz <= 7; lz++) for (int ly = 3; ly <= 5; ly++) {
                if (ly == 5 && (Math.abs(lx + 5) > 1 || Math.abs(lz - 5) > 1)) continue;
                if (lx == -5 && lz == 5 && ly == 3) continue;
                sl.setBlockAndUpdate(base.offset(lx, ly, lz), Blocks.OAK_LEAVES.defaultBlockState());
            }
            sl.setBlockAndUpdate(base.offset(-4, 0, 2), Blocks.SHORT_GRASS.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(4, 0, 2), Blocks.DANDELION.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(5, 0, 3), Blocks.POPPY.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(-5, 0, 2), Blocks.TALL_GRASS.defaultBlockState().setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER));
            sl.setBlockAndUpdate(base.offset(-5, 1, 2), Blocks.TALL_GRASS.defaultBlockState().setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER));

            // Back classic block wall (row 0 = classic blocks, row 1 = ores, row 2 = ATM10 8.8 modded machines/ores!)
            Block[] row0 = {Blocks.COBBLESTONE, Blocks.MOSSY_COBBLESTONE, Blocks.BRICKS, Blocks.OAK_PLANKS, Blocks.STONE, Blocks.CRAFTING_TABLE, Blocks.FURNACE, Blocks.BOOKSHELF, Blocks.GLASS};
            Block[] row1 = {Blocks.COAL_ORE, Blocks.IRON_ORE, Blocks.GOLD_ORE, Blocks.DIAMOND_ORE, Blocks.REDSTONE_ORE, Blocks.COBBLESTONE, Blocks.BRICKS, Blocks.OAK_PLANKS, Blocks.OAK_LOG};
            String[] modRow2Ids = {
                    "allthemodium:allthemodium_ore",
                    "allthemodium:vibranium_ore",
                    "allthemodium:unobtainium_ore",
                    "mekanism:metallurgic_infuser",
                    "ae2:controller",
                    "create:brass_casing",
                    "powah:energizing_orb",
                    "modern_industrialization:runic_enchantment_printer",
                    "ars_nouveau:enchanting_apparatus"
            };
            for (int i = 0; i < row0.length; i++) {
                int x = i - 4;
                BlockState s0 = row0[i].defaultBlockState();
                if (row0[i] == Blocks.FURNACE) {
                    s0 = s0.setValue(net.minecraft.world.level.block.FurnaceBlock.FACING, Direction.NORTH)
                            .setValue(net.minecraft.world.level.block.FurnaceBlock.LIT, true);
                }
                sl.setBlockAndUpdate(base.offset(x, 0, 7), s0);
                sl.setBlockAndUpdate(base.offset(x, 1, 7), row1[i].defaultBlockState());
                Block mb = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                        .getOptional(net.minecraft.resources.ResourceLocation.parse(modRow2Ids[i]))
                        .orElse(Blocks.OAK_PLANKS);
                sl.setBlockAndUpdate(base.offset(x, 2, 7), mb.defaultBlockState());
            }
            // Sunken foreground Water + Submerged Kelp/Seagrass pool (x=2..5, z=1..3) to visually verify smooth water_still & kelp clamp!
            for (int wx = 2; wx <= 5; wx++) {
                for (int wz = 1; wz <= 3; wz++) {
                    sl.setBlockAndUpdate(base.offset(wx, -3, wz), Blocks.SANDSTONE.defaultBlockState());
                    sl.setBlockAndUpdate(base.offset(wx, -2, wz), Blocks.SAND.defaultBlockState());
                    sl.setBlockAndUpdate(base.offset(wx, -1, wz), Blocks.WATER.defaultBlockState());
                }
            }
            sl.setBlockAndUpdate(base.offset(3, -1, 2), Blocks.KELP.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(4, -1, 2), Blocks.SEAGRASS.defaultBlockState());
            // Lantern + Soul Lantern + Campfire + Ender Chest alongside classic chests
            sl.setBlockAndUpdate(base.offset(1, 0, 4), Blocks.ENDER_CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.EnderChestBlock.FACING, Direction.NORTH));
            sl.setBlockAndUpdate(base.offset(3, 0, 4), Blocks.CAMPFIRE.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(-4, 0, 4), Blocks.SOUL_LANTERN.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(4, 0, 4), Blocks.LANTERN.defaultBlockState());
            // Flush ladder on cobblestone + wall torches
            sl.setBlockAndUpdate(base.offset(-4, 0, 6), Blocks.LADDER.defaultBlockState().setValue(net.minecraft.world.level.block.LadderBlock.FACING, Direction.NORTH));
            sl.setBlockAndUpdate(base.offset(-4, 1, 6), Blocks.LADDER.defaultBlockState().setValue(net.minecraft.world.level.block.LadderBlock.FACING, Direction.NORTH));
            sl.setBlockAndUpdate(base.offset(-2, 2, 6), Blocks.WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.WallTorchBlock.FACING, Direction.NORTH));
            sl.setBlockAndUpdate(base.offset(2, 2, 6), Blocks.WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.WallTorchBlock.FACING, Direction.NORTH));

            // Single Chest + properly joined Double Chest (when FACING=NORTH: x=-1 is LEFT, x=0 is RIGHT!)
            sl.setBlockAndUpdate(base.offset(-3, 0, 4), Blocks.CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH));
            sl.setBlockAndUpdate(base.offset(-1, 0, 4), Blocks.CHEST.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.LEFT));
            sl.setBlockAndUpdate(base.offset(0, 0, 4), Blocks.CHEST.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.RIGHT));
            sl.setBlockAndUpdate(base.offset(2, 0, 4), Blocks.TORCH.defaultBlockState());
            // Shade canopy block above the Zombie so it doesn't catch fire in daylight during showcase
            sl.setBlockAndUpdate(base.offset(-2, 4, 6), Blocks.OAK_SLAB.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(-2, 4, 5), Blocks.OAK_SLAB.defaultBlockState());

            // Classic mobs: Zombie (testing BOTH arms & legs!), Creeper, Cow, Sheep, Pig
            spawnPoseMob(sl, EntityType.ZOMBIE, base.getX() - 2.0, base.getY(), base.getZ() + 5.6, 180f);
            spawnPoseMob(sl, EntityType.CREEPER, base.getX() - 0.5, base.getY(), base.getZ() + 5.6, 180f);
            spawnPoseMob(sl, EntityType.COW, base.getX() + 1.2, base.getY(), base.getZ() + 5.6, 180f);
            spawnPoseMob(sl, EntityType.SHEEP, base.getX() + 2.8, base.getY(), base.getZ() + 5.6, 180f);
            spawnPoseMob(sl, EntityType.PIG, base.getX() + 3.2, base.getY(), base.getZ() + 3.6, 180f);

            // Dropped items (Torch, Iron Pickaxe, Diamond Sword, Cobblestone)
            spawnGroundItem(sl, base.getX() - 1.5, base.getY() + 0.1, base.getZ() + 2.5, new ItemStack(Items.TORCH, 1));
            spawnGroundItem(sl, base.getX() - 0.3, base.getY() + 0.1, base.getZ() + 2.5, new ItemStack(Items.IRON_PICKAXE, 1));
            spawnGroundItem(sl, base.getX() + 0.9, base.getY() + 0.1, base.getZ() + 2.5, new ItemStack(Items.DIAMOND_SWORD, 1));
            spawnGroundItem(sl, base.getX() + 2.0, base.getY() + 0.1, base.getZ() + 2.5, new ItemStack(Items.COBBLESTONE, 1));

            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) {
                p.teleportTo(sl, base.getX() + 0.5, base.getY() + 1.2, base.getZ() - 1.5, 0f, 12f);
            }
        });
    }

    private void setWorldTime(Minecraft mc, long time) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv != null) srv.execute(() -> srv.overworld().setDayTime(time));
    }

    private void setPlayerHeldItem(Minecraft mc, ItemStack stack) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv != null) {
            srv.execute(() -> {
                var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
                if (p != null) p.setItemInHand(InteractionHand.MAIN_HAND, stack);
            });
        }
    }

    private void teleportToNearestVillage(Minecraft mc) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        srv.execute(() -> {
            ServerLevel sl = srv.overworld();
            sl.setDayTime(4000L);
            BlockPos found = sl.findNearestMapStructure(StructureTags.VILLAGE, autotestAnchor, 64, false);
            BlockPos target = found != null ? found : autotestAnchor.offset(96, 0, 96);
            sl.getChunk(target.getX() >> 4, target.getZ() >> 4);
            int topY = sl.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, target.getX(), target.getZ());
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) {
                p.teleportTo(sl, target.getX() + 0.5, Math.max(66, topY) + 12.0, target.getZ() - 14.0, 0f, 22f);
            }
        });
    }

    private static Block optBlock(String id, Block fallback) {
        return BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(id)).orElse(fallback);
    }

    private void buildOreAndMineralGallery(Minecraft mc) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        BlockPos base = autotestAnchor.offset(24, 0, 0);
        srv.execute(() -> {
            ServerLevel sl = srv.overworld();
            sl.setDayTime(3500L);
            for (int dx = -6; dx <= 6; dx++) for (int dz = -2; dz <= 8; dz++) {
                sl.setBlockAndUpdate(base.offset(dx, -1, dz), Blocks.SMOOTH_STONE.defaultBlockState());
                for (int dy = 0; dy <= 7; dy++) sl.setBlockAndUpdate(base.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
            }
            Block[][] rows = {
                {Blocks.COAL_ORE, Blocks.IRON_ORE, Blocks.COPPER_ORE, Blocks.GOLD_ORE, Blocks.REDSTONE_ORE, Blocks.LAPIS_ORE, Blocks.EMERALD_ORE, Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE},
                {optBlock("alltheores:zinc_ore", Blocks.IRON_ORE), optBlock("alltheores:tin_ore", Blocks.COPPER_ORE), optBlock("alltheores:lead_ore", Blocks.COAL_ORE),
                 optBlock("alltheores:silver_ore", Blocks.GOLD_ORE), optBlock("alltheores:uranium_ore", Blocks.EMERALD_ORE), optBlock("alltheores:osmium_ore", Blocks.LAPIS_ORE),
                 optBlock("alltheores:platinum_ore", Blocks.DIAMOND_ORE), optBlock("alltheores:nickel_ore", Blocks.IRON_ORE), optBlock("alltheores:aluminum_ore", Blocks.COPPER_ORE)},
                {optBlock("allthemodium:allthemodium_ore", Blocks.GOLD_BLOCK), optBlock("allthemodium:vibranium_ore", Blocks.EMERALD_BLOCK), optBlock("allthemodium:unobtainium_ore", Blocks.AMETHYST_BLOCK),
                 Blocks.NETHER_QUARTZ_ORE, Blocks.NETHER_GOLD_ORE, Blocks.ANCIENT_DEBRIS, Blocks.AMETHYST_BLOCK, Blocks.CRYING_OBSIDIAN, Blocks.SHROOMLIGHT},
                {Blocks.IRON_BLOCK, Blocks.GOLD_BLOCK, Blocks.DIAMOND_BLOCK, Blocks.EMERALD_BLOCK, Blocks.OBSIDIAN, Blocks.ICE, Blocks.SEA_LANTERN, Blocks.VERDANT_FROGLIGHT, Blocks.PEARLESCENT_FROGLIGHT}
            };
            for (int r = 0; r < rows.length; r++) {
                for (int c = 0; c < rows[r].length; c++) {
                    sl.setBlockAndUpdate(base.offset(c - 4, r, 6), rows[r][c].defaultBlockState());
                }
            }
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) p.teleportTo(sl, base.getX() + 0.5, base.getY() + 1.2, base.getZ() - 0.5, 0f, 8f);
        });
    }

    private void buildTorchesAndBlockEntityGallery(Minecraft mc) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        BlockPos base = autotestAnchor.offset(48, 0, 0);
        srv.execute(() -> {
            ServerLevel sl = srv.overworld();
            sl.setDayTime(3500L);
            for (int dx = -6; dx <= 6; dx++) for (int dz = -2; dz <= 8; dz++) {
                sl.setBlockAndUpdate(base.offset(dx, -1, dz), Blocks.STONE_BRICKS.defaultBlockState());
                for (int dy = 0; dy <= 7; dy++) sl.setBlockAndUpdate(base.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
            }
            // Back wall with Wall Torches (Normal, Soul, Redstone), Wall Sign, Banner, Bell, Lit & Unlit Furnaces & Lamps!
            for (int dx = -4; dx <= 4; dx++) for (int dy = 0; dy <= 3; dy++) {
                sl.setBlockAndUpdate(base.offset(dx, dy, 6), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            }
            // Side pillars for EAST & WEST tilted wall torches!
            for (int dy = 0; dy <= 2; dy++) {
                sl.setBlockAndUpdate(base.offset(-4, dy, 4), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(4, dy, 4), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            }
            sl.setBlockAndUpdate(base.offset(-3, 1, 5), Blocks.WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.WallTorchBlock.FACING, Direction.NORTH));
            sl.setBlockAndUpdate(base.offset(-1, 1, 5), Blocks.SOUL_WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.WallTorchBlock.FACING, Direction.NORTH));
            sl.setBlockAndUpdate(base.offset(1, 1, 5), Blocks.REDSTONE_WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.RedstoneWallTorchBlock.FACING, Direction.NORTH));
            sl.setBlockAndUpdate(base.offset(-3, 1, 4), Blocks.WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.WallTorchBlock.FACING, Direction.EAST));
            sl.setBlockAndUpdate(base.offset(3, 1, 4), Blocks.WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.WallTorchBlock.FACING, Direction.WEST));
            sl.setBlockAndUpdate(base.offset(3, 1, 5), Blocks.WHITE_WALL_BANNER.defaultBlockState().setValue(net.minecraft.world.level.block.WallBannerBlock.FACING, Direction.NORTH));
            // Lit vs Unlit Furnace & Redstone Lamp side-by-side!
            sl.setBlockAndUpdate(base.offset(-2, 0, 5), Blocks.FURNACE.defaultBlockState().setValue(net.minecraft.world.level.block.FurnaceBlock.FACING, Direction.NORTH).setValue(net.minecraft.world.level.block.FurnaceBlock.LIT, false));
            sl.setBlockAndUpdate(base.offset(-1, 0, 5), Blocks.FURNACE.defaultBlockState().setValue(net.minecraft.world.level.block.FurnaceBlock.FACING, Direction.NORTH).setValue(net.minecraft.world.level.block.FurnaceBlock.LIT, true));
            sl.setBlockAndUpdate(base.offset(0, 0, 5), Blocks.REDSTONE_LAMP.defaultBlockState().setValue(net.minecraft.world.level.block.RedstoneLampBlock.LIT, false));
            sl.setBlockAndUpdate(base.offset(1, 0, 5), Blocks.REDSTONE_LAMP.defaultBlockState().setValue(net.minecraft.world.level.block.RedstoneLampBlock.LIT, true));
            // Foreground row: Standing Torch, Lantern, Soul Lantern, Campfire, Enchanting Table, Brewing Stand, Anvil, Decorated Pot, Spawner, Red Bed!
            sl.setBlockAndUpdate(base.offset(-3, 0, 3), Blocks.TORCH.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(-2, 0, 3), Blocks.LANTERN.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(-1, 0, 3), Blocks.SOUL_LANTERN.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(0, 0, 3), Blocks.CAMPFIRE.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(1, 0, 3), Blocks.ENCHANTING_TABLE.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(2, 0, 3), Blocks.ANVIL.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(3, 0, 3), Blocks.DECORATED_POT.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(2, 0, 5), Blocks.SPAWNER.defaultBlockState());
            sl.setBlockAndUpdate(base.offset(-3, 0, 5), Blocks.OAK_SIGN.defaultBlockState());
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) p.teleportTo(sl, base.getX() + 0.5, base.getY() + 1.5, base.getZ() - 0.5, 0f, 10f);
        });
    }

    private void buildExtendedMobAndObjectZoo(Minecraft mc) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        BlockPos base = autotestAnchor.offset(72, 0, 0);
        srv.execute(() -> {
            ServerLevel sl = srv.overworld();
            sl.setDayTime(3500L);
            for (int dx = -7; dx <= 7; dx++) for (int dz = -2; dz <= 10; dz++) {
                sl.setBlockAndUpdate(base.offset(dx, -1, dz), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int dy = 0; dy <= 8; dy++) sl.setBlockAndUpdate(base.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
            }
            // Back row (tall mobs): Iron Golem, Enderman, Blaze, Horse, Witch, Skeleton, Bogged, Piglin
            spawnPoseMob(sl, EntityType.IRON_GOLEM, base.getX() - 4.2, base.getY(), base.getZ() + 7.0, 165f);
            spawnPoseMob(sl, EntityType.ENDERMAN,   base.getX() - 2.6, base.getY(), base.getZ() + 7.0, 172f);
            spawnPoseMob(sl, EntityType.BLAZE,      base.getX() - 1.2, base.getY(), base.getZ() + 7.0, 178f);
            spawnPoseMob(sl, EntityType.HORSE,      base.getX() + 0.4, base.getY(), base.getZ() + 7.0, 182f);
            spawnPoseMob(sl, EntityType.WITCH,      base.getX() + 2.0, base.getY(), base.getZ() + 7.0, 188f);
            spawnPoseMob(sl, EntityType.SKELETON,   base.getX() + 3.2, base.getY(), base.getZ() + 7.0, 192f);
            spawnPoseMob(sl, EntityType.BOGGED,     base.getX() + 4.4, base.getY(), base.getZ() + 7.0, 198f);
            // Front row (small mobs & objects): Wolf, Pig, Chicken, Boat, Minecart, Armor Stand, Squid
            spawnPoseMob(sl, EntityType.WOLF,       base.getX() - 3.4, base.getY(), base.getZ() + 4.2, 165f);
            spawnPoseMob(sl, EntityType.PIG,        base.getX() - 2.2, base.getY(), base.getZ() + 4.2, 172f);
            spawnPoseMob(sl, EntityType.CHICKEN,    base.getX() - 1.1, base.getY(), base.getZ() + 4.2, 178f);
            spawnNonMobEntity(sl, EntityType.BOAT,        base.getX() + 0.4, base.getY(), base.getZ() + 4.2, 180f);
            spawnNonMobEntity(sl, EntityType.MINECART,    base.getX() + 2.0, base.getY(), base.getZ() + 4.2, 180f);
            spawnNonMobEntity(sl, EntityType.ARMOR_STAND, base.getX() + 3.2, base.getY(), base.getZ() + 4.2, 180f);
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) p.teleportTo(sl, base.getX() + 0.5, base.getY() + 1.8, base.getZ() - 0.8, 0f, 10f);
        });
    }

    private static void spawnNonMobEntity(ServerLevel sl, EntityType<?> type, double x, double y, double z, float yaw) {
        var e = type.create(sl);
        if (e != null) {
            e.moveTo(x, y, z, yaw, 0f);
            e.setNoGravity(true);
            e.setInvulnerable(true);
            sl.addFreshEntity(e);
        }
    }

    private void buildUndergroundCaveAndTeleport(Minecraft mc, boolean lit) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        srv.execute(() -> {
            ServerLevel sl = srv.overworld();
            BlockPos cave = new BlockPos(autotestAnchor.getX(), -48, autotestAnchor.getZ());
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -2; dz <= 8; dz++) {
                    for (int dy = -1; dy <= 5; dy++) {
                        boolean shell = Math.abs(dx) == 4 || dz == -2 || dz == 8 || dy == -1 || dy == 5;
                        sl.setBlockAndUpdate(cave.offset(dx, dy, dz), shell ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.AIR.defaultBlockState());
                    }
                }
            }
            sl.setBlockAndUpdate(cave.offset(-2, 1, 7), Blocks.DEEPSLATE_DIAMOND_ORE.defaultBlockState());
            sl.setBlockAndUpdate(cave.offset(-1, 2, 7), optBlock("alltheores:zinc_ore", Blocks.DEEPSLATE_DIAMOND_ORE).defaultBlockState());
            sl.setBlockAndUpdate(cave.offset(2, 1, 7), Blocks.DEEPSLATE_GOLD_ORE.defaultBlockState());
            if (lit) {
                sl.setBlockAndUpdate(cave.offset(-3, 2, 4), Blocks.WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.WallTorchBlock.FACING, Direction.EAST));
                sl.setBlockAndUpdate(cave.offset(3, 2, 4), Blocks.WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.WallTorchBlock.FACING, Direction.WEST));
                sl.setBlockAndUpdate(cave.offset(-2, 0, 5), Blocks.TORCH.defaultBlockState());
                for (int lx = 1; lx <= 3; lx++) for (int lz = 4; lz <= 6; lz++) {
                    sl.setBlockAndUpdate(cave.offset(lx, -1, lz), Blocks.LAVA.defaultBlockState());
                }
            }
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) p.teleportTo(sl, cave.getX() + 0.5, cave.getY() + 0.5, cave.getZ() + 0.5, 0f, 12f);
        });
    }

    private void teleportToDimensionWithStage(Minecraft mc, ResourceKey<Level> dimKey, String tag) {
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null) return;
        srv.execute(() -> {
            ServerLevel target = srv.getLevel(dimKey);
            if (target == null) {
                LOG.warn("[ModernTekkitPT-Autotest] Dimension {} not loaded, skipping teleport", dimKey.location());
                return;
            }
            int tx = 0, tz = 0;
            target.getChunk(0, 0);
            int ty;
            if ("nether".equals(tag)) {
                ty = 64;
                // Carve a scenic Nether overlook window so the player is never stuck inside solid netherrack
                for (int dx = -4; dx <= 4; dx++) for (int dz = -2; dz <= 10; dz++) for (int dy = 0; dy <= 5; dy++) {
                    target.setBlockAndUpdate(new BlockPos(tx + dx, ty + dy, tz + dz), Blocks.AIR.defaultBlockState());
                }
                for (int dx = -4; dx <= 4; dx++) for (int dz = -2; dz <= 10; dz++) {
                    target.setBlockAndUpdate(new BlockPos(tx + dx, ty - 1, tz + dz), Blocks.NETHERRACK.defaultBlockState());
                }
                for (int lx = -2; lx <= 2; lx++) for (int lz = 5; lz <= 8; lz++) {
                    target.setBlockAndUpdate(new BlockPos(tx + lx, ty - 1, tz + lz), Blocks.LAVA.defaultBlockState());
                }
                target.setBlockAndUpdate(new BlockPos(tx - 3, ty + 2, tz + 6), Blocks.GLOWSTONE.defaultBlockState());
                target.setBlockAndUpdate(new BlockPos(tx + 3, ty + 1, tz + 6), Blocks.NETHER_BRICKS.defaultBlockState());
                target.setBlockAndUpdate(new BlockPos(tx + 3, ty + 2, tz + 6), Blocks.SHROOMLIGHT.defaultBlockState());
            } else if ("end".equals(tag)) {
                ty = Math.max(62, target.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 0, 12)) + 6;
                tx = 0; tz = 12;
            } else if ("aether".equals(tag)) {
                // Find an actual floating Aether island surface so we never float over empty void!
                ty = 72;
                outer:
                for (int r = 0; r <= 128; r += 16) {
                    for (int gx = -r; gx <= r; gx += 16) {
                        for (int gz = -r; gz <= r; gz += 16) {
                            target.getChunk(gx >> 4, gz >> 4);
                            int h = target.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, gx, gz);
                            if (h > 40) {
                                tx = gx; tz = gz; ty = h + 5;
                                break outer;
                            }
                        }
                    }
                }
            } else {
                ty = Math.max(40, target.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 0, 0)) + 6;
            }
            var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
            if (p != null) p.teleportTo(target, tx + 0.5, ty + 1.0, tz + 0.5, 0f, 12f);
        });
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
        MinecraftServer srv = mc.getSingleplayerServer();
        if (srv == null || autotestAnchor == null) return;
        BlockPos base = autotestAnchor;
        srv.execute(() -> {
            ServerLevel sl = srv.overworld();
            Block willowDoor = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("biomeswevegone:willow_door")).orElse(Blocks.OAK_DOOR);
            if (!mutate) {
                for (int dx = -6; dx <= 6; dx++) {
                    for (int dz = -2; dz <= 12; dz++) {
                        sl.setBlockAndUpdate(base.offset(dx, -1, dz), Blocks.GRASS_BLOCK.defaultBlockState());
                        for (int dy = 0; dy <= 10; dy++) {
                            sl.setBlockAndUpdate(base.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
                        }
                    }
                }
                // Planks wall + Glass windows + Willow Door (z=+8, x=0) + Oak Door (z=+8, x=-3)
                for (int dx = -4; dx <= 3; dx++) {
                    for (int dy = 0; dy <= 3; dy++) {
                        if ((dx == 0 || dx == -3) && (dy == 0 || dy == 1)) continue;
                        BlockState st = (dx == -1 || dx == 2) && dy == 1 ? Blocks.GLASS.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState();
                        sl.setBlockAndUpdate(base.offset(dx, dy, 8), st);
                    }
                }
                placeDoor(sl, base.offset(0, 0, 8), willowDoor, false);
                placeDoor(sl, base.offset(-3, 0, 8), Blocks.OAK_DOOR, false);

                // Water pond with submerged kelp & seagrass on the right (-5..-2, z=4..6 -> player left is +x, right is -x when yaw=0 facing +z!)
                for (int dx = -5; dx <= -2; dx++) {
                    for (int dz = 4; dz <= 6; dz++) {
                        sl.setBlockAndUpdate(base.offset(dx, -2, dz), Blocks.SAND.defaultBlockState());
                        sl.setBlockAndUpdate(base.offset(dx, -1, dz), Blocks.WATER.defaultBlockState());
                    }
                }
                sl.setBlockAndUpdate(base.offset(-3, -1, 5), Blocks.KELP_PLANT.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(-4, -1, 5), Blocks.SEAGRASS.defaultBlockState());

                // Modded ATM10 Machines + Chests (facing player NORTH!) + Lit Furnace + Pipes + Slab/Stairs + Horizontal Log + Torch!
                Block mekInfuser = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("mekanism:metallurgic_infuser")).orElse(Blocks.BLAST_FURNACE);
                Block ae2Ctrl = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("ae2:controller")).orElse(Blocks.FURNACE);
                Block pipeBlock = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("pipez:item_pipe"))
                        .or(() -> BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("mekanism:basic_universal_cable")))
                        .orElse(Blocks.OAK_FENCE);
                BlockState infuserSt = mekInfuser.defaultBlockState();
                if (infuserSt.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)) {
                    infuserSt = infuserSt.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
                }
                sl.setBlockAndUpdate(base.offset(-1, 0, 7), infuserSt);
                sl.setBlockAndUpdate(base.offset(-2, 0, 7), Blocks.GLOWSTONE.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(3, 0, 7), ae2Ctrl.defaultBlockState());
                // Unobstructed foreground Chest showcase (z=3, facing NORTH directly toward camera!):
                // Single Oak Chest, Seamless Double Oak Chest (LEFT+RIGHT), Ender Chest, Trapped Chest, Shulker Box!
                sl.setBlockAndUpdate(base.offset(4, 0, 3), Blocks.CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH));
                sl.setBlockAndUpdate(base.offset(1, 0, 3), Blocks.CHEST.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH)
                        .setValue(net.minecraft.world.level.block.ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.LEFT));
                sl.setBlockAndUpdate(base.offset(2, 0, 3), Blocks.CHEST.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH)
                        .setValue(net.minecraft.world.level.block.ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.RIGHT));
                sl.setBlockAndUpdate(base.offset(-1, 0, 3), Blocks.ENDER_CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.EnderChestBlock.FACING, Direction.NORTH));
                sl.setBlockAndUpdate(base.offset(-2, 0, 3), Blocks.TRAPPED_CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH));
                sl.setBlockAndUpdate(base.offset(-3, 0, 3), Blocks.RED_SHULKER_BOX.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(2, 0, 7), Blocks.CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH));
                sl.setBlockAndUpdate(base.offset(-2, 0, 6), Blocks.FURNACE.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.FurnaceBlock.FACING, Direction.NORTH)
                        .setValue(net.minecraft.world.level.block.FurnaceBlock.LIT, true));
                // Connected horizontal + vertical pipe run between Chest, Machine, and Wall!
                sl.setBlockAndUpdate(base.offset(1, 0, 7), pipeBlock.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(1, 1, 7), pipeBlock.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(2, 1, 7), pipeBlock.defaultBlockState());
                // Oak Slab + Oak Stairs (unobstructed!) + Standing Torch + Horizontal Oak Log (AXIS=X)
                sl.setBlockAndUpdate(base.offset(-1, 0, 6), Blocks.OAK_SLAB.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(4, 0, 5), Blocks.OAK_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING, Direction.SOUTH));
                sl.setBlockAndUpdate(base.offset(0, 0, 6), Blocks.TORCH.defaultBlockState());
                sl.setBlockAndUpdate(base.offset(5, 0, 5), Blocks.OAK_LOG.defaultBlockState().setValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS, Direction.Axis.X));
                // Oak Tree on left (+5, z=7)
                for (int dy = 0; dy <= 3; dy++) sl.setBlockAndUpdate(base.offset(5, dy, 7), Blocks.OAK_LOG.defaultBlockState());
                for (int lx = 4; lx <= 6; lx++) for (int lz = 6; lz <= 8; lz++) sl.setBlockAndUpdate(base.offset(lx, 4, lz), Blocks.OAK_LEAVES.defaultBlockState());

                // 6 Real Skinned Mobs ALL facing the player (yaw=180 -> -Z toward camera!) + 4 Ground Items!
                spawnPoseMob(sl, EntityType.COW, base.getX() - 2.6, base.getY(), base.getZ() + 5.2, 165f);
                spawnPoseMob(sl, EntityType.CREEPER, base.getX() - 1.3, base.getY(), base.getZ() + 5.2, 175f);
                spawnPoseMob(sl, EntityType.ZOMBIE, base.getX() - 0.1, base.getY(), base.getZ() + 5.1, 180f);
                spawnPoseMob(sl, EntityType.VILLAGER, base.getX() + 1.1, base.getY(), base.getZ() + 5.1, 185f);
                spawnPoseMob(sl, EntityType.SHEEP, base.getX() + 2.3, base.getY(), base.getZ() + 5.2, 195f);
                spawnPoseMob(sl, EntityType.SPIDER, base.getX() + 3.6, base.getY(), base.getZ() + 5.1, 200f);

                spawnGroundItem(sl, base.getX() - 1.2, base.getY() + 0.3, base.getZ() + 1.9, new ItemStack(Items.DIAMOND_SWORD));
                spawnGroundItem(sl, base.getX() - 0.2, base.getY() + 0.3, base.getZ() + 1.9, new ItemStack(Items.TORCH));
                spawnGroundItem(sl, base.getX() + 0.8, base.getY() + 0.3, base.getZ() + 1.9, new ItemStack(Items.DIAMOND_BLOCK));
                spawnGroundItem(sl, base.getX() + 1.8, base.getY() + 0.3, base.getZ() + 1.9, new ItemStack(Items.IRON_PICKAXE));

                var p = srv.getPlayerList().getPlayers().stream().findFirst().orElse(null);
                if (p != null) p.teleportTo(base.getX() + 0.5, base.getY() + 1.8, base.getZ() - 0.2);
            } else {
                // Live mutation: open both doors, chop tree, place glowing Sea Lantern!
                placeDoor(sl, base.offset(0, 0, 8), willowDoor, true);
                placeDoor(sl, base.offset(-3, 0, 8), Blocks.OAK_DOOR, true);
                for (int dy = 0; dy <= 4; dy++) {
                    for (int lx = 3; lx <= 5; lx++) for (int lz = 6; lz <= 8; lz++) {
                        if (dy == 0 && lx == 3 && (lz == 6 || lz == 7)) continue;
                        if (dy == 0 && lx == 4 && lz == 6) continue;
                        sl.setBlockAndUpdate(base.offset(lx, dy, lz), Blocks.AIR.defaultBlockState());
                    }
                }
                sl.setBlockAndUpdate(base.offset(1, 0, 6), Blocks.SEA_LANTERN.defaultBlockState());
            }
        });
    }

    private static void placeDoor(ServerLevel sl, BlockPos pos, Block doorBlk, boolean open) {
        BlockState dLo = doorBlk.defaultBlockState().setValue(DoorBlock.FACING, Direction.SOUTH)
                .setValue(DoorBlock.OPEN, open).setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
        sl.setBlockAndUpdate(pos, dLo);
        sl.setBlockAndUpdate(pos.above(), dLo.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
    }

    private static void spawnGroundItem(ServerLevel sl, double x, double y, double z, ItemStack stack) {
        ItemEntity ent = new ItemEntity(sl, x, y, z, stack);
        ent.setDeltaMovement(0, 0, 0);
        ent.setNeverPickUp();
        sl.addFreshEntity(ent);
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
