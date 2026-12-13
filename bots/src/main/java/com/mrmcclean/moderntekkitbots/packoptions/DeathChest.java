package com.mrmcclean.moderntekkitbots.packoptions;

import com.mrmcclean.moderntekkitbots.BotConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;

import java.util.Iterator;

/**
 * Places a Death Chest at the player's death coordinates storing every dropped item cleanly
 * (with exact item conservation: overflow items stay as normal drops if chest is full).
 * Automatically yields to ATM10's Corail Tombstone / Gravestone if installed so drops never split.
 */
public final class DeathChest {
    private DeathChest() {}

    public static void onLivingDrops(LivingDropsEvent event) {
        if (!BotConfig.DEATH_CHEST_ENABLED.get()) return;
        if (ModList.get().isLoaded("tombstone") || ModList.get().isLoaded("gravestone")) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (event.getDrops().isEmpty()) return;

        ServerLevel level = player.serverLevel();
        BlockPos pos = findSafeChestSpot(level, player.blockPosition());
        if (pos == null) return;

        level.setBlockAndUpdate(pos, Blocks.CHEST.defaultBlockState());
        if (!(level.getBlockEntity(pos) instanceof ChestBlockEntity chest)) return;

        int slot = 0;
        Iterator<ItemEntity> it = event.getDrops().iterator();
        while (it.hasNext() && slot < chest.getContainerSize()) {
            ItemEntity ie = it.next();
            ItemStack st = ie.getItem();
            if (!st.isEmpty()) {
                chest.setItem(slot++, st.copy());
                it.remove();
            }
        }
        chest.setChanged();
        player.sendSystemMessage(Component.literal("[DeathChest] Saved your items at " + pos.toShortString() + "."));
    }

    private static BlockPos findSafeChestSpot(ServerLevel level, BlockPos origin) {
        int clampedY = Math.max(level.getMinBuildHeight() + 1, Math.min(level.getMaxBuildHeight() - 2, origin.getY()));
        BlockPos base = new BlockPos(origin.getX(), clampedY, origin.getZ());
        for (int dy = 0; dy <= 3; dy++) {
            BlockPos cand = base.above(dy);
            if (level.getBlockState(cand).canBeReplaced()) return cand;
        }
        return null;
    }
}
