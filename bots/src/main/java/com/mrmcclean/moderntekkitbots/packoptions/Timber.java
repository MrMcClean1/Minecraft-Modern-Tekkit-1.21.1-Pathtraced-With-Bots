package com.mrmcclean.moderntekkitbots.packoptions;

import com.mrmcclean.moderntekkitbots.BotConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.level.BlockEvent;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Whole-tree felling (Timber) for vanilla + modded trees (`BlockTags.LOGS`) with per-player
 * modes (`always`, `sneak`, `off`), axe requirement toggle, and bounded 256-log BFS.
 */
public final class Timber {
    private static final Map<UUID, String> PLAYER_MODE = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> FELLING = ThreadLocal.withInitial(() -> false);

    private Timber() {}

    public static void setPlayerMode(UUID id, String mode) {
        PLAYER_MODE.put(id, mode.toLowerCase(Locale.ROOT));
    }

    public static String getPlayerMode(UUID id) {
        return PLAYER_MODE.getOrDefault(id, BotConfig.TIMBER_DEFAULT_MODE.get().toLowerCase(Locale.ROOT));
    }

    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (FELLING.get() || !BotConfig.TIMBER_ENABLED.get()) return;
        if (!(event.getPlayer() instanceof ServerPlayer player)) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (player.isCreative()) return;

        BlockState state = event.getState();
        if (!state.is(BlockTags.LOGS)) return;

        String mode = getPlayerMode(player.getUUID());
        if ("off".equals(mode)) return;
        if ("sneak".equals(mode) && !player.isCrouching()) return;

        ItemStack held = player.getMainHandItem();
        if (BotConfig.TIMBER_NEEDS_AXE.get() && !held.is(ItemTags.AXES)) return;

        BlockPos origin = event.getPos();
        List<BlockPos> logs = collectTreeLogs(level, origin, 256);
        if (logs.size() <= 1) return;

        FELLING.set(true);
        try {
            for (BlockPos p : logs) {
                if (p.equals(origin)) continue;
                level.destroyBlock(p, true, player);
                if (!held.isEmpty() && held.isDamageableItem()) {
                    held.hurtAndBreak(1, player, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
                    if (held.isEmpty()) break;
                }
            }
        } finally {
            FELLING.set(false);
        }
    }

    private static List<BlockPos> collectTreeLogs(ServerLevel level, BlockPos origin, int limit) {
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
                        if (visited.add(next) && level.getBlockState(next).is(BlockTags.LOGS)) {
                            q.add(next);
                        }
                    }
                }
            }
        }
        return found;
    }
}
