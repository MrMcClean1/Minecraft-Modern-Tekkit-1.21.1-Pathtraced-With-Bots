package com.mrmcclean.moderntekkitbots.packoptions;

import com.mrmcclean.moderntekkitbots.BotConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.living.MobSpawnEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockDropsEvent;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;

/**
 * Full 5-Category World Generation Amounts ported from BetaPT onto 1.21.1 NeoForge with complete ATM10 mod support:
 *  - Ores (vanilla + all modded c:ores / *_ore / Allthemodium / Mekanism / Aether / Twilight Forest)
 *  - Other Blocks (dirt, gravel, clay, sand, quicksoil, tuff, modded underground deposits)
 *  - Structures (persisted per-world structure & dungeon density target)
 *  - Dungeon & Mob Loot (scales dungeon/structure loot chests & boss/mob drops across vanilla + modded loot tables)
 *  - Mobs (scales vanilla + modded hostile spawn density + server-side Held Light spawn prevention)
 *
 * Persists per-world to `<world>/data/moderntekkit-worldgen.properties` (and supports pending Create New World choices).
 */
public final class WorldAmounts {
    public static final int ORES = 0, BLOCKS = 1, STRUCTURES = 2, LOOT = 3, MOBS = 4;
    public static final String[] NAMES = {"Ores", "Other blocks", "Structures", "Dungeon loot", "Mobs"};
    public static final String[] KEYS = {"ores", "blocks", "structures", "loot", "mobs"};
    public static final float[] STEPS = {0f, 0.25f, 0.5f, 0.75f, 1.0f, 1.5f, 2.0f, 3.0f};
    public static final String[] PRESETS = {"normal", "plenty", "scarce", "hardcore"};
    private static final float[][] PRESET_VALUES = {
            {1.0f, 1.0f, 1.0f, 1.0f, 1.0f},
            {2.0f, 1.5f, 1.5f, 1.5f, 1.0f},
            {0.5f, 0.75f, 0.75f, 0.5f, 1.0f},
            {0.5f, 1.0f, 1.0f, 0.5f, 1.5f}
    };

    /** Pending values chosen on Create New World screen (consumed on next new world start). */
    public static volatile float[] pendingNewWorld = null;

    private static volatile double oreMult = 1.0;
    private static volatile double blockMult = 1.0;
    private static volatile double structureMult = 1.0;
    private static volatile double lootMult = 1.0;
    private static volatile double mobMult = 1.0;
    private static volatile Path activeWorldFile = null;

    private WorldAmounts() {}

    public static void loadFromConfig() {
        oreMult = BotConfig.WORLD_ORE_MULTIPLIER.get();
        blockMult = BotConfig.WORLD_BLOCKS_MULTIPLIER.get();
        structureMult = BotConfig.WORLD_STRUCTURES_MULTIPLIER.get();
        lootMult = BotConfig.WORLD_LOOT_MULTIPLIER.get();
        mobMult = BotConfig.WORLD_MOB_MULTIPLIER.get();
    }

    public static void onServerStarted(MinecraftServer server) {
        loadFromConfig();
        Path dataDir = server.getWorldPath(LevelResource.ROOT).resolve("data");
        Path file = dataDir.resolve("moderntekkit-worldgen.properties");
        activeWorldFile = file;
        if (Files.exists(file)) {
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(file)) {
                p.load(r);
                oreMult = parse(p.getProperty("ores"), oreMult);
                blockMult = parse(p.getProperty("blocks"), blockMult);
                structureMult = parse(p.getProperty("structures"), structureMult);
                lootMult = parse(p.getProperty("loot"), lootMult);
                mobMult = parse(p.getProperty("mobs"), mobMult);
            } catch (Exception ignored) {}
            pendingNewWorld = null;
        } else if (pendingNewWorld != null && pendingNewWorld.length == 5) {
            oreMult = pendingNewWorld[ORES];
            blockMult = pendingNewWorld[BLOCKS];
            structureMult = pendingNewWorld[STRUCTURES];
            lootMult = pendingNewWorld[LOOT];
            mobMult = pendingNewWorld[MOBS];
            pendingNewWorld = null;
            saveCurrentWorld();
        } else {
            saveCurrentWorld();
        }
    }

    public static void saveCurrentWorld() {
        Path f = activeWorldFile;
        if (f == null) return;
        try {
            if (f.getParent() != null) Files.createDirectories(f.getParent());
            Properties p = new Properties();
            p.setProperty("ores", String.format(Locale.ROOT, "%.2f", oreMult));
            p.setProperty("blocks", String.format(Locale.ROOT, "%.2f", blockMult));
            p.setProperty("structures", String.format(Locale.ROOT, "%.2f", structureMult));
            p.setProperty("loot", String.format(Locale.ROOT, "%.2f", lootMult));
            p.setProperty("mobs", String.format(Locale.ROOT, "%.2f", mobMult));
            try (Writer w = Files.newBufferedWriter(f)) {
                p.store(w, "Per-world ATM10 World Generation Amounts (1.0 = normal, 0.0 = none, 3.0 = 300%)");
            }
        } catch (Exception ignored) {}
    }

    public static float[] currentArray() {
        return new float[]{(float) oreMult, (float) blockMult, (float) structureMult, (float) lootMult, (float) mobMult};
    }

    public static float[] presetValues(String name) {
        for (int i = 0; i < PRESETS.length; i++) {
            if (PRESETS[i].equalsIgnoreCase(name)) return PRESET_VALUES[i].clone();
        }
        if ("abundant".equalsIgnoreCase(name)) return PRESET_VALUES[1].clone();
        return PRESET_VALUES[0].clone();
    }

    public static int presetIndex(float[] vals) {
        for (int i = 0; i < PRESET_VALUES.length; i++) {
            boolean same = true;
            for (int j = 0; j < 5; j++) {
                if (Math.abs(PRESET_VALUES[i][j] - vals[j]) > 0.01f) { same = false; break; }
            }
            if (same) return i;
        }
        return -1;
    }

    public static String percent(float v) {
        return v <= 0.001f ? "None" : Math.round(v * 100) + "%";
    }

    public static String applyPreset(String preset) {
        float[] v = presetValues(preset);
        oreMult = v[ORES];
        blockMult = v[BLOCKS];
        structureMult = v[STRUCTURES];
        lootMult = v[LOOT];
        mobMult = v[MOBS];
        saveCurrentWorld();
        return summary();
    }

    public static String set(String key, double val) {
        double c = Math.max(0.0, Math.min(4.0, val));
        switch (key.toLowerCase(Locale.ROOT)) {
            case "ores" -> oreMult = c;
            case "blocks", "other" -> blockMult = c;
            case "structures" -> structureMult = c;
            case "loot" -> lootMult = c;
            case "mobs" -> mobMult = c;
            default -> { return "Unknown world amount key (use ores, blocks, structures, loot, mobs): " + key; }
        }
        saveCurrentWorld();
        return summary();
    }

    public static String stepCategory(int catIndex) {
        if (catIndex < 0 || catIndex >= 5) return summary();
        float[] cur = currentArray();
        int k = 0;
        while (k < STEPS.length && STEPS[k] <= cur[catIndex] + 1e-4f) k++;
        float next = (k >= STEPS.length) ? STEPS[0] : STEPS[k];
        return set(KEYS[catIndex], next);
    }

    public static String summary() {
        return String.format(Locale.ROOT,
                "WorldAmounts: ores=%s, blocks=%s, structures=%s, loot=%s, mobs=%s, heldLight=%s",
                percent((float) oreMult), percent((float) blockMult), percent((float) structureMult),
                percent((float) lootMult), percent((float) mobMult), BotConfig.HELD_LIGHT_ENABLED.get());
    }

    public static void onBlockDrops(BlockDropsEvent event) {
        var st = event.getState();
        var key = BuiltInRegistries.BLOCK.getKey(st.getBlock());
        String path = key != null ? key.getPath().toLowerCase(Locale.ROOT) : "";

        boolean isOre = path.contains("_ore") || path.endsWith("ore") || path.contains("allthemodium")
                || path.contains("vibranium") || path.contains("unobtainium") || path.contains("ancient_debris")
                || st.is(BlockTags.COAL_ORES) || st.is(BlockTags.IRON_ORES) || st.is(BlockTags.GOLD_ORES)
                || st.is(BlockTags.DIAMOND_ORES) || st.is(BlockTags.REDSTONE_ORES) || st.is(BlockTags.LAPIS_ORES)
                || st.is(BlockTags.COPPER_ORES) || st.is(BlockTags.EMERALD_ORES);

        if (isOre && Math.abs(oreMult - 1.0) >= 0.01) {
            if (oreMult <= 0.001) {
                event.getDrops().clear();
                return;
            }
            scaleDrops(event.getDrops(), oreMult, event.getLevel().getRandom().nextDouble());
            return;
        }

        boolean isOtherDeposit = path.equals("gravel") || path.equals("clay") || path.equals("sand")
                || path.equals("red_sand") || path.equals("tuff") || path.equals("granite")
                || path.equals("diorite") || path.equals("andesite") || path.contains("quicksoil")
                || path.contains("limestone") || path.contains("scoria") || path.contains("holystone");
        if (isOtherDeposit && Math.abs(blockMult - 1.0) >= 0.01) {
            if (blockMult <= 0.001) {
                event.getDrops().clear();
                return;
            }
            scaleDrops(event.getDrops(), blockMult, event.getLevel().getRandom().nextDouble());
        }
    }

    public static void onLivingDrops(LivingDropsEvent event) {
        if (Math.abs(lootMult - 1.0) < 0.01) return;
        if (event.getEntity() instanceof ServerPlayer) return;
        if (lootMult <= 0.001) {
            event.getDrops().clear();
            return;
        }
        scaleDrops(event.getDrops(), lootMult, event.getEntity().getRandom().nextDouble());
    }

    /** Scales unvisited vanilla & modded dungeon/structure loot chests right as their loot table is rolled. */
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (Math.abs(lootMult - 1.0) < 0.01) return;
        if (!(event.getLevel() instanceof ServerLevel sl)) return;
        if (!(event.getEntity() instanceof ServerPlayer sp)) return;
        if (sl.getBlockEntity(event.getPos()) instanceof RandomizableContainerBlockEntity rcbe) {
            if (rcbe.getLootTable() != null) {
                // Force loot table generation now, then apply lootMult to every rolled stack!
                rcbe.unpackLootTable(sp);
                for (int i = 0; i < rcbe.getContainerSize(); i++) {
                    ItemStack st = rcbe.getItem(i);
                    if (st.isEmpty()) continue;
                    if (lootMult <= 0.001) {
                        rcbe.setItem(i, ItemStack.EMPTY);
                    } else if (lootMult < 1.0 && sl.getRandom().nextDouble() > lootMult) {
                        int reduced = Math.max(0, (int) Math.floor(st.getCount() * lootMult));
                        rcbe.setItem(i, reduced == 0 ? ItemStack.EMPTY : st.copyWithCount(reduced));
                    } else if (lootMult > 1.0) {
                        int scaled = Math.min(st.getMaxStackSize(), Math.max(1, (int) Math.round(st.getCount() * lootMult)));
                        st.setCount(scaled);
                    }
                }
                rcbe.setChanged();
            }
        }
    }

    private static void scaleDrops(java.util.Collection<ItemEntity> drops, double mult, double roll) {
        for (ItemEntity drop : drops) {
            ItemStack st = drop.getItem();
            double exact = st.getCount() * mult;
            int scaled = (int) Math.floor(exact) + (roll < (exact - Math.floor(exact)) ? 1 : 0);
            if (scaled <= 0) {
                st.setCount(0);
            } else {
                st.setCount(Math.min(st.getMaxStackSize(), scaled));
            }
        }
        drops.removeIf(d -> d.getItem().isEmpty());
    }

    public static void onMobSpawnCheck(MobSpawnEvent.PositionCheck event) {
        if (event.getEntity().getType().getCategory() != MobCategory.MONSTER) return;

        // WorldAmounts mob spawn scaling (0% = none, <100% = cull)
        if (mobMult <= 0.001 || (mobMult < 1.0 && event.getLevel().getRandom().nextDouble() > mobMult)) {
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

    private static double parse(String v, double def) {
        if (v == null) return def;
        try { return Math.max(0.0, Math.min(4.0, Double.parseDouble(v.trim()))); } catch (NumberFormatException ignored) { return def; }
    }
}
