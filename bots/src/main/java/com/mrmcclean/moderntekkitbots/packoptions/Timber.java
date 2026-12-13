package com.mrmcclean.moderntekkitbots.packoptions;

import com.mrmcclean.moderntekkitbots.BotConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.level.BlockEvent;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Whole-tree felling (Timber) for vanilla + ATM10 modded trees with configurable safety & modded options:
 *  - Enabled by default (`always` mode; hold Shift in `always` mode to chop 1 single log)
 *  - Per-player modes: `always`, `sneak`, `off`
 *  - Modded trees (Regions Unexplored, Twilight Forest, Aether, Eternal Starlight, Ars Archwood,
 *    Integrated Dynamics Menril, Forbidden & Arcanus Edelwood, Productive Trees, Mangrove, Nether stems)
 *  - Giant / extra-large trees (2x2+ trunks or >64 logs): skipped by default so massive Twilight Forest /
 *    Regions Unexplored / 2x2 mega-trees stay manual unless opted in via `/timber giant true` or Pack Options
 *  - Giant mushrooms, House-guard leaf check, & Natural leaf clearing
 */
public final class Timber {
    private static final int NORMAL_TREE_MAX_LOGS = 64;
    private static final int WILLOW_TREE_MAX_LOGS = 160;
    private static final int GIANT_TREE_MAX_LOGS = 384;

    private static final Map<UUID, String> PLAYER_MODE = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> FELLING = ThreadLocal.withInitial(() -> false);

    private static volatile boolean enabled = true;
    private static volatile boolean moddedTrees = true;
    private static volatile boolean giantTrees = false;
    private static volatile boolean giantMushrooms = true;
    private static volatile boolean requireLeaves = true;
    private static volatile boolean clearLeaves = true;

    private Timber() {}

    public static void loadFromConfig() {
        enabled = BotConfig.TIMBER_ENABLED.get();
        moddedTrees = BotConfig.TIMBER_MODDED_TREES.get();
        giantTrees = BotConfig.TIMBER_GIANT_TREES.get();
        giantMushrooms = BotConfig.TIMBER_GIANT_MUSHROOMS.get();
        requireLeaves = BotConfig.TIMBER_REQUIRE_LEAVES.get();
        clearLeaves = BotConfig.TIMBER_CLEAR_LEAVES.get();
    }

    public static boolean isEnabled() { return enabled; }
    public static void setEnabled(boolean v) { enabled = v; }
    public static boolean isModdedTrees() { return moddedTrees; }
    public static void setModdedTrees(boolean v) { moddedTrees = v; }
    public static boolean isGiantTrees() { return giantTrees; }
    public static void setGiantTrees(boolean v) { giantTrees = v; }
    public static boolean isGiantMushrooms() { return giantMushrooms; }
    public static void setGiantMushrooms(boolean v) { giantMushrooms = v; }
    public static boolean isRequireLeaves() { return requireLeaves; }
    public static void setRequireLeaves(boolean v) { requireLeaves = v; }
    public static boolean isClearLeaves() { return clearLeaves; }
    public static void setClearLeaves(boolean v) { clearLeaves = v; }

    public static void setPlayerMode(UUID id, String mode) {
        String norm = mode.toLowerCase(Locale.ROOT).trim();
        if ("on".equals(norm)) norm = "always";
        if (!"always".equals(norm) && !"sneak".equals(norm) && !"off".equals(norm)) norm = "always";
        PLAYER_MODE.put(id, norm);
    }

    public static String getPlayerMode(UUID id) {
        return PLAYER_MODE.getOrDefault(id, BotConfig.TIMBER_DEFAULT_MODE.get().toLowerCase(Locale.ROOT));
    }

    public static String statusSummary(UUID playerId) {
        return "[Timber] enabled=" + enabled
                + ", mode=" + getPlayerMode(playerId)
                + ", moddedTrees=" + moddedTrees
                + ", giantTrees=" + giantTrees + (giantTrees ? " (max " + GIANT_TREE_MAX_LOGS + ")" : " (skipping 2x2+ & >" + NORMAL_TREE_MAX_LOGS + "-log trees)")
                + ", mushrooms=" + giantMushrooms
                + ", clearLeaves=" + clearLeaves
                + ", houseGuard=" + requireLeaves;
    }

    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (FELLING.get() || !enabled) return;
        if (!(event.getPlayer() instanceof ServerPlayer player)) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (player.isCreative()) return;

        BlockState state = event.getState();
        boolean isMushroom = isGiantMushroomBlock(state);
        if (!isTreeTrunk(state) && !(giantMushrooms && isMushroom)) return;

        String mode = getPlayerMode(player.getUUID());
        if ("off".equals(mode)) return;
        if ("sneak".equals(mode) && !player.isCrouching()) return;
        // In 'always' mode, holding sneak temporarily bypasses Timber so you can trim 1 log safely
        if ("always".equals(mode) && player.isCrouching()) return;

        ItemStack held = player.getMainHandItem();
        if (BotConfig.TIMBER_NEEDS_AXE.get() && !held.is(ItemTags.AXES)) return;

        BlockPos origin = event.getPos();
        boolean isWillow = !isMushroom && isWillowTree(state);
        // Skip extra-large / giant trees completely by default (never half-chop a mega-tree!);
        // Willow trees (Oh The Biomes We've Gone / Regions Unexplored) are treated as normal Timber trees, NOT giant trees!
        if (!isMushroom && !isWillow && !giantTrees && (isAlwaysExtraLargeTrunk(state) || isWideTrunk(level, origin))) {
            return;
        }
        int nonGiantCap = isWillow ? WILLOW_TREE_MAX_LOGS : NORMAL_TREE_MAX_LOGS;
        int searchLimit = giantTrees ? GIANT_TREE_MAX_LOGS : (nonGiantCap + 1);
        List<BlockPos> logs = collectTreeTrunks(level, origin, searchLimit, isMushroom);
        if (logs.size() <= 1) return;
        if (!isMushroom && !giantTrees && logs.size() > nonGiantCap) {
            return;
        }

        // House-safety guard: require at least 2 natural leaves/caps connected to the upper trunk
        if (requireLeaves && !isMushroom && !hasAttachedNaturalLeaves(level, logs)) {
            return;
        }

        FELLING.set(true);
        try {
            for (BlockPos p : logs) {
                if (p.equals(origin)) continue;
                level.destroyBlock(p, true, player);
                if (!held.isEmpty() && held.isDamageableItem()) {
                    held.hurtAndBreak(1, player, EquipmentSlot.MAINHAND);
                    if (held.isEmpty()) break;
                }
            }
            if (clearLeaves && !isMushroom) {
                int leafLimit = giantTrees ? 256 : (isWillow ? 220 : 96);
                clearConnectedNaturalLeaves(level, logs, player, leafLimit, isWillow ? 9 : 6);
            }
        } finally {
            FELLING.set(false);
        }
    }

    public static boolean isTreeTrunk(BlockState state) {
        if (state.isAir()) return false;
        var key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (key == null) return false;
        String ns = key.getNamespace();
        String path = key.getPath().toLowerCase(Locale.ROOT);

        // Never fell crafted wood blocks, stripped builds, beams, or machine casings
        if (path.contains("plank") || path.contains("stripped") || path.contains("beam")
                || path.contains("pillar") || path.contains("casing") || path.contains("slab")
                || path.contains("stair") || path.contains("fence") || path.contains("door")) {
            return false;
        }

        boolean isVanilla = "minecraft".equals(ns);
        if (!isVanilla && !moddedTrees) {
            return false;
        }
        if (state.is(BlockTags.LOGS)) {
            return true;
        }
        if (moddedTrees) {
            return path.endsWith("_log") || path.endsWith("_stem") || path.equals("mangrove_roots")
                    || path.contains("willow_log") || path.contains("willow_wood")
                    || path.contains("menril_log") || path.contains("archwood_log")
                    || path.contains("edelwood_log") || path.contains("rubber_wood")
                    || path.contains("rubber_log") || path.contains("skyroot_log")
                    || path.contains("golden_oak_log");
        }
        return false;
    }

    public static boolean isWillowTree(BlockState state) {
        if (state == null || state.isAir()) return false;
        var key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (key == null) return false;
        String path = key.getPath().toLowerCase(Locale.ROOT);
        return path.contains("willow") && isTreeTrunk(state);
    }

    private static boolean isAlwaysExtraLargeTrunk(BlockState state) {
        var key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (key == null) return false;
        String path = key.getPath().toLowerCase(Locale.ROOT);
        return path.contains("giant_log") || path.contains("huge_stalk") || path.contains("mega_log");
    }

    private static boolean isWideTrunk(ServerLevel level, BlockPos origin) {
        for (int dy = 0; dy <= 1; dy++) {
            for (int dx = -1; dx <= 0; dx++) {
                for (int dz = -1; dz <= 0; dz++) {
                    if (isTreeTrunk(level.getBlockState(origin.offset(dx, dy, dz)))
                            && isTreeTrunk(level.getBlockState(origin.offset(dx + 1, dy, dz)))
                            && isTreeTrunk(level.getBlockState(origin.offset(dx, dy, dz + 1)))
                            && isTreeTrunk(level.getBlockState(origin.offset(dx + 1, dy, dz + 1)))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isGiantMushroomBlock(BlockState state) {
        if (state.isAir()) return false;
        var key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (key == null) return false;
        String path = key.getPath().toLowerCase(Locale.ROOT);
        return path.equals("mushroom_stem") || path.endsWith("_mushroom_block") || path.contains("glowshroom_stem");
    }

    private static boolean isNaturalLeaf(BlockState state) {
        if (state.isAir()) return false;
        if (state.getBlock() instanceof LeavesBlock && state.hasProperty(LeavesBlock.PERSISTENT)
                && Boolean.TRUE.equals(state.getValue(LeavesBlock.PERSISTENT))) {
            return false; // never break player-placed decorative leaves!
        }
        if (state.is(BlockTags.LEAVES) || state.is(BlockTags.WART_BLOCKS)) return true;
        var key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (key == null) return false;
        String path = key.getPath().toLowerCase(Locale.ROOT);
        return path.endsWith("_leaves") || path.endsWith("_foliage") || path.equals("shroomlight")
                || path.contains("willow_vine") || path.contains("willow_leaves")
                || path.contains("menril_leaves") || path.contains("archwood_leaves");
    }

    private static boolean hasAttachedNaturalLeaves(ServerLevel level, List<BlockPos> logs) {
        int leafHits = 0;
        Set<BlockPos> checked = new HashSet<>();
        int startIdx = Math.max(0, logs.size() / 3);
        for (int i = startIdx; i < logs.size(); i++) {
            BlockPos logPos = logs.get(i);
            for (int dy = 0; dy <= 2; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        BlockPos n = logPos.offset(dx, dy, dz);
                        if (checked.add(n) && isNaturalLeaf(level.getBlockState(n))) {
                            if (++leafHits >= 2) return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static List<BlockPos> collectTreeTrunks(ServerLevel level, BlockPos origin, int limit, boolean mushroom) {
        List<BlockPos> found = new ArrayList<>();
        Set<BlockPos> visited = new HashSet<>();
        ArrayDeque<BlockPos> q = new ArrayDeque<>();
        visited.add(origin);
        q.add(origin);

        while (!q.isEmpty() && found.size() < limit) {
            BlockPos cur = q.poll();
            found.add(cur);
            for (int dy = 0; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        BlockPos next = cur.offset(dx, dy, dz);
                        if (visited.add(next)) {
                            BlockState st = level.getBlockState(next);
                            if (mushroom ? isGiantMushroomBlock(st) : isTreeTrunk(st)) {
                                q.add(next);
                            }
                        }
                    }
                }
            }
        }
        return found;
    }

    private static void clearConnectedNaturalLeaves(ServerLevel level, List<BlockPos> logs, ServerPlayer player, int maxLeaves, int maxHoriz) {
        Set<BlockPos> visited = new HashSet<>();
        ArrayDeque<BlockPos> q = new ArrayDeque<>();
        // Seed BFS from natural leaves directly adjacent to the felled trunk
        for (BlockPos log : logs) {
            for (int dy = 0; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        BlockPos n = log.offset(dx, dy, dz);
                        if (visited.add(n) && isNaturalLeaf(level.getBlockState(n))) {
                            q.add(n);
                        }
                    }
                }
            }
        }
        int cleared = 0;
        BlockPos origin = logs.get(0);
        while (!q.isEmpty() && cleared < maxLeaves) {
            BlockPos cur = q.poll();
            if (Math.abs(cur.getX() - origin.getX()) > maxHoriz || Math.abs(cur.getZ() - origin.getZ()) > maxHoriz) continue;
            BlockState st = level.getBlockState(cur);
            if (!isNaturalLeaf(st)) continue;
            level.destroyBlock(cur, true, player);
            cleared++;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        BlockPos next = cur.offset(dx, dy, dz);
                        if (visited.add(next) && isNaturalLeaf(level.getBlockState(next))) {
                            q.add(next);
                        }
                    }
                }
            }
        }
    }
}
