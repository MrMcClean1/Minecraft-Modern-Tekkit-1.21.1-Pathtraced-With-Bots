package com.mrmcclean.moderntekkitbots.entity;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mrmcclean.moderntekkitbots.BotConfig;
import com.mrmcclean.moderntekkitbots.ffi.RustCore;
import com.mrmcclean.moderntekkitbots.machine.MachineDoctor;
import com.mrmcclean.moderntekkitbots.think.OllamaAgent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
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

        BotState(String name, FakePlayer player) {
            this.name = name;
            this.player = player;
        }
    }

    private final Map<String, BotState> bots = new ConcurrentHashMap<>();
    private final BotRoster roster;
    private long navHandle = 0;
    private long plannerHandle = 0;
    private long memHandle = 0;
    private int loadedRecipes = 0;
    private long serverTick = 0;

    public CompanionManager(Path configDir) {
        this.roster = new BotRoster(configDir);
    }

    public void onServerStarted(MinecraftServer server) {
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
        bots.clear();
        RustCore.navDestroy(navHandle);
        RustCore.plannerDestroy(plannerHandle);
        RustCore.memDestroy(memHandle);
        navHandle = plannerHandle = memHandle = 0;
    }

    public BotState spawn(ServerLevel level, String name, BlockPos pos, String ownerName) {
        UUID uuid = UUID.nameUUIDFromBytes(("ModernTekkitBot:" + name).getBytes(StandardCharsets.UTF_8));
        FakePlayer fp = FakePlayerFactory.get(level, new GameProfile(uuid, name));
        fp.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0f, 0f);
        BotState state = new BotState(name, fp);
        bots.put(name.toLowerCase(Locale.ROOT), state);

        if (roster.get(name).isEmpty()) {
            roster.put(new BotRoster.Entry(name, "tech-engineer", ownerName, 6, "Modern Tekkit 1.21.1 companion"));
        }
        uploadNearbySections(level, pos, 2);
        remember(name, "episode", "Spawned at " + pos.toShortString() + " in " + level.dimension().location(), pos, 1.0f);
        broadcast(level.getServer(), "<" + name + "> Ready to help with Modern Tekkit.");
        return state;
    }

    public void tick(MinecraftServer server) {
        serverTick++;
        for (BotState bot : bots.values()) {
            // Advance along active Rust 3D A* path every 4 ticks
            if (serverTick % 4 == 0 && bot.pathIndex < bot.currentPath.size()) {
                BlockPos next = bot.currentPath.get(bot.pathIndex++);
                bot.player.moveTo(next.getX() + 0.5, next.getY(), next.getZ() + 0.5, bot.player.getYRot(), 0f);
            }
            // Periodic autonomous neuro-symbolic planning
            long gapTicks = 20L * BotConfig.PLAN_INTERVAL_SECONDS.get();
            if (serverTick >= bot.nextPlanTick) {
                bot.nextPlanTick = serverTick + gapTicks;
                runAutonomousPlan(server, bot, null);
            }
        }
    }

    public void handleChatOrder(ServerPlayer speaker, String message) {
        String low = message.toLowerCase(Locale.ROOT);
        for (BotState bot : bots.values()) {
            if (low.contains(bot.name.toLowerCase(Locale.ROOT))) {
                runAutonomousPlan(speaker.server, bot, message);
                return;
            }
        }
    }

    private void runAutonomousPlan(MinecraftServer server, BotState bot, String userMessage) {
        BlockPos pos = bot.player.blockPosition();
        String query = userMessage != null ? userMessage : (bot.activeGoal + " " + bot.name);
        String memories = RustCore.memQuery(memHandle, bot.name, query, 4);
        String stateCtx = "Pos=" + pos.toShortString()
                + ", Health=" + (int) bot.player.getHealth() + "/20"
                + ", Goal=" + bot.activeGoal
                + ", Inventory=" + summarizeInventory(bot.player);

        OllamaAgent.planAsync(bot.name, stateCtx, memories, userMessage).thenAccept(action -> {
            server.execute(() -> executeAction(server, bot, action));
        });
    }

    private void executeAction(MinecraftServer server, BotState bot, OllamaAgent.AgentAction action) {
        bot.activeGoal = action.tool() + (action.target().isEmpty() ? "" : ":" + action.target());
        if (action.say() != null && !action.say().isEmpty()) {
            sayQuietOrBroadcast(server, bot, action.say(), true);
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
                    broadcast(server, "<" + bot.name + "> " + diag);
                }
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

    /** Navigates via Rust `bot-nav` off-heap 3D A* with automatic dirty chunk section sync. */
    public int navigateRust(ServerLevel level, BotState bot, BlockPos goal, boolean allowDig, boolean allowBridge) {
        BlockPos start = bot.player.blockPosition();
        uploadNearbySections(level, start, 2);
        uploadNearbySections(level, goal, 1);
        int[] flat = RustCore.navFindPath(navHandle,
                start.getX(), start.getY(), start.getZ(),
                goal.getX(), goal.getY(), goal.getZ(),
                16384, allowDig, allowBridge);
        bot.currentPath.clear();
        bot.pathIndex = 0;
        for (int i = 0; i + 2 < flat.length; i += 3) {
            bot.currentPath.add(new BlockPos(flat[i], flat[i + 1], flat[i + 2]));
        }
        return bot.currentPath.size();
    }

    public String diagnoseLookedAtMachine(ServerPlayer player) {
        HitResult hit = player.pick(8.0, 0.0f, false);
        if (hit instanceof BlockHitResult bhr) {
            return MachineDoctor.inspect(player.serverLevel(), bhr.getBlockPos()).toChatLine();
        }
        return "Look directly at a modded machine within 8 blocks.";
    }

    public String solveRecipeRust(ServerPlayer holder, long emc, String targetItem, int count) {
        JsonObject inv = new JsonObject();
        for (ItemStack st : holder.getInventory().items) {
            if (!st.isEmpty()) {
                String id = BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
                int prev = inv.has(id) ? inv.get(id).getAsInt() : 0;
                inv.addProperty(id, prev + st.getCount());
            }
        }
        String norm = targetItem.contains(":") ? targetItem : "minecraft:" + targetItem.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        return RustCore.plannerSolve(plannerHandle, inv.toString(), emc, norm, count);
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
                + ", Ollama=" + BotConfig.OLLAMA_MODEL.get();
    }

    /** Packs 16x16x16 NeoForge chunk sections into 4096-byte nav bitmasks for Rust `bot-nav`. */
    public void uploadNearbySections(ServerLevel level, BlockPos center, int chunkRadius) {
        if (navHandle == 0) return;
        int ccx = center.getX() >> 4;
        int ccy = center.getY() >> 4;
        int ccz = center.getZ() >> 4;
        byte[] buf = new byte[4096];

        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                LevelChunk chunk = level.getChunk(ccx + dx, ccz + dz);
                for (int dy = -1; dy <= 1; dy++) {
                    int sy = ccy + dy;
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
                    RustCore.navUploadSection(navHandle, ccx + dx, sy, ccz + dz, buf);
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

    /** Exports all NeoForge 1.21.1 RecipeManager recipes (vanilla + modded) once into Rust `bot-planner`. */
    private int exportRecipesToRust(MinecraftServer server) {
        if (plannerHandle == 0) return 0;
        JsonObject root = new JsonObject();
        JsonArray arr = new JsonArray();
        var reg = server.registryAccess();

        for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
            try {
                ItemStack out = holder.value().getResultItem(reg);
                if (out.isEmpty()) continue;
                JsonObject r = new JsonObject();
                r.addProperty("id", holder.id().toString());
                r.addProperty("machine", BuiltInRegistries.RECIPE_TYPE.getKey(holder.value().getType()).toString());
                r.addProperty("output", BuiltInRegistries.ITEM.getKey(out.getItem()).toString());
                r.addProperty("output_count", out.getCount());

                Map<String, Integer> counts = new LinkedHashMap<>();
                for (Ingredient ing : holder.value().getIngredients()) {
                    ItemStack[] stacks = ing.getItems();
                    if (stacks.length == 0 || stacks[0].isEmpty()) continue;
                    String iid = BuiltInRegistries.ITEM.getKey(stacks[0].getItem()).toString();
                    counts.merge(iid, 1, Integer::sum);
                }
                if (counts.isEmpty()) continue;
                JsonArray inputs = new JsonArray();
                for (var e : counts.entrySet()) {
                    JsonObject io = new JsonObject();
                    io.addProperty("item", e.getKey());
                    io.addProperty("count", e.getValue());
                    inputs.add(io);
                }
                r.add("inputs", inputs);
                arr.add(r);
            } catch (Throwable ignored) {}
        }
        root.add("recipes", arr);
        root.add("emc_values", new JsonObject());
        return RustCore.plannerLoadJson(plannerHandle, root.toString());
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
