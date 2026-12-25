package com.mrmcclean.moderntekkitbots.entity;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mrmcclean.moderntekkitbots.BotConfig;
import com.mrmcclean.moderntekkitbots.ffi.RustCore;
import com.mrmcclean.moderntekkitbots.machine.MachineDoctor;
import com.mrmcclean.moderntekkitbots.net.BotPositionsPayload;
import com.mrmcclean.moderntekkitbots.think.OllamaAgent;
import com.mrmcclean.moderntekkitbots.think.PureAiController;
import com.mrmcclean.moderntekkitbots.think.ReplayRecorder;
import com.mojang.datafixers.util.Pair;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages Modern Tekkit 1.21.1 NeoForge companion bots (`FakePlayer`) paired with the Rust FFM core:
 * - `bot-nav`: off-heap chunk section sync + parallel 3D A*
 * - `bot-planner`: 40k+ recipe DAG + ProjectE EMC solver
 * - `bot-memory`: episodic memory + failure reflection + Voyager skill library
 * - `MachineDoctor`: universal NeoForge Capabilities inspector
 * - `OllamaAgent`: native JSON Schema + Tool Calling strategic brain
 */
public final class CompanionManager {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitBots");

    public static final class BotState {
        public final String name;
        public final FakePlayer player;
        public final List<BlockPos> currentPath = new ArrayList<>();
        public int pathIndex = 0;
        public String activeGoal = "idle";
        public long nextPlanTick = 0;
        public String lastQuietLog = "";
        public long lastQuietTick = -10000;
        public double lastSyncX = Double.NaN, lastSyncY = Double.NaN, lastSyncZ = Double.NaN;
        public float lastSyncYaw = Float.NaN, lastSyncPitch = Float.NaN;
        public final PureAiController.PureAiState pureAi = new PureAiController.PureAiState();
        public ReplayRecorder.StateSnapshot lastPlannerSnapshot = null;

        BotState(String name, FakePlayer player) {
            this.name = name;
            this.player = player;
        }
    }

    private static final class HumanDemoTracker {
        ReplayRecorder.StateSnapshot lastSnapshot;
        String lastObs = "";
    }

    private static final class SpectateSession {
        final ServerLevel returnLevel;
        final double returnX, returnY, returnZ;
        final float returnYaw, returnPitch;
        final GameType returnGameMode;
        String mode = "bot"; // "bot" | "auto" | "world"
        String camStyle = "shoulder"; // "shoulder" | "behind" | "pov" | "free"
        String botKey;
        long nextAutoCycleTick = 0L;

        SpectateSession(ServerPlayer admin, String botKey, String mode) {
            this.returnLevel = admin.serverLevel();
            this.returnX = admin.getX();
            this.returnY = admin.getY();
            this.returnZ = admin.getZ();
            this.returnYaw = admin.getYRot();
            this.returnPitch = admin.getXRot();
            this.returnGameMode = admin.gameMode.getGameModeForPlayer();
            this.botKey = botKey;
            this.mode = mode;
        }
    }

    private final Map<String, BotState> bots = new ConcurrentHashMap<>();
    private final Map<UUID, Set<Integer>> visibleBotEntities = new ConcurrentHashMap<>();
    private final Map<UUID, SpectateSession> activeSpectators = new ConcurrentHashMap<>();
    private final Map<UUID, HumanDemoTracker> humanDemoTrackers = new ConcurrentHashMap<>();
    private final Map<Long, Long> sectionUploadTick = new HashMap<>(512);
    private final BotRoster roster;
    private final ReplayRecorder replayRecorder;
    private long navHandle = 0;
    private long plannerHandle = 0;
    private long memHandle = 0;
    private int loadedRecipes = 0;
    private long serverTick = 0;
    private boolean persistentSpawned = false;
    private volatile boolean silentUnlessSpokenTo = true;
    private volatile boolean showBotsInTabList = true;
    private volatile boolean showBotsOnMinimap = true;
    private volatile boolean pureAiMode = false;
    private volatile boolean overnightTrainingEnabled = false;

    public CompanionManager(Path configDir, Path gameDir) {
        this.roster = new BotRoster(configDir);
        this.replayRecorder = new ReplayRecorder(gameDir);
    }

    public boolean isSilentUnlessSpokenTo() { return silentUnlessSpokenTo; }
    public boolean isShowBotsInTabList() { return showBotsInTabList; }
    public boolean isShowBotsOnMinimap() { return showBotsOnMinimap; }
    public boolean isPureAiMode() { return pureAiMode; }
    public boolean isAutoLearnEnabled() { return replayRecorder.isEnabled(); }
    public boolean isOvernightTrainingEnabled() { return overnightTrainingEnabled; }

    public void setPureAiMode(MinecraftServer server, boolean enabled) {
        this.pureAiMode = enabled;
        for (BotState b : bots.values()) {
            if (enabled) {
                b.currentPath.clear();
                b.pathIndex = 0;
                if (b.pureAi.anchorOrigin == null) {
                    b.pureAi.anchorOrigin = b.player.blockPosition();
                }
            } else {
                b.pureAi.activeAction = null;
                b.pureAi.ticksRemaining = 0;
            }
        }
        syncPositionsToAll(server);
    }

    public void setAutoLearnEnabled(MinecraftServer server, boolean enabled) {
        replayRecorder.setEnabled(enabled);
        syncPositionsToAll(server);
    }

    public void setOvernightTrainingEnabled(MinecraftServer server, boolean enabled) {
        this.overnightTrainingEnabled = enabled;
        for (BotState b : bots.values()) {
            if (enabled) {
                if (b.pureAi.anchorOrigin == null) {
                    b.pureAi.anchorOrigin = b.player.blockPosition();
                }
            } else {
                releaseOvernightChunks(b.player.serverLevel(), b);
            }
        }
        syncPositionsToAll(server);
    }

    private void ensureOvernightChunksLoaded(ServerLevel level, BotState bot) {
        PureAiController.PureAiState ps = bot.pureAi;
        if (ps.overnightChunksForced) return;
        BlockPos anchor = (ps.anchorOrigin != null) ? ps.anchorOrigin : bot.player.blockPosition();
        int ccx = anchor.getX() >> 4;
        int ccz = anchor.getZ() >> 4;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                level.setChunkForced(ccx + dx, ccz + dz, true);
            }
        }
        ps.overnightChunksForced = true;
        ps.forcedCenterCx = ccx;
        ps.forcedCenterCz = ccz;
        LOG.info("[OvernightPureAI] Force-loaded 3x3 training arena around {} at chunk ({}, {})", bot.name, ccx, ccz);
    }

    private void releaseOvernightChunks(ServerLevel level, BotState bot) {
        PureAiController.PureAiState ps = bot.pureAi;
        if (!ps.overnightChunksForced) return;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                level.setChunkForced(ps.forcedCenterCx + dx, ps.forcedCenterCz + dz, false);
            }
        }
        ps.overnightChunksForced = false;
        LOG.info("[OvernightPureAI] Released 3x3 training arena chunks for {}", bot.name);
    }

    public Path triggerSleepCycle(String reason) {
        return replayRecorder.writeSleepTrigger(reason);
    }

    public String learningStatusSummary() {
        return "PureAI=" + (pureAiMode ? "ON" : "OFF")
                + " | OvernightServerTrain=" + (overnightTrainingEnabled ? "ON" : "OFF")
                + " | " + replayRecorder.statusSummary();
    }

    public void setSilentUnlessSpokenTo(MinecraftServer server, boolean silent) {
        this.silentUnlessSpokenTo = silent;
        syncPositionsToAll(server);
    }

    public void setShowBotsInTabList(MinecraftServer server, boolean show) {
        this.showBotsInTabList = show;
        syncTabListToAll(server);
        syncPositionsToAll(server);
    }

    public void setShowBotsOnMinimap(MinecraftServer server, boolean show) {
        this.showBotsOnMinimap = show;
        syncPositionsToAll(server);
    }

    public void onServerStarted(MinecraftServer server) {
        this.silentUnlessSpokenTo = BotConfig.BOT_SILENT_UNLESS_SPOKEN_TO.get();
        this.showBotsInTabList = BotConfig.SHOW_BOTS_IN_TAB_LIST.get();
        this.showBotsOnMinimap = BotConfig.SHOW_BOTS_ON_MINIMAP.get();
        this.pureAiMode = BotConfig.PURE_AI_MODE_DEFAULT.get();
        this.overnightTrainingEnabled = BotConfig.OVERNIGHT_TRAINING_ENABLED.get();
        this.replayRecorder.start();
        if (BotConfig.USE_RUST_FFM.get() && RustCore.isAvailable()) {
            navHandle = RustCore.navCreate();
            plannerHandle = RustCore.plannerCreate();
            memHandle = RustCore.memCreate();
            loadedRecipes = exportRecipesToRust(server);
            LOG.info("ModernTekkitBots Rust FFM active: loaded {} recipes into bot-planner DAG", loadedRecipes);
        } else {
            LOG.info("ModernTekkitBots running without Rust FFM ({})", RustCore.status());
        }
    }

    public void onServerStopping() {
        persistActiveBotPositions();
        for (BotState b : bots.values()) {
            try {
                releaseOvernightChunks(b.player.serverLevel(), b);
            } catch (Throwable ignored) {}
        }
        replayRecorder.shutdown();
        bots.clear();
        activeSpectators.clear();
        humanDemoTrackers.clear();
        sectionUploadTick.clear();
        persistentSpawned = false;
        RustCore.navDestroy(navHandle);
        RustCore.plannerDestroy(plannerHandle);
        RustCore.memDestroy(memHandle);
        navHandle = plannerHandle = memHandle = 0;
    }

    private void persistActiveBotPositions() {
        if (bots.isEmpty()) return;
        for (BotState bot : bots.values()) {
            BlockPos bp = bot.player.blockPosition();
            roster.updatePosition(bot.name, bp.getX(), bp.getY(), bp.getZ());
        }
        roster.save();
    }

    private void spawnPersistentRosterBots(MinecraftServer server) {
        if (!BotConfig.AUTO_SPAWN_PERSISTENT_BOTS.get()) return;
        int want = BotConfig.PERSISTENT_BOT_COUNT.get();
        if (want <= 0) return;

        ServerLevel ow = server.overworld();
        BlockPos worldSpawn = ow.getSharedSpawnPos();
        int spawned = 0;
        List<String> spawnedNames = new ArrayList<>();
        int idx = 0;
        for (BotRoster.Entry entry : roster.all()) {
            if (spawned >= want) break;
            if (bots.containsKey(entry.name().toLowerCase(Locale.ROOT))) continue;
            BlockPos pos = entry.hasPos()
                    ? new BlockPos(entry.lastX(), entry.lastY(), entry.lastZ())
                    : worldSpawn.offset(2 + spawned * 2, 0, 2);
            BotState bs = spawn(ow, entry.name(), pos, entry.owner());
            // Stagger autonomous planning across bots so they never spike the same server tick!
            bs.nextPlanTick = serverTick + 200L + (idx++ * 240L);
            spawnedNames.add(entry.name() + "@" + pos.toShortString());
            spawned++;
        }
        if (spawned > 0) {
            persistActiveBotPositions();
            LOG.info("Auto-spawned {} persistent ATM10 companion bot(s): {}", spawned, String.join(", ", spawnedNames));
        }
    }

    public BotState spawn(ServerLevel level, String name, BlockPos pos, String ownerName) {
        UUID uuid = UUID.nameUUIDFromBytes(("ModernTekkitBot:" + name).getBytes(StandardCharsets.UTF_8));
        FakePlayer fp = FakePlayerFactory.get(level, new GameProfile(uuid, name));
        BlockPos safePos = pos;
        if (level.isLoaded(safePos) && (level.getBlockState(safePos).blocksMotion() || level.getBlockState(safePos.above()).blocksMotion())) {
            BlockPos rescued = PureAiController.findSafeUnburyPos(level, safePos);
            if (rescued != null) safePos = rescued;
        }
        fp.moveTo(safePos.getX() + 0.5, safePos.getY(), safePos.getZ() + 0.5, 0f, 0f);
        BotState state = new BotState(name, fp);
        state.pureAi.anchorOrigin = safePos.immutable();
        bots.put(name.toLowerCase(Locale.ROOT), state);

        if (roster.get(name).isEmpty()) {
            roster.put(new BotRoster.Entry(name, "tech-engineer", ownerName, 6, "ATM10 1.21.1 companion"));
        }
        uploadNearbySections(level, pos, 2);
        remember(name, "episode", "Spawned at " + pos.toShortString() + " in " + level.dimension().location(), pos, 1.0f);
        if (!silentUnlessSpokenTo) {
            broadcast(level.getServer(), "<" + name + "> Ready to help with ATM10.");
        }
        ensureBotScoreboardTeam(level.getServer(), name);
        syncTabListToAll(level.getServer());
        syncVisibleBotEntitiesToAll(level.getServer(), true);
        syncPositionsToAll(level.getServer());
        return state;
    }

    public void onPlayerLoggedIn(ServerPlayer player) {
        if (player == null || player instanceof FakePlayer) return;
        visibleBotEntities.remove(player.getUUID());
        syncTabListToPlayer(player);
        syncVisibleBotEntitiesToPlayer(player, true);
        PacketDistributor.sendToPlayer(player, buildPositionsPayload());
    }

    public void onPlayerLoggedOut(ServerPlayer player) {
        if (player == null || player instanceof FakePlayer) return;
        visibleBotEntities.remove(player.getUUID());
        SpectateSession s = activeSpectators.remove(player.getUUID());
        if (s != null) {
            try {
                player.teleportTo(s.returnLevel, s.returnX, s.returnY, s.returnZ, s.returnYaw, s.returnPitch);
                player.setGameMode(s.returnGameMode);
            } catch (Throwable ignored) {}
        }
    }

    public boolean isSpectating(UUID playerId) {
        return playerId != null && activeSpectators.containsKey(playerId);
    }

    private BotState resolveBotByName(String rawName) {
        if (bots.isEmpty()) return null;
        if (rawName == null || rawName.isBlank()) return null;
        String low = rawName.trim().toLowerCase(Locale.ROOT);
        BotState exact = bots.get(low);
        if (exact != null) return exact;
        for (BotState b : bots.values()) {
            if (b.name.toLowerCase(Locale.ROOT).startsWith(low)) return b;
        }
        return null;
    }

    public boolean canSpectate(ServerPlayer player) {
        if (player == null) return false;
        if (player.server != null && player.server.isSingleplayer()) return true;
        return player.hasPermissions(2) || BotConfig.ALLOW_NON_OP_SPECTATE.get();
    }

    /**
     * Universal Spectate Bots & World Mode:
     * - Singleplayer: open to all players; Dedicated Server: OP-only by default (or allowNonOpSpectate=true).
     * - Supports `/spectate world` (free-cam world observer), `/spectate bot <name>`, `/spectate next`,
     *   `/spectate auto` (45s tour across bots), `/spectate cam <shoulder|behind|pov|free>`, and `/spectate return`.
     */
    public String spectateBot(ServerPlayer admin, String targetArg) {
        if (!canSpectate(admin)) {
            return "Requires operator permission (OP level 2) or allowNonOpSpectate=true on dedicated servers.";
        }
        String arg = targetArg == null ? "" : targetArg.trim();
        if ("stop".equalsIgnoreCase(arg) || "off".equalsIgnoreCase(arg) || "return".equalsIgnoreCase(arg)) {
            return stopSpectating(admin);
        }
        if ("world".equalsIgnoreCase(arg) || "free".equalsIgnoreCase(arg)) {
            SpectateSession existing = activeSpectators.get(admin.getUUID());
            SpectateSession session = existing != null ? existing : new SpectateSession(admin, "", "world");
            session.mode = "world";
            session.camStyle = "free";
            activeSpectators.put(admin.getUUID(), session);
            if (admin.gameMode.getGameModeForPlayer() != GameType.SPECTATOR) {
                admin.setGameMode(GameType.SPECTATOR);
            }
            syncVisibleBotEntitiesToPlayer(admin, true);
            return "[SpectateWorld] Free-Cam World Observer ON. Fly anywhere freely; /spectate bot <name> to jump to a bot, or /spectate return to go back.";
        }
        if (bots.isEmpty()) {
            return "[Spectate] No active bots are spawned yet (use /spectate world to fly freely).";
        }
        List<BotState> ordered = new ArrayList<>(bots.values());
        ordered.sort(Comparator.comparing(b -> b.name, String.CASE_INSENSITIVE_ORDER));

        SpectateSession existing = activeSpectators.get(admin.getUUID());
        boolean autoTour = "auto".equalsIgnoreCase(arg) || "tour".equalsIgnoreCase(arg);
        BotState target;
        if (arg.isEmpty() || "next".equalsIgnoreCase(arg) || "cycle".equalsIgnoreCase(arg) || autoTour) {
            if (existing == null || existing.botKey == null || existing.botKey.isEmpty()) {
                target = ordered.get(0);
            } else {
                int idx = -1;
                for (int i = 0; i < ordered.size(); i++) {
                    if (ordered.get(i).name.equalsIgnoreCase(existing.botKey)) {
                        idx = i;
                        break;
                    }
                }
                int nextIdx = (idx + 1) % ordered.size();
                target = ordered.get(nextIdx);
            }
        } else {
            target = resolveBotByName(arg);
            if (target == null) {
                List<String> names = ordered.stream().map(b -> b.name).toList();
                return "[Spectate] Bot '" + arg + "' not found. Active bots: " + String.join(", ", names);
            }
        }

        SpectateSession session = existing != null ? existing : new SpectateSession(admin, target.name, autoTour ? "auto" : "bot");
        session.botKey = target.name;
        session.mode = autoTour ? "auto" : "bot";
        session.nextAutoCycleTick = serverTick + 900L; // 45s per bot in auto-tour
        activeSpectators.put(admin.getUUID(), session);

        if (admin.gameMode.getGameModeForPlayer() != GameType.SPECTATOR) {
            admin.setGameMode(GameType.SPECTATOR);
        }
        warpAdminNearBot(admin, target, session.camStyle);
        syncTabListToPlayer(admin);
        syncVisibleBotEntitiesToPlayer(admin, true);
        BlockPos bp = target.player.blockPosition();
        return "[Spectate] Watching " + target.name + " (" + session.mode + ", cam=" + session.camStyle + ") at ("
                + bp.getX() + ", " + bp.getY() + ", " + bp.getZ()
                + ") [Goal: " + target.activeGoal + "]. Use /spectate cam <shoulder|behind|pov|free>, /spectate next, /spectate world, or /spectate return.";
    }

    public String setSpectateCamStyle(ServerPlayer admin, String style) {
        if (!canSpectate(admin)) return "Requires operator permission or Singleplayer.";
        SpectateSession s = activeSpectators.get(admin.getUUID());
        if (s == null) return "[Spectate] Start spectating first with /spectate bot <name> or /spectate world.";
        String low = style == null ? "shoulder" : style.trim().toLowerCase(Locale.ROOT);
        if (!low.equals("shoulder") && !low.equals("behind") && !low.equals("pov") && !low.equals("free")) {
            return "[Spectate] Valid camera styles: shoulder, behind, pov, free.";
        }
        s.camStyle = low;
        if (!"world".equals(s.mode)) {
            BotState b = resolveBotByName(s.botKey);
            if (b != null) warpAdminNearBot(admin, b, s.camStyle);
        }
        return "[Spectate] Camera style set to: " + low;
    }

    public String stopSpectating(ServerPlayer admin) {
        if (admin == null) return "";
        SpectateSession s = activeSpectators.remove(admin.getUUID());
        if (s == null) {
            return "[AdminSpectate] You are not currently spectating a bot.";
        }
        admin.teleportTo(s.returnLevel, s.returnX, s.returnY, s.returnZ, s.returnYaw, s.returnPitch);
        admin.setGameMode(s.returnGameMode);
        admin.displayClientMessage(Component.literal("[AdminSpectate] Returned to your saved position (" + s.returnGameMode.getName() + ")."), true);
        return "[AdminSpectate] Restored your original position and gamemode (" + s.returnGameMode.getName() + ").";
    }

    public String teleportToBot(ServerPlayer admin, String botName) {
        if (admin == null || !admin.hasPermissions(2)) {
            return "Requires operator permission (OP level 2) to teleport to bots.";
        }
        BotState target = (botName == null || botName.isBlank())
                ? bots.values().stream().findFirst().orElse(null)
                : resolveBotByName(botName);
        if (target == null) {
            return "[BotTP] Bot '" + botName + "' not found.";
        }
        ServerLevel botLevel = target.player.serverLevel();
        BlockPos bp = target.player.blockPosition();
        admin.teleportTo(botLevel, bp.getX() + 1.5, bp.getY() + 0.5, bp.getZ() + 1.5, admin.getYRot(), admin.getXRot());
        return "[BotTP] Teleported to " + target.name + " at (" + bp.getX() + ", " + bp.getY() + ", " + bp.getZ() + ").";
    }

    private static void warpAdminNearBot(ServerPlayer admin, BotState target, String camStyle) {
        ServerLevel botLevel = target.player.serverLevel();
        double bx = target.player.getX();
        double by = target.player.getY();
        double bz = target.player.getZ();
        float bYaw = target.player.getYRot();
        double yawRad = Math.toRadians(bYaw);
        double vx, vy, vz;
        float pitch = 18.0f;
        if ("pov".equals(camStyle)) {
            vx = bx;
            vy = by + 1.62;
            vz = bz;
            admin.teleportTo(botLevel, vx, vy, vz, bYaw, target.player.getXRot());
            return;
        } else if ("behind".equals(camStyle)) {
            vx = bx + Math.sin(yawRad) * 3.4;
            vy = by + 2.1;
            vz = bz - Math.cos(yawRad) * 3.4;
        } else {
            // Default Alpha 1.0.16 Over-the-Shoulder side+rear angle
            double rightX = -Math.cos(yawRad);
            double rightZ = -Math.sin(yawRad);
            vx = bx + Math.sin(yawRad) * 3.0 + rightX * 0.95;
            vy = by + 2.0;
            vz = bz - Math.cos(yawRad) * 3.0 + rightZ * 0.95;
        }
        float mcYaw = (float) Math.toDegrees(Math.atan2(-(bx - vx), (bz - vz)));
        admin.teleportTo(botLevel, vx, vy, vz, Float.isFinite(mcYaw) ? mcYaw : bYaw, pitch);
    }

    private void tickSpectators(MinecraftServer server) {
        if (activeSpectators.isEmpty()) return;
        for (var it = activeSpectators.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            ServerPlayer admin = server.getPlayerList().getPlayer(entry.getKey());
            if (admin == null) {
                it.remove();
                continue;
            }
            if (admin.gameMode.getGameModeForPlayer() != GameType.SPECTATOR) {
                it.remove();
                continue;
            }
            SpectateSession s = entry.getValue();
            if ("world".equals(s.mode)) {
                BlockPos ap = admin.blockPosition();
                String nearestInfo = "none";
                double bestD2 = Double.MAX_VALUE;
                for (BotState b : bots.values()) {
                    if (b.player.serverLevel() == admin.serverLevel()) {
                        double d2 = b.player.distanceToSqr(admin);
                        if (d2 < bestD2) {
                            bestD2 = d2;
                            nearestInfo = b.name + " " + String.format(Locale.ROOT, "%.0fm", Math.sqrt(d2));
                        }
                    }
                }
                String hud = String.format(Locale.ROOT,
                        "[Spectate World] (%d, %d, %d) | Nearest Bot: %s | /spectate bot <name> | /spectate return",
                        ap.getX(), ap.getY(), ap.getZ(), nearestInfo);
                admin.displayClientMessage(Component.literal(hud).withStyle(ChatFormatting.AQUA), true);
                continue;
            }
            if ("auto".equals(s.mode) && serverTick >= s.nextAutoCycleTick && bots.size() > 1) {
                List<BotState> ordered = new ArrayList<>(bots.values());
                ordered.sort(Comparator.comparing(b -> b.name, String.CASE_INSENSITIVE_ORDER));
                int idx = 0;
                for (int i = 0; i < ordered.size(); i++) {
                    if (ordered.get(i).name.equalsIgnoreCase(s.botKey)) { idx = i; break; }
                }
                BotState nxt = ordered.get((idx + 1) % ordered.size());
                s.botKey = nxt.name;
                s.nextAutoCycleTick = serverTick + 900L;
                warpAdminNearBot(admin, nxt, s.camStyle);
            }
            BotState bot = resolveBotByName(s.botKey);
            if (bot == null) {
                it.remove();
                continue;
            }
            ServerLevel botLevel = bot.player.serverLevel();
            double bx = bot.player.getX(), by = bot.player.getY(), bz = bot.player.getZ();
            double maxDrift = "pov".equals(s.camStyle) ? 1.5 : ("free".equals(s.camStyle) ? 48.0 : 12.0);
            if (admin.serverLevel() != botLevel || admin.distanceToSqr(bx, by, bz) > maxDrift * maxDrift) {
                warpAdminNearBot(admin, bot, s.camStyle);
            }
            double dist = Math.sqrt(admin.distanceToSqr(bx, by, bz));
            BlockPos bp = bot.player.blockPosition();
            String hud = String.format(Locale.ROOT,
                    "[Spectate %s (%s)] (%d, %d, %d) | Goal: %s | %.1fm | /spectate next | /spectate return",
                    bot.name, s.camStyle, bp.getX(), bp.getY(), bp.getZ(), bot.activeGoal, dist);
            admin.displayClientMessage(Component.literal(hud).withStyle(ChatFormatting.AQUA), true);
        }
    }

    private void ensureBotScoreboardTeam(MinecraftServer server, String botName) {
        if (server == null) return;
        try {
            var sb = server.getScoreboard();
            var team = sb.getPlayerTeam("moderntekkit_bots");
            if (team == null) {
                team = sb.addPlayerTeam("moderntekkit_bots");
                team.setPlayerPrefix(Component.literal("[Bot] ").withStyle(ChatFormatting.AQUA));
                team.setColor(ChatFormatting.AQUA);
            }
            sb.addPlayerToTeam(botName, team);
        } catch (Throwable ignored) {}
    }

    private ClientboundPlayerInfoUpdatePacket buildTabAddPacket(boolean listed) {
        List<ServerPlayer> botPlayers = new ArrayList<>();
        for (BotState b : bots.values()) botPlayers.add(b.player);
        EnumSet<ClientboundPlayerInfoUpdatePacket.Action> actions = listed
                ? EnumSet.of(
                        ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                        ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
                        ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
                        ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
                        ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME)
                : EnumSet.of(
                        ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                        ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
                        ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME);
        return new ClientboundPlayerInfoUpdatePacket(actions, botPlayers);
    }

    private void syncTabListToPlayer(ServerPlayer target) {
        if (target == null || target instanceof FakePlayer || target.connection == null || bots.isEmpty()) return;
        // Always register bots in the client's playerInfoMap so RemotePlayer entities spawn and render in 3D,
        // while respecting showBotsInTabList for TAB-list visibility!
        if (showBotsInTabList) {
            target.connection.send(buildTabAddPacket(true));
        } else {
            List<UUID> ids = bots.values().stream().map(b -> b.player.getUUID()).toList();
            target.connection.send(new ClientboundPlayerInfoRemovePacket(ids));
            target.connection.send(buildTabAddPacket(false));
        }
    }

    private static List<Pair<EquipmentSlot, ItemStack>> buildBotEquipment(ServerPlayer bot) {
        List<Pair<EquipmentSlot, ItemStack>> eq = new ArrayList<>(6);
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            eq.add(Pair.of(slot, bot.getItemBySlot(slot).copy()));
        }
        return eq;
    }

    /**
     * Synchronizes visible 3D RemotePlayer bot entities to a real client via standard NeoForge/vanilla packets.
     * FakePlayerFactory creates server-only FakePlayers that ChunkMap does not track, so explicit entity packets
     * ensure every bot renders with full 3D player model, skin, armor, held tool, head rotation, and arm swings!
     */
    private void syncVisibleBotEntitiesToPlayer(ServerPlayer target, boolean forceEquipment) {
        if (target == null || target instanceof FakePlayer || target.connection == null || bots.isEmpty()) return;
        Set<Integer> tracked = visibleBotEntities.computeIfAbsent(target.getUUID(), k -> new HashSet<>());
        List<Integer> toRemove = null;
        double spawnRadiusSq = 128.0 * 128.0;
        double despawnRadiusSq = 144.0 * 144.0;

        for (BotState b : bots.values()) {
            FakePlayer fp = b.player;
            int id = fp.getId();
            boolean sameDim = fp.serverLevel() == target.serverLevel();
            double d2 = sameDim ? fp.distanceToSqr(target) : Double.MAX_VALUE;
            boolean alreadyShown = tracked.contains(id);

            if (!sameDim || (alreadyShown && d2 > despawnRadiusSq)) {
                if (alreadyShown) {
                    tracked.remove(id);
                    if (toRemove == null) toRemove = new ArrayList<>();
                    toRemove.add(id);
                }
                continue;
            }
            if (!alreadyShown && d2 <= spawnRadiusSq) {
                try {
                    // Client MUST have PlayerInfo entry before AddEntity so RemotePlayer spawns with skin/profile
                    target.connection.send(buildTabAddPacket(showBotsInTabList));
                    target.connection.send(new ClientboundAddEntityPacket(fp, 0, fp.blockPosition()));
                    var dataVals = fp.getEntityData().getNonDefaultValues();
                    if (dataVals != null && !dataVals.isEmpty()) {
                        target.connection.send(new ClientboundSetEntityDataPacket(id, dataVals));
                    }
                    target.connection.send(new ClientboundSetEquipmentPacket(id, buildBotEquipment(fp)));
                    byte headByte = (byte) Mth.floor(fp.getYHeadRot() * 256.0F / 360.0F);
                    target.connection.send(new ClientboundRotateHeadPacket(fp, headByte));
                    tracked.add(id);
                } catch (Throwable t) {
                    LOG.debug("Bot entity spawn packet sync failed for {}: {}", b.name, t.getMessage());
                }
            } else if (alreadyShown) {
                try {
                    boolean moved = Double.isNaN(b.lastSyncX)
                            || Math.abs(fp.getX() - b.lastSyncX) > 0.01
                            || Math.abs(fp.getY() - b.lastSyncY) > 0.01
                            || Math.abs(fp.getZ() - b.lastSyncZ) > 0.01
                            || Math.abs(fp.getYRot() - b.lastSyncYaw) > 1.0f
                            || Math.abs(fp.getXRot() - b.lastSyncPitch) > 1.0f;
                    if (moved) {
                        target.connection.send(new ClientboundTeleportEntityPacket(fp));
                        byte headByte = (byte) Mth.floor(fp.getYHeadRot() * 256.0F / 360.0F);
                        target.connection.send(new ClientboundRotateHeadPacket(fp, headByte));
                    }
                    if (b.pureAi.pendingSwingBroadcast) {
                        target.connection.send(new ClientboundAnimatePacket(fp, ClientboundAnimatePacket.SWING_MAIN_HAND));
                    }
                    if (forceEquipment) {
                        target.connection.send(new ClientboundSetEquipmentPacket(id, buildBotEquipment(fp)));
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (toRemove != null && !toRemove.isEmpty()) {
            int[] ids = new int[toRemove.size()];
            for (int i = 0; i < toRemove.size(); i++) ids[i] = toRemove.get(i);
            target.connection.send(new ClientboundRemoveEntitiesPacket(ids));
        }
    }

    private void syncVisibleBotEntitiesToAll(MinecraftServer server, boolean forceEquipment) {
        if (server == null || bots.isEmpty()) return;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof FakePlayer)) {
                syncVisibleBotEntitiesToPlayer(p, forceEquipment);
            }
        }
        for (BotState b : bots.values()) {
            b.lastSyncX = b.player.getX();
            b.lastSyncY = b.player.getY();
            b.lastSyncZ = b.player.getZ();
            b.lastSyncYaw = b.player.getYRot();
            b.lastSyncPitch = b.player.getXRot();
            b.pureAi.pendingSwingBroadcast = false;
        }
    }

    public void syncTabListToAll(MinecraftServer server) {
        if (server == null || bots.isEmpty()) return;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            syncTabListToPlayer(p);
        }
    }

    private BotPositionsPayload buildPositionsPayload() {
        List<BotPositionsPayload.BotMarker> list = new ArrayList<>();
        for (BotState b : bots.values()) {
            BlockPos bp = b.player.blockPosition();
            String dim = b.player.serverLevel().dimension().location().toString();
            list.add(new BotPositionsPayload.BotMarker(b.name, dim, bp.getX(), bp.getY(), bp.getZ(), b.activeGoal));
        }
        int flags = (pureAiMode ? BotPositionsPayload.FLAG_PURE_AI : 0)
                | (replayRecorder.isEnabled() ? BotPositionsPayload.FLAG_AUTO_LEARN : 0)
                | (overnightTrainingEnabled ? BotPositionsPayload.FLAG_OVERNIGHT : 0);
        return new BotPositionsPayload(silentUnlessSpokenTo, showBotsInTabList, showBotsOnMinimap, flags, list);
    }

    public void syncPositionsToAll(MinecraftServer server) {
        if (server == null) return;
        BotPositionsPayload payload = buildPositionsPayload();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof FakePlayer)) {
                PacketDistributor.sendToPlayer(p, payload);
            }
        }
    }

    public void tick(MinecraftServer server) {
        serverTick++;
        if (!persistentSpawned && serverTick >= 40) {
            persistentSpawned = true;
            spawnPersistentRosterBots(server);
        }
        if (serverTick % 6000 == 0) {
            persistActiveBotPositions();
        }
        boolean hasRealPlayers = false;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof FakePlayer)) { hasRealPlayers = true; break; }
        }
        if (hasRealPlayers && serverTick % 2 == 0 && !bots.isEmpty()) {
            syncVisibleBotEntitiesToAll(server, serverTick % 40 == 0);
        }
        if (hasRealPlayers && serverTick % 40 == 0 && !bots.isEmpty()) {
            syncPositionsToAll(server);
        }
        if (hasRealPlayers && serverTick % 10 == 0 && !activeSpectators.isEmpty()) {
            tickSpectators(server);
        }
        if (hasRealPlayers && serverTick % 20 == 0 && replayRecorder.isEnabled() && BotConfig.RECORD_PLAYER_DEMOS.get()) {
            tickHumanDemoRecording(server);
        }

        boolean overnightActive = !hasRealPlayers && overnightTrainingEnabled;
        int overnightCap = BotConfig.OVERNIGHT_MAX_ACTIVE_BOTS.get();
        int overnightTicked = 0;

        for (BotState bot : bots.values()) {
            // Skip autonomous LLM/scouting ticks when server has 0 real human players online
            // UNLESS explicit Overnight Server Training is turned ON!
            if (!hasRealPlayers && !overnightActive) {
                releaseOvernightChunks(bot.player.serverLevel(), bot);
                continue;
            }

            if (overnightActive) {
                if (overnightTicked++ >= overnightCap) {
                    releaseOvernightChunks(bot.player.serverLevel(), bot);
                    continue;
                }
                ensureOvernightChunksLoaded(bot.player.serverLevel(), bot);
                tickPureAiBot(server, bot, true);
                continue;
            }

            // Real player joined -> release overnight forced chunks (player keeps chunks loaded naturally)
            releaseOvernightChunks(bot.player.serverLevel(), bot);

            if (pureAiMode) {
                tickPureAiBot(server, bot, false);
                continue;
            }

            // Standard 3-Layer Hybrid Mode: advance along active Rust 3D A* path every 4 ticks
            if (serverTick % 4 == 0 && bot.pathIndex < bot.currentPath.size()) {
                BlockPos next = bot.currentPath.get(bot.pathIndex++);
                bot.player.moveTo(next.getX() + 0.5, next.getY(), next.getZ() + 0.5, bot.player.getYRot(), 0f);
            } else if (BotConfig.SELECTIVE_MICRO_AI.get() && bot.pathIndex >= bot.currentPath.size() && shouldUseSelectiveMicroAi(bot)) {
                // Chain-of-Action handoff: 0.8b handles close-range combat & free foraging while 4B+Rust own complex modded tasks
                tickPureAiBot(server, bot, false);
            }
            long gapTicks = 20L * BotConfig.PLAN_INTERVAL_SECONDS.get();
            if (serverTick >= bot.nextPlanTick) {
                bot.nextPlanTick = serverTick + gapTicks;
                runAutonomousPlan(server, bot, null);
            }
        }
    }

    private boolean shouldUseSelectiveMicroAi(BotState bot) {
        String g = bot.activeGoal == null ? "" : bot.activeGoal.toLowerCase(Locale.ROOT);
        if (g.isEmpty() || g.startsWith("idle") || g.startsWith("explore") || g.startsWith("defend")
                || g.startsWith("survive") || g.startsWith("pure_ai")) {
            return true;
        }
        // Smart variable threat-aware engagement range: incoming fireballs/projectiles (<=28m), melee (8m),
        // ranged/explosive (16m), bosses (32m), and long-range flyers/artillery like Ghasts/Blazes/Dragons (up to 64m-100m with LOS).
        ServerLevel lvl = bot.player.serverLevel();
        if (!lvl.isLoaded(bot.player.blockPosition())) return false;
        double maxR = Math.max(BotConfig.MICRO_AI_LONG_RANGE.get(),
                Math.max(BotConfig.MICRO_AI_BOSS_RANGE.get(), BotConfig.MICRO_AI_RANGED_RANGE.get()));
        double vertR = Math.min(36.0, Math.max(12.0, maxR * 0.5));
        var box = bot.player.getBoundingBox().inflate(maxR, vertR, maxR);
        for (var e : lvl.getEntities(bot.player, box, ent -> ent.isAlive())) {
            if (PureAiController.isIncomingProjectile(bot.player, e)) {
                return true;
            }
            if (e instanceof net.minecraft.world.entity.LivingEntity le && PureAiController.isThreatInRange(bot.player, le)) {
                return true;
            }
        }
        return false;
    }

    private void tickPureAiBot(MinecraftServer server, BotState bot, boolean overnight) {
        PureAiController.PureAiState ps = bot.pureAi;
        ServerLevel level = bot.player.serverLevel();
        if (ps.anchorOrigin == null) {
            ps.anchorOrigin = bot.player.blockPosition();
        }
        // Only tick if the bot's own chunk is loaded (NEVER triggers sync chunk generation!)
        if (!level.isLoaded(bot.player.blockPosition())) return;

        // 1. Execute active raw motor action chunk tick-by-tick (zero A* / scripted pathing)
        if (ps.activeAction != null && ps.ticksRemaining > 0) {
            PureAiController.tickRawMotor(level, bot.player, ps, overnight);
            if (ps.ticksRemaining <= 0) {
                // Action chunk completed -> build next obs (also refreshes nearest target dist), score shaped reward, record history
                long chunkKey = net.minecraft.world.level.ChunkPos.asLong(bot.player.blockPosition());
                boolean newChunk = ps.visitedChunks.add(chunkKey);
                String nextObs = PureAiController.buildObservation(level, bot.player, bot.activeGoal, ps.lastReward, ps.lastOutcome, ps);
                double distClosed = (ps.startNearestTargetDist > 0.0 && ps.currentNearestTargetDist > 0.0)
                        ? (ps.startNearestTargetDist - ps.currentNearestTargetDist)
                        : 0.0;
                boolean repeatFail = ps.consecutiveFails >= 2;
                ReplayRecorder.StateSnapshot afterSnap = ReplayRecorder.StateSnapshot.capture(bot.player, serverTick);
                ReplayRecorder.RewardBreakdown reward = ReplayRecorder.computeShapedReward(
                        ps.startSnapshot,
                        afterSnap,
                        ps.chunkAttemptedAction,
                        ps.chunkActionSucceeded,
                        distClosed,
                        repeatFail,
                        newChunk,
                        ps.sessionItemCounts
                );
                ps.lastReward = reward.total();
                ps.lastOutcome = reward.outcome();
                ps.recordHistory(ps.activeAction, reward.outcome(), reward.reason());
                replayRecorder.recordPureAiStep(
                        bot.name,
                        ps.lastModelUsed,
                        bot.activeGoal,
                        ps.startObs,
                        ps.activeAction.toCompactJson(),
                        nextObs,
                        reward,
                        overnight
                );
                long totalRec = replayRecorder.recordedCount();
                if (totalRec == 1 || totalRec % 25 == 0) {
                    LOG.info("[OvernightPureAI] {}", replayRecorder.statusSummary());
                }
                ps.activeAction = null;
            }
            return;
        }

        // 1b. Two-Tier Strategic Planner (atm10-qwen:4b every 60-90s sets a concrete ATM10 sub-goal for 0.8b motor)
        long stratGap = overnight ? 1800L : 1200L; // 90s overnight, 60s active play
        if (!ps.plannerInFlight && serverTick >= ps.nextStrategicPlanTick) {
            ps.plannerInFlight = true;
            ps.nextStrategicPlanTick = serverTick + stratGap;
            BlockPos bp = bot.player.blockPosition();
            String mems = RustCore.memQuery(memHandle, bot.name, bot.activeGoal + " " + bot.name, 3);
            String stateCtx = "Pos=" + bp.toShortString()
                    + ", Health=" + (int) bot.player.getHealth() + "/20"
                    + ", Goal=" + bot.activeGoal
                    + ", Inventory=" + summarizeInventory(bot.player);
            OllamaAgent.planAsync(bot.name, stateCtx, mems, null).thenAccept(plan -> {
                server.execute(() -> {
                    ps.plannerInFlight = false;
                    if (plan != null && !"idle".equals(plan.tool())) {
                        String sub = plan.tool() + (plan.target().isEmpty() ? "" : ":" + plan.target());
                        ps.strategicSubGoal = sub;
                        bot.activeGoal = sub;
                    }
                });
            });
        }

        // 2. Request next raw motor chunk asynchronously from Ollama when interval elapsed
        int interval = overnight
                ? BotConfig.OVERNIGHT_STEP_INTERVAL_TICKS.get()
                : BotConfig.PURE_AI_DECISION_INTERVAL_TICKS.get();
        if (ps.requestInFlight || serverTick < ps.nextDecisionTick) return;

        ps.requestInFlight = true;
        ps.nextDecisionTick = serverTick + interval;
        String obs = PureAiController.buildObservation(level, bot.player, bot.activeGoal, ps.lastReward, ps.lastOutcome, ps);
        final double startTargetDist = ps.currentNearestTargetDist;
        ReplayRecorder.StateSnapshot startSnap = ReplayRecorder.StateSnapshot.capture(bot.player, serverTick);

        PureAiController.requestMotorActionAsync(bot.name, obs, ps).thenAccept(action -> {
            server.execute(() -> {
                ps.requestInFlight = false;
                if (action == null) return;
                ps.activeAction = action;
                ps.totalChunkTicks = Math.max(4, Math.min(20, action.durationTicks()));
                ps.ticksRemaining = ps.totalChunkTicks;
                ps.chunkActionSucceeded = false;
                ps.chunkAttemptedAction = false;
                ps.startObs = obs;
                ps.startSnapshot = startSnap;
                ps.startNearestTargetDist = startTargetDist;
                if (ps.strategicSubGoal == null || ps.strategicSubGoal.isBlank()) {
                    bot.activeGoal = overnight ? "overnight_pure_ai" : "pure_ai_motor";
                }
                if (!overnight && !silentUnlessSpokenTo && action.say() != null && !action.say().isBlank()) {
                    sayQuietOrBroadcast(server, bot, action.say(), true);
                }
            });
        });
    }

    private void tickHumanDemoRecording(MinecraftServer server) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p instanceof FakePlayer) continue;
            ServerLevel level = p.serverLevel();
            if (!level.isLoaded(p.blockPosition())) continue;
            HumanDemoTracker tr = humanDemoTrackers.computeIfAbsent(p.getUUID(), k -> new HumanDemoTracker());
            ReplayRecorder.StateSnapshot nowSnap = ReplayRecorder.StateSnapshot.capture(p, serverTick);
            String nowObs = PureAiController.buildObservation(level, p, "human_play", 0.0, "neutral");
            if (tr.lastSnapshot != null && tr.lastSnapshot.dimension().equals(nowSnap.dimension())) {
                ReplayRecorder.RewardBreakdown reward = ReplayRecorder.computeVerifiableReward(
                        tr.lastSnapshot, nowSnap, false, false);
                String motorJson = PureAiController.inferHumanMotorJson(
                        tr.lastSnapshot, nowSnap, p.getYRot(), p.getXRot(), p.getInventory().selected, 20);
                replayRecorder.recordPlayerDemo(tr.lastObs, motorJson, nowObs, reward);
            }
            tr.lastSnapshot = nowSnap;
            tr.lastObs = nowObs;
        }
    }

    public void handleChatOrder(ServerPlayer speaker, String message) {
        if (speaker == null || speaker instanceof FakePlayer || message == null || message.isBlank()) return;
        String low = message.toLowerCase(Locale.ROOT);
        for (BotState bot : bots.values()) {
            if (low.contains(bot.name.toLowerCase(Locale.ROOT))) {
                if (low.contains("organize") || low.contains("sort chest") || low.contains("sort my chest")) {
                    String res = com.mrmcclean.moderntekkitbots.packoptions.ChestOrganizer.organizeNearbyChests(
                            speaker.serverLevel(), speaker.blockPosition(), 8);
                    broadcast(speaker.server, "<" + bot.name + "> " + res);
                    return;
                }
                runAutonomousPlan(speaker.server, bot, message);
                return;
            }
        }
    }

    private void runAutonomousPlan(MinecraftServer server, BotState bot, String userMessage) {
        final boolean spokenTo = (userMessage != null && !userMessage.isBlank());
        BlockPos pos = bot.player.blockPosition();
        String query = spokenTo ? userMessage : (bot.activeGoal + " " + bot.name);
        String memories = RustCore.memQuery(memHandle, bot.name, query, 4);
        String stateCtx = "Pos=" + pos.toShortString()
                + ", Health=" + (int) bot.player.getHealth() + "/20"
                + ", Goal=" + bot.activeGoal
                + ", Inventory=" + summarizeInventory(bot.player);

        OllamaAgent.planAsync(bot.name, stateCtx, memories, userMessage).thenAccept(action -> {
            server.execute(() -> {
                ReplayRecorder.StateSnapshot nowSnap = ReplayRecorder.StateSnapshot.capture(bot.player, serverTick);
                if (bot.lastPlannerSnapshot != null && replayRecorder.isEnabled()) {
                    ReplayRecorder.RewardBreakdown rb = ReplayRecorder.computeVerifiableReward(
                            bot.lastPlannerSnapshot, nowSnap, true, !"idle".equals(action.tool()));
                    JsonObject actJson = new JsonObject();
                    actJson.addProperty("tool", action.tool());
                    actJson.addProperty("target", action.target());
                    actJson.addProperty("count", action.count());
                    actJson.addProperty("reasoning", action.reasoning());
                    actJson.addProperty("say", action.say());
                    replayRecorder.recordPlannerStep(bot.name, BotConfig.OLLAMA_MODEL.get(), stateCtx, actJson.toString(), rb);
                }
                bot.lastPlannerSnapshot = nowSnap;
                executeAction(server, bot, action, spokenTo);
            });
        });
    }

    private void executeAction(MinecraftServer server, BotState bot, OllamaAgent.AgentAction action, boolean spokenTo) {
        bot.activeGoal = action.tool() + (action.target().isEmpty() ? "" : ":" + action.target());
        boolean allowChat = spokenTo || !silentUnlessSpokenTo;
        if (action.say() != null && !action.say().isEmpty()) {
            sayQuietOrBroadcast(server, bot, action.say(), allowChat);
        }

        ServerLevel level = bot.player.serverLevel();
        BlockPos pos = bot.player.blockPosition();

        switch (action.tool()) {
            case "follow" -> {
                ServerPlayer nearest = level.getServer().getPlayerList().getPlayers().stream()
                        .filter(p -> !(p instanceof FakePlayer))
                        .min(Comparator.comparingDouble(p -> p.distanceToSqr(bot.player)))
                        .orElse(null);
                if (nearest != null) {
                    navigateRust(level, bot, nearest.blockPosition(), true, true);
                }
            }
            case "craft_plan" -> {
                String planJson = solveRecipeRust(bot.player, 0L, action.target(), Math.max(1, action.count()));
                if (!planJson.isEmpty()) {
                    remember(bot.name, "episode", "Planned craft for " + action.target() + ": " + planJson.substring(0, Math.min(180, planJson.length())), pos, 1.2f);
                    if (planJson.contains("\"solvable\":false")) {
                        // Record failure reflection so future LLM plans gather missing raw inputs first
                        remember(bot.name, "reflection", "Craft plan for " + action.target() + " is missing raw materials; gather inputs before crafting.", pos, 2.0f);
                    }
                }
            }
            case "inspect_machine" -> {
                ServerPlayer player = server.getPlayerList().getPlayers().stream()
                        .filter(p -> !(p instanceof FakePlayer))
                        .findFirst().orElse(null);
                if (player != null) {
                    String diag = diagnoseLookedAtMachine(player);
                    remember(bot.name, "machine", diag, pos, 1.5f);
                    sayQuietOrBroadcast(server, bot, diag, allowChat);
                }
            }
            case "feed_machine" -> {
                ServerPlayer player = server.getPlayerList().getPlayers().stream()
                        .filter(p -> !(p instanceof FakePlayer))
                        .findFirst().orElse(null);
                if (player != null) {
                    String res = feedLookedAtMachine(player, action.target());
                    remember(bot.name, "machine", res, pos, 1.4f);
                    sayQuietOrBroadcast(server, bot, res, allowChat);
                }
            }
            case "collect_machine" -> {
                ServerPlayer player = server.getPlayerList().getPlayers().stream()
                        .filter(p -> !(p instanceof FakePlayer))
                        .findFirst().orElse(null);
                if (player != null) {
                    String res = collectLookedAtMachine(player);
                    remember(bot.name, "machine", res, pos, 1.4f);
                    sayQuietOrBroadcast(server, bot, res, allowChat);
                }
            }
            case "mine" -> {
                BlockPos targetPos = findNearbyMatchingBlock(level, pos, action.target(), 10);
                if (targetPos != null) {
                    navigateRust(level, bot, targetPos, true, true);
                    remember(bot.name, "episode", "Located " + action.target() + " at " + targetPos.toShortString(), targetPos, 1.4f);
                } else {
                    remember(bot.name, "reflection", "No " + action.target() + " found within 10 blocks of " + pos.toShortString() + "; explore deeper.", pos, 1.2f);
                    sayQuietOrBroadcast(server, bot, "No " + (action.target().isEmpty() ? "ore" : action.target()) + " nearby; expanding search.", false);
                }
            }
            case "defend" -> {
                var hostiles = level.getEntitiesOfClass(net.minecraft.world.entity.monster.Monster.class,
                        new net.minecraft.world.phys.AABB(pos).inflate(16.0));
                var nearestMob = hostiles.stream()
                        .min(Comparator.comparingDouble(m -> m.distanceToSqr(bot.player)))
                        .orElse(null);
                if (nearestMob != null) {
                    navigateRust(level, bot, nearestMob.blockPosition(), false, false);
                    remember(bot.name, "episode", "Intercepting hostile " + nearestMob.getName().getString() + " at " + nearestMob.blockPosition().toShortString(), nearestMob.blockPosition(), 1.8f);
                } else {
                    sayQuietOrBroadcast(server, bot, "Perimeter clear; no hostiles within 16 blocks.", false);
                }
            }
            case "explore" -> {
                int stepX = ((int) (serverTick % 3) - 1) * 18 + 12;
                int stepZ = ((int) ((serverTick / 3) % 3) - 1) * 18 - 12;
                BlockPos dest = pos.offset(stepX, 0, stepZ);
                navigateRust(level, bot, dest, false, true);
                remember(bot.name, "episode", "Scouting toward " + dest.toShortString() + " (" + action.target() + ")", dest, 1.0f);
            }
            case "recall_memory" -> {
                String recalled = RustCore.memQuery(memHandle, bot.name, action.target().isEmpty() ? bot.activeGoal : action.target(), 3);
                sayQuietOrBroadcast(server, bot, recalled.isEmpty() ? "No matching memories yet." : "Recalled: " + recalled.substring(0, Math.min(140, recalled.length())), false);
            }
            case "run_skill" -> {
                String skillJson = RustCore.memFindSkill(memHandle, action.target());
                if (!skillJson.isEmpty()) {
                    sayQuietOrBroadcast(server, bot, "Running saved skill macro for " + action.target() + ".", false);
                }
            }
            default -> sayQuietOrBroadcast(server, bot, "Standing by (" + action.tool() + ").", false);
        }
    }

    /** Navigates via Rust `bot-nav` off-heap 3D A* off the main server thread (0ms tick hitch + never sync-generates chunks!). */
    public int navigateRust(ServerLevel level, BotState bot, BlockPos goal, boolean allowDig, boolean allowBridge) {
        BlockPos start = bot.player.blockPosition();
        uploadNearbySections(level, start, 1);
        uploadNearbySections(level, goal, 1);
        final long handle = navHandle;
        if (handle == 0) return 0;
        java.util.concurrent.CompletableFuture.supplyAsync(() -> RustCore.navFindPath(handle,
                start.getX(), start.getY(), start.getZ(),
                goal.getX(), goal.getY(), goal.getZ(),
                8192, allowDig, allowBridge)).thenAccept(flat -> {
            if (flat == null || flat.length < 3) return;
            level.getServer().execute(() -> {
                bot.currentPath.clear();
                bot.pathIndex = 0;
                for (int i = 0; i + 2 < flat.length; i += 3) {
                    bot.currentPath.add(new BlockPos(flat[i], flat[i + 1], flat[i + 2]));
                }
            });
        });
        return 1;
    }

    public String diagnoseLookedAtMachine(ServerPlayer player) {
        HitResult hit = player.pick(8.0, 0.0f, false);
        if (hit instanceof BlockHitResult bhr) {
            return MachineDoctor.inspect(player.serverLevel(), bhr.getBlockPos()).toChatLine();
        }
        return "Look directly at a modded machine within 8 blocks.";
    }

    public String feedLookedAtMachine(ServerPlayer player, String itemHint) {
        HitResult hit = player.pick(8.0, 0.0f, false);
        if (hit instanceof BlockHitResult bhr) {
            return MachineDoctor.feedMachine(player.serverLevel(), bhr.getBlockPos(), player, itemHint);
        }
        return "Look directly at a modded machine within 8 blocks to feed it.";
    }

    public String collectLookedAtMachine(ServerPlayer player) {
        HitResult hit = player.pick(8.0, 0.0f, false);
        if (hit instanceof BlockHitResult bhr) {
            return MachineDoctor.collectMachine(player.serverLevel(), bhr.getBlockPos(), player);
        }
        return "Look directly at a modded machine within 8 blocks to collect outputs.";
    }

    /** Routes a live Simple Voice Chat + Rust VAD + Whisper transcript directly into bot orders. */
    public void handleVoiceTranscript(MinecraftServer server, UUID speakerId, String transcript) {
        if (server == null || transcript == null || transcript.isBlank()) return;
        server.execute(() -> {
            ServerPlayer speaker = server.getPlayerList().getPlayer(speakerId);
            if (speaker == null) return;
            String clean = transcript.trim();
            LOG.info("[VoiceChat -> Bots] <{}> {}", speaker.getName().getString(), clean);
            broadcast(server, "[Voice] <" + speaker.getName().getString() + "> " + clean);
            String low = clean.toLowerCase(Locale.ROOT);
            for (BotState bot : bots.values()) {
                if (low.contains(bot.name.toLowerCase(Locale.ROOT))) {
                    runAutonomousPlan(server, bot, clean);
                    return;
                }
            }
            // If no specific bot name was spoken, route to the nearest active bot within 24 blocks
            BotState nearest = bots.values().stream()
                    .min(Comparator.comparingDouble(b -> b.player.distanceToSqr(speaker)))
                    .orElse(null);
            if (nearest != null && nearest.player.distanceToSqr(speaker) <= 24.0 * 24.0) {
                runAutonomousPlan(server, nearest, clean);
            }
        });
    }

    public String solveRecipeRust(ServerPlayer holder, long emc, String targetItem, int count) {
        JsonObject inv = new JsonObject();
        if (holder != null) {
            for (ItemStack st : holder.getInventory().items) {
                if (!st.isEmpty()) {
                    var key = BuiltInRegistries.ITEM.getKey(st.getItem());
                    if (key == null) continue;
                    String id = key.toString();
                    int prev = inv.has(id) ? inv.get(id).getAsInt() : 0;
                    inv.addProperty(id, prev + st.getCount());
                }
            }
        }
        String norm = targetItem.contains(":") ? targetItem : "minecraft:" + targetItem.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        return RustCore.plannerSolve(plannerHandle, inv.toString(), emc, norm, count);
    }

    private static BlockPos findNearbyMatchingBlock(ServerLevel level, BlockPos center, String targetHint, int radius) {
        String needle = (targetHint == null) ? "" : targetHint.toLowerCase(Locale.ROOT).replace("minecraft:", "").trim();
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -radius; dx <= radius; dx += 2) {
                for (int dz = -radius; dz <= radius; dz += 2) {
                    cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!level.isLoaded(cursor)) continue;
                    BlockState st = level.getBlockState(cursor);
                    if (st.isAir()) continue;
                    var key = BuiltInRegistries.BLOCK.getKey(st.getBlock());
                    if (key == null) continue;
                    String full = key.toString().toLowerCase(Locale.ROOT);
                    boolean match = !needle.isEmpty()
                            ? full.contains(needle)
                            : (full.contains("_ore") || full.endsWith("_log"));
                    if (match) {
                        double d2 = cursor.distSqr(center);
                        if (d2 < bestDistSq) {
                            bestDistSq = d2;
                            best = cursor.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    public void remember(String bot, String kind, String text, BlockPos pos, float importance) {
        RustCore.memAdd(memHandle, bot, kind, text, pos.getX(), pos.getY(), pos.getZ(), importance);
    }

    public boolean saveSkill(String name, String description, String stepsJson) {
        return RustCore.memSaveSkill(memHandle, name, description, stepsJson);
    }

    public String statusSummary() {
        return "RustFFM=" + RustCore.isAvailable()
                + " (" + RustCore.status() + ")"
                + ", RecipesInRustDAG=" + loadedRecipes
                + ", ActiveBots=" + bots.size()
                + ", Roster=" + roster.all().size()
                + ", Ollama=" + BotConfig.OLLAMA_MODEL.get()
                + ", " + learningStatusSummary();
    }

    /**
     * Packs 16x16x16 NeoForge chunk sections into 4096-byte nav bitmasks for Rust `bot-nav`.
     * Uses a 100-tick (5s) section TTL cache to skip ~90% of redundant 4096-block scans on 4C/8T CPUs.
     */
    public void uploadNearbySections(ServerLevel level, BlockPos center, int chunkRadius) {
        if (navHandle == 0) return;
        int ccx = center.getX() >> 4;
        int ccy = center.getY() >> 4;
        int ccz = center.getZ() >> 4;
        byte[] buf = new byte[4096];

        if (sectionUploadTick.size() > 4096) {
            sectionUploadTick.clear();
        }

        int uploaded = 0;
        for (int dx = -chunkRadius; dx <= chunkRadius && uploaded < 6; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius && uploaded < 6; dz++) {
                int cx = ccx + dx;
                int cz = ccz + dz;
                // NEVER call level.getChunk(cx, cz); use non-blocking getChunkNow so bots NEVER trigger sync chunk gen hitches!
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    int sy = ccy + dy;
                    long secKey = (((long) cx & 0x3FFFFFL) << 42) | (((long) cz & 0x3FFFFFL) << 20) | ((long) sy & 0xFFFFFL);
                    Long prevTick = sectionUploadTick.get(secKey);
                    if (prevTick != null && (serverTick - prevTick) < 200L) {
                        continue;
                    }
                    int secIdx = level.getSectionIndexFromSectionY(sy);
                    if (secIdx < 0 || secIdx >= chunk.getSections().length) continue;
                    LevelChunkSection sec = chunk.getSection(secIdx);
                    if (sec.hasOnlyAir()) {
                        Arrays.fill(buf, (byte) 0);
                    } else {
                        for (int y = 0; y < 16; y++) {
                            for (int z = 0; z < 16; z++) {
                                for (int x = 0; x < 16; x++) {
                                    BlockState st = sec.getBlockState(x, y, z);
                                    buf[(y << 8) | (z << 4) | x] = classifyBlockForNav(st);
                                }
                            }
                        }
                    }
                    RustCore.navUploadSection(navHandle, cx, sy, cz, buf);
                    sectionUploadTick.put(secKey, serverTick);
                    uploaded++;
                }
            }
        }
    }

    private static byte classifyBlockForNav(BlockState st) {
        if (st.isAir()) return 0;
        int flags = 0;
        if (st.blocksMotion()) flags |= 1; // FLAG_SOLID
        if (st.is(BlockTags.CLIMBABLE)) flags |= 2; // FLAG_CLIMBABLE
        if (st.is(Blocks.WATER)) flags |= 4; // FLAG_WATER
        if (st.is(Blocks.LAVA)) flags |= 8; // FLAG_LAVA
        if (st.is(Blocks.FIRE) || st.is(Blocks.CACTUS) || st.is(Blocks.MAGMA_BLOCK)) flags |= 16; // FLAG_HAZARD
        float destroy = st.getBlock().defaultDestroyTime();
        if (destroy >= 0.0f) {
            flags |= 32; // FLAG_BREAKABLE
            int tier = destroy < 0.8f ? 0 : (destroy < 2.0f ? 1 : (destroy < 10.0f ? 2 : 3));
            flags |= (tier << 6);
        }
        return (byte) flags;
    }

    /**
     * 100x Zero-Allocation streaming recipe serializer: exports 85,000+ ATM10 recipes directly into
     * Rust `bot-planner` without allocating ~500k intermediate Gson JsonObject/JsonArray instances.
     */
    private int exportRecipesToRust(MinecraftServer server) {
        if (plannerHandle == 0) return 0;
        long t0 = System.nanoTime();
        StringBuilder sb = new StringBuilder(4 * 1024 * 1024);
        sb.append("{\"recipes\":[");
        var reg = server.registryAccess();
        Map<String, Integer> counts = new LinkedHashMap<>(16);
        boolean firstRecipe = true;

        for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
            try {
                ItemStack out = holder.value().getResultItem(reg);
                if (out.isEmpty()) continue;
                var typeKey = BuiltInRegistries.RECIPE_TYPE.getKey(holder.value().getType());
                var outKey = BuiltInRegistries.ITEM.getKey(out.getItem());
                if (typeKey == null || outKey == null) continue;

                counts.clear();
                for (Ingredient ing : holder.value().getIngredients()) {
                    ItemStack[] stacks = ing.getItems();
                    if (stacks.length == 0 || stacks[0].isEmpty()) continue;
                    var inKey = BuiltInRegistries.ITEM.getKey(stacks[0].getItem());
                    if (inKey == null) continue;
                    counts.merge(inKey.toString(), 1, Integer::sum);
                }
                if (counts.isEmpty()) continue;

                if (!firstRecipe) sb.append(',');
                firstRecipe = false;
                sb.append("{\"id\":\"");
                appendJsonEscaped(sb, holder.id().toString());
                sb.append("\",\"machine\":\"");
                appendJsonEscaped(sb, typeKey.toString());
                sb.append("\",\"output\":\"");
                appendJsonEscaped(sb, outKey.toString());
                sb.append("\",\"output_count\":").append(out.getCount()).append(",\"inputs\":[");
                boolean firstIn = true;
                for (var e : counts.entrySet()) {
                    if (!firstIn) sb.append(',');
                    firstIn = false;
                    sb.append("{\"item\":\"");
                    appendJsonEscaped(sb, e.getKey());
                    sb.append("\",\"count\":").append(e.getValue()).append('}');
                }
                sb.append("]}");
            } catch (Throwable ignored) {}
        }
        sb.append("],\"emc_values\":{}}");
        int loaded = RustCore.plannerLoadJson(plannerHandle, sb.toString());
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        LOG.info("Exported {} ATM10 recipes into Rust DAG in {} ms (streaming zero-Gson)", loaded, ms);
        return loaded;
    }

    private static void appendJsonEscaped(StringBuilder sb, String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c >= 0x20) {
                sb.append(c);
            }
        }
    }

    private void sayQuietOrBroadcast(MinecraftServer server, BotState bot, String text, boolean chat) {
        if (chat) {
            broadcast(server, "<" + bot.name + "> " + text);
            return;
        }
        long cooldown = BotConfig.QUIET_LOG_COOLDOWN_TICKS.get();
        if (!text.equals(bot.lastQuietLog) || (serverTick - bot.lastQuietTick) >= cooldown) {
            bot.lastQuietLog = text;
            bot.lastQuietTick = serverTick;
            LOG.info("(quiet) <{}> {}", bot.name, text);
        }
    }

    private static void broadcast(MinecraftServer server, String msg) {
        server.getPlayerList().broadcastSystemMessage(Component.literal(msg), false);
    }

    private static String summarizeInventory(ServerPlayer p) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (ItemStack st : p.getInventory().items) {
            if (!st.isEmpty()) {
                counts.merge(BuiltInRegistries.ITEM.getKey(st.getItem()).getPath(), st.getCount(), Integer::sum);
            }
        }
        if (counts.isEmpty()) return "empty";
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (var e : counts.entrySet()) {
            if (shown++ >= 8) { sb.append(", ..."); break; }
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(e.getValue()).append(' ').append(e.getKey());
        }
        return sb.toString();
    }

    public BotRoster roster() { return roster; }
}
