package com.mrmcclean.moderntekkitbots.packoptions;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Chapter 6 (Modern Tekkit 1.21.1) Endgame Goals + Through the Ages (`chapters.properties`) bridge.
 * Tracks 20 curated progression milestones across Create 6, Mekanism, AE2, ProjectE, Powah,
 * Industrial Foregoing, Modern Industrialization, Ars Nouveau, Twilight Forest, and The Aether.
 */
public final class PackGoals {
    public record Goal(String id, String stage, String title, String matchSubstring) {}

    public static final List<Goal> ALL = List.of(
            new Goal("backpack", "Early", "Sophisticated Backpacks: Backpack", "sophisticatedbackpacks:"),
            new Goal("create_wheel", "Early", "Create 6: Spin up a Water Wheel", "create:water_wheel"),
            new Goal("create_press", "Early", "Create 6: Mechanical Press", "create:mechanical_press"),
            new Goal("mek_infuser", "Early", "Mekanism: Metallurgic Infuser", "mekanism:metallurgic_infuser"),
            new Goal("mystical_seed", "Early", "Mystical Agriculture: Inferium Essence", "mysticalagriculture:inferium_essence"),
            new Goal("mek_enrich", "Mid", "Mekanism: Enrichment Chamber (Ore Doubling)", "mekanism:enrichment_chamber"),
            new Goal("powah_thermo", "Mid", "Powah!: Passive Thermo Generator", "powah:thermo_generator"),
            new Goal("if_extractor", "Mid", "Industrial Foregoing: Fluid Extractor (Latex)", "industrialforegoing:fluid_extractor"),
            new Goal("mi_bronze", "Mid", "Modern Industrialization: Bronze Steam Machine", "modern_industrialization:bronze_"),
            new Goal("ae2_inscriber", "Mid", "Applied Energistics 2: Inscriber", "ae2:inscriber"),
            new Goal("ae2_drive", "Mid", "Applied Energistics 2: ME Drive", "ae2:drive"),
            new Goal("ae2_terminal", "Mid", "Applied Energistics 2: Crafting Terminal", "ae2:crafting_terminal"),
            new Goal("bees_hive", "Mid", "Productive Bees: Advanced Beehive", "productivebees:advanced_"),
            new Goal("ars_book", "Mid", "Ars Nouveau: Spell Book", "ars_nouveau:novice_spell_book"),
            new Goal("irons_book", "Mid", "Iron's Spells: Spellbook", "irons_spellbooks:"),
            new Goal("hephaestus", "Mid", "Forbidden & Arcanus: Hephaestus Forge", "forbidden_arcanus:hephaestus_forge"),
            new Goal("atm_allthemodium", "Late", "Allthemodium: Smelt an Allthemodium Ingot", "allthemodium:allthemodium_ingot"),
            new Goal("atm_vibranium", "Late", "Allthemodium: Smelt a Vibranium Ingot", "allthemodium:vibranium_ingot"),
            new Goal("atm_unobtainium", "Late", "Allthemodium: Smelt an Unobtainium Ingot", "allthemodium:unobtainium_ingot"),
            new Goal("mek_miner", "Late", "Mekanism: Digital Miner", "mekanism:digital_miner"),
            new Goal("create_steam", "Late", "Create 6: Steam Engine", "create:steam_engine"),
            new Goal("twilight_trophy", "Late", "Twilight Forest: Defeat a Boss (Trophy)", "twilightforest:"),
            new Goal("aether_boss", "Late", "The Aether: Dungeon Key / Boss Loot", "aether:"),
            new Goal("atm_star", "Endgame", "All the Mods 10: Craft the ATM Star", "allthetweaks:atm_star"),
            new Goal("museum_visit", "Endgame", "History Museum: Stamp the 6-Era Museum (/museum build)", "museum:ch6")
    );

    private static final Map<String, Set<String>> DONE_BY_PLAYER = new HashMap<>();
    private static Path progressFile;
    private static Path ttaChaptersFile;

    private PackGoals() {}

    public static void init(Path configDir) {
        progressFile = configDir.resolve("moderntekkit-goals.properties");
        // Connect to shared Through the Ages folder in %USERPROFILE%\.minecraft-through-the-ages
        Path home = Path.of(System.getProperty("user.home", "."));
        ttaChaptersFile = home.resolve(".minecraft-through-the-ages").resolve("chapters.properties");
        load();
    }

    public static synchronized void markDone(ServerPlayer player, String goalId) {
        Set<String> set = DONE_BY_PLAYER.computeIfAbsent(player.getName().getString(), k -> new LinkedHashSet<>());
        if (set.add(goalId)) {
            ALL.stream().filter(g -> g.id().equals(goalId)).findFirst().ifPresent(g ->
                    player.sendSystemMessage(Component.literal("[ModernTekkit Goal] Completed (" + g.stage() + "): "
                            + g.title() + " (" + set.size() + "/" + ALL.size() + ")")));
            save();
            syncThroughTheAges(set.size());
        }
    }

    public static synchronized void checkInventory(ServerPlayer player) {
        Set<String> set = DONE_BY_PLAYER.computeIfAbsent(player.getName().getString(), k -> new LinkedHashSet<>());
        boolean changed = false;
        for (ItemStack st : player.getInventory().items) {
            if (st.isEmpty()) continue;
            String id = BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
            for (Goal g : ALL) {
                if (!set.contains(g.id()) && id.contains(g.matchSubstring())) {
                    set.add(g.id());
                    changed = true;
                    player.sendSystemMessage(Component.literal("[ModernTekkit Goal] Completed (" + g.stage() + "): "
                            + g.title() + " (" + set.size() + "/" + ALL.size() + ")"));
                }
            }
        }
        if (changed) {
            save();
            syncThroughTheAges(set.size());
        }
    }

    public static synchronized String summary(ServerPlayer player) {
        Set<String> done = DONE_BY_PLAYER.getOrDefault(player.getName().getString(), Collections.emptySet());
        Goal next = ALL.stream().filter(g -> !done.contains(g.id())).findFirst().orElse(null);
        return "Chapter 6 Goals: " + done.size() + "/" + ALL.size()
                + (next != null ? " | Next (" + next.stage() + "): " + next.title() : " | ALL CHAPTER 6 GOALS COMPLETE!");
    }

    private static void syncThroughTheAges(int completedCount) {
        if (ttaChaptersFile == null || !Files.isDirectory(ttaChaptersFile.getParent())) return;
        Properties p = new Properties();
        if (Files.isRegularFile(ttaChaptersFile)) {
            try (InputStream in = Files.newInputStream(ttaChaptersFile)) { p.load(in); } catch (IOException ignored) {}
        }
        int prev = 0;
        try { prev = Integer.parseInt(p.getProperty("moderntekkit.goals", "0").trim()); } catch (Exception ignored) {}
        int best = Math.max(prev, completedCount);
        p.setProperty("moderntekkit.goals", Integer.toString(best));
        p.setProperty("moderntekkit.total", Integer.toString(ALL.size()));
        if (best >= 10) {
            p.setProperty("moderntekkit.done", Integer.toString(best));
        }
        try (OutputStream out = Files.newOutputStream(ttaChaptersFile)) {
            p.store(out, "Through the Ages (Chapters 1-6)");
        } catch (IOException ignored) {}
    }

    private static void load() {
        if (progressFile == null || !Files.isRegularFile(progressFile)) return;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(progressFile)) { p.load(in); } catch (IOException ignored) { return; }
        for (String name : p.stringPropertyNames()) {
            Set<String> set = new LinkedHashSet<>();
            for (String g : p.getProperty(name).split(",")) {
                if (!g.trim().isEmpty()) set.add(g.trim());
            }
            DONE_BY_PLAYER.put(name, set);
        }
    }

    private static void save() {
        if (progressFile == null) return;
        Properties p = new Properties();
        for (var e : DONE_BY_PLAYER.entrySet()) {
            p.setProperty(e.getKey(), String.join(",", e.getValue()));
        }
        try {
            Files.createDirectories(progressFile.getParent());
            try (OutputStream out = Files.newOutputStream(progressFile)) {
                p.store(out, "Modern Tekkit PT Chapter 6 Goals");
            }
        } catch (IOException ignored) {}
    }
}
