package com.mrmcclean.moderntekkitbots.packoptions;

import com.mrmcclean.moderntekkitbots.BotConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.event.entity.living.MobSpawnEvent;
import net.neoforged.neoforge.event.level.BlockDropsEvent;

import java.util.Locale;

/**
 * World Amounts (ores/mobs/loot multipliers + presets) and Server-Side Held Light (prevents hostile spawns
 * around players carrying torches, glowstone, lanterns, lava buckets, or any modded emissive block).
 */
public final class WorldAmounts {
    private static volatile double oreMult = 1.0;
    private static volatile double mobMult = 1.0;
    private static volatile double lootMult = 1.0;

    private WorldAmounts() {}

    public static void loadFromConfig() {
        oreMult = BotConfig.WORLD_ORE_MULTIPLIER.get();
        mobMult = BotConfig.WORLD_MOB_MULTIPLIER.get();
        lootMult = BotConfig.WORLD_LOOT_MULTIPLIER.get();
    }

    public static String applyPreset(String preset) {
        switch (preset.toLowerCase(Locale.ROOT)) {
            case "abundant" -> { oreMult = 2.0; mobMult = 1.0; lootMult = 1.5; }
            case "scarce" -> { oreMult = 0.5; mobMult = 1.25; lootMult = 0.75; }
            case "hardcore" -> { oreMult = 0.75; mobMult = 1.75; lootMult = 0.75; }
            default -> { oreMult = 1.0; mobMult = 1.0; lootMult = 1.0; }
        }
        return summary();
    }

    public static String set(String key, double val) {
        double c = Math.max(0.0, Math.min(4.0, val));
        switch (key.toLowerCase(Locale.ROOT)) {
            case "ores" -> oreMult = c;
            case "mobs" -> mobMult = c;
            case "loot" -> lootMult = c;
            default -> { return "Unknown world amount key (use ores, mobs, loot): " + key; }
        }
        return summary();
    }

    public static String summary() {
        return String.format(Locale.ROOT, "WorldAmounts: ores=%.2fx, mobs=%.2fx, loot=%.2fx, heldLight=%s",
                oreMult, mobMult, lootMult, BotConfig.HELD_LIGHT_ENABLED.get());
    }

    public static void onBlockDrops(BlockDropsEvent event) {
        if (Math.abs(oreMult - 1.0) < 0.01) return;
        String path = event.getState().getBlock().getDescriptionId().toLowerCase(Locale.ROOT);
        boolean isOre = path.contains("ore") || event.getState().is(BlockTags.COAL_ORES)
                || event.getState().is(BlockTags.IRON_ORES) || event.getState().is(BlockTags.DIAMOND_ORES);
        if (!isOre) return;

        for (ItemEntity drop : event.getDrops()) {
            ItemStack st = drop.getItem();
            int scaled = Math.max(1, (int) Math.round(st.getCount() * oreMult));
            st.setCount(Math.min(st.getMaxStackSize(), scaled));
        }
    }

    public static void onMobSpawnCheck(MobSpawnEvent.PositionCheck event) {
        if (event.getEntity().getType().getCategory() != MobCategory.MONSTER) return;

        // WorldAmounts mob spawn scaling
        if (mobMult < 1.0 && event.getLevel().getRandom().nextDouble() > mobMult) {
            event.setResult(MobSpawnEvent.PositionCheck.Result.FAIL);
            return;
        }

        // Server-side Held Light: prevent hostile spawns within 12 blocks of a player holding a light source
        if (BotConfig.HELD_LIGHT_ENABLED.get() && event.getLevel() instanceof ServerLevel sl) {
            BlockPos sp = event.getEntity().blockPosition();
            for (ServerPlayer p : sl.players()) {
                if (p.blockPosition().distSqr(sp) <= 144.0 && heldLightLevel(p) >= 8) {
                    event.setResult(MobSpawnEvent.PositionCheck.Result.FAIL);
                    return;
                }
            }
        }
    }

    public static int heldLightLevel(ServerPlayer p) {
        return Math.max(itemLight(p.getMainHandItem()), itemLight(p.getOffhandItem()));
    }

    public static int itemLight(ItemStack st) {
        if (st.isEmpty()) return 0;
        if (st.is(Items.LAVA_BUCKET)) return 15;
        if (st.getItem() instanceof BlockItem bi) {
            return bi.getBlock().defaultBlockState().getLightEmission();
        }
        return 0;
    }
}
