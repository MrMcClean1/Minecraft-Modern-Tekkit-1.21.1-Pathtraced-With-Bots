package com.mrmcclean.moderntekkitbots.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModInfo;

import java.util.*;

/**
 * Interactive ATM10 v8.8 Mod Encyclopedia & Live FTB Quests Progress Tracker.
 * - Tab 0 (Quest Progress): Live per-chapter FTB Quests completion bars + 1-click jump into FTB Quests.
 * - Tab 1 (Mod Guides): 16 curated walkthrough guides for every major ATM10 8.8 pillar, auto-linked to FTB Quests.
 * - Tab 2 (All Mods): Searchable runtime catalog of ALL ~480 installed mods (ModList.get()) with versions, JEI @modid,
 *   descriptions, linked quest progress, and 1-click "Ask Ada" bot help.
 * - Tab 3 (Controls & Commands): Complete keybind and command reference.
 * Uses pure soft reflection for FTB Quests (zero hard dependency, safe on title screen and dedicated servers).
 */
public final class DigitalGuideScreen extends Screen {
    private static final String[] TAB_NAMES = {
            "Quest Progress",
            "Mod Guides",
            "All Mods",
            "Controls"
    };

    private record ChapterProgress(long id, String title, int completed, int total, int percent, boolean unclaimed) {}

    private record ModGuide(String title, String category, String[] questKeywords, String askTopic, String[] body) {}

    private record InstalledMod(String modId, String displayName, String version, String description) {}

    private record ListRow(String label, String sublabel, int percent, int accentColor, Object payload) {}

    private static final List<ModGuide> CURATED_GUIDES = List.of(
            new ModGuide(
                    "Getting Started (ATM10 v8.8)",
                    "Basics",
                    new String[]{"getting started", "chapter 1", "tips"},
                    "How should I start out in ATM10?",
                    new String[]{
                            "Welcome to All the Mods 10 v8.8 Path-Traced + AI Bots (MC 1.21.1 / NeoForge 21.1.268).",
                            "",
                            "First 10 Minutes:",
                            "  1. Chop a tree (Timber is ON for normal & modded trees; hold Shift to chop 1 log).",
                            "  2. Beta No-Hunger is ON by default (food heals hearts directly) with sprinting ON.",
                            "  3. Press [J] for JourneyMap, [F6] for Vulkan Path Tracing, and [;] for Pack Options.",
                            "  4. Craft a Sophisticated Backpack early and press your JEI search (@modname) to browse items.",
                            "  5. Follow FTB Quests (100% optional!) or ask Ada/Steve/Brock for help in chat or voice."
                    }
            ),
            new ModGuide(
                    "Path Tracing & Visuals",
                    "Graphics",
                    new String[]{"tips", "getting started"},
                    "Explain Path Tracing settings and texture packs",
                    new String[]{
                            "Real-Time Vulkan Hardware Ray Tracing + NVIDIA SER (moderntekkitpt):",
                            "  - [F6] toggles live Vulkan Path Tracing on/off anytime.",
                            "  - Open Options -> Video Settings -> Path Tracer Options for Render Scale, Bounces,",
                            "    Reflections, Denoiser, Trace Distance, Distant Horizons Blend, and Effects.",
                            "  - Supports Default 1.21.1, Alpha 1.1.2_01, Beta 1.6.6, and custom resource packs",
                            "    with automatic atlas, water sprite, biome colormap, and entity skin reload.",
                            "  - Distant Horizons 3.4.1 renders seamless distant LOD horizons past the RT radius."
                    }
            ),
            new ModGuide(
                    "AI Bots, Pure-AI & Spectate",
                    "Companions",
                    new String[]{"getting started"},
                    "Ada status and what can you help me with?",
                    new String[]{
                            "Autonomous Rust FFM + Ollama Companion Bots (Ada, Steve, Brock):",
                            "  - Silent by default unless spoken to (say 'Ada follow me', 'Steve mine iron', etc.).",
                            "  - Voice orders: hold Push-to-Talk in Simple Voice Chat ([V], UDP 25566).",
                            "  - Rust Planner: /bot plan <item> [count] solves ATM10's 85,500+ recipes in <1 ms.",
                            "  - Machine Doctor: look at any machine and run /bot doctor, /bot feed, or /bot collect.",
                            "  - Pure-AI & Overnight Learning: toggle in Pack Options [;] or /bot pureai / /bot overnight.",
                            "  - Admin Spectate (OP): /bot spectate [name|next], /bot return, /bot tp <name>, or",
                            "    use [Spectate Bot] / [Stop Spectate] inside Pack Options [;]."
                    }
            ),
            new ModGuide(
                    "Applied Energistics 2 (AE2)",
                    "Storage & Tech",
                    new String[]{"applied energistics", "ae2", "storage"},
                    "How do I set up an AE2 ME storage and autocrafting system?",
                    new String[]{
                            "Digital Storage, Autocrafting & Wireless Networks (AE2 + ExtendedAE + AppliedFlux):",
                            "  1. Find a Sky Stone Meteorite (craft a Meteorite Compass) to collect all 4 Inscriber Presses.",
                            "  2. Build an Energy Acceptor + Charger + Inscriber to press Silicon, Logic, Calc & Engineering chips.",
                            "  3. Build an ME Controller (32 channels per face on Dense Cable; 8 per normal cable),",
                            "     ME Drive with 1k-256k Item Cells, and a Crafting Terminal.",
                            "  4. Autocrafting: Crafting CPU multiblock + Pattern Provider next to Molecular Assemblers",
                            "     or ExtendedAE Extended Pattern Providers & Crystal Assemblers.",
                            "  5. AppliedFlux adds FE Induction Cards/Cells to store Forge Energy right inside your ME system."
                    }
            ),
            new ModGuide(
                    "Mekanism & SPS Antimatter",
                    "Tech",
                    new String[]{"mekanism"},
                    "Walk me through Mekanism ore processing and Fission Reactor",
                    new String[]{
                            "Core Tech Pillar (Mekanism + Generators + Tools):",
                            "  1. Start with a Metallurgic Infuser (coal + iron -> Enriched Iron -> Steel; redstone -> Infused Alloy).",
                            "  2. Upgrade machines with Speed, Energy, and Tier Installers (Basic -> Advanced -> Elite -> Ultimate).",
                            "  3. Early power: Wind Generators -> Gas-Burning Generator (Ethylene from Bio Fuel).",
                            "  4. Mid/Late power: Fission Reactor (burns Fissile Fuel -> Steam -> Industrial Turbine -> Polonium).",
                            "     ALWAYS keep cooling water maxed and build a redstone scram circuit!",
                            "  5. Endgame: Supercritical Phase Shifter (SPS) converts Polonium into Antimatter Pellets",
                            "     for QIO drives, Mekasuit upgrades, and the ATM Star."
                    }
            ),
            new ModGuide(
                    "Create 6 & Kinetic Tech",
                    "Tech",
                    new String[]{"create"},
                    "How do I get started with Create rotational power and automation?",
                    new String[]{
                            "Rotational Engineering & Contraptions (Create + Copycats+ + Enchantment Industry):",
                            "  1. Craft Andesite Alloy (Andesite + Iron/Zinc Nuggets) and Water Wheels for Stress Units (SU).",
                            "  2. Gear Ratios: Large Cog -> Small Cog doubles RPM. Build Mechanical Press, Mixer, & Encased Fan.",
                            "  3. Brass Age: Blaze Burner + Mechanical Mixer -> Brass Ingots -> Deployers, Mechanical Crafters,",
                            "     and Stock Logistics / Package Frogports.",
                            "  4. Trains & Elevators: Build inter-dimensional railways with Train Stations & Schedules.",
                            "  5. Hold [W] on any Create item in JEI or inventory to open interactive Ponder tutorials!"
                    }
            ),
            new ModGuide(
                    "Powah! & Flux Networks",
                    "Power",
                    new String[]{"powah", "basic power", "power"},
                    "What is the best Powah generator and Flux Networks setup?",
                    new String[]{
                            "Compact High-Output Power & Wireless Energy Transfer:",
                            "  - Powah! Energizing Orb + Rods craft Energized Steel, Blazing Crystal, Niotic, Spirited, & Nitro.",
                            "  - Thermo Generators over Blazing Crystal / Soul Lava give silent, fuel-free passive FE!",
                            "  - Powah! Reactors (3x4x3 auto-building multiblock): feed Uraninite + Coal + Redstone + Ice/Water.",
                            "  - Flux Networks: Craft Flux Dust (drop Redstone onto Bedrock under Obsidian and left-click).",
                            "    Place a Flux Plug on your generator and Flux Points on machines for lossless wireless FE",
                            "    across all dimensions, plus wireless inventory charging via the Flux Controller!"
                    }
            ),
            new ModGuide(
                    "Environmental Tech & ValkyrieLib",
                    "Endgame Tech",
                    new String[]{"environmental", "envirotech"},
                    "How do I build Environmental Tech Solar Arrays and Void Miners?",
                    new String[]{
                            "Multiblock Solar Arrays, Void Miners & Nanobot Beacons (updated in ATM10 8.8!):",
                            "  - Solar Arrays (Tier 1-8): Controller + Structure Frames + Photovoltaic Cells + Panels.",
                            "  - Void Ore / Resource / Botanic Miners: Controller facing down with clear path to bedrock/void.",
                            "    ATM10 8.8 filters Botanic Void Miner drops cleanly (crops, saplings, seeds).",
                            "  - Colored Lenses bias specific ores (Yellow/Orange = Gold/Copper, Lime = Emerald, etc.).",
                            "  - Nanobot Beacon: Area-wide Speed, Haste, Regeneration, & Creative Flight via Memory Chips.",
                            "  - Crystal Progression: Litherite -> Erodium -> Kyronite -> Pladium -> Ionite -> Aethium -> Nanorite."
                    }
            ),
            new ModGuide(
                    "Oritech & Modern Industrialization",
                    "Tech & 8.8 New",
                    new String[]{"modern industrialization", "oritech", "industrial"},
                    "How do the Runic Enchantment Printer and Oritech refinery work?",
                    new String[]{
                            "Heavy Industrial Processing & ATM10 v8.8 New Multiblocks:",
                            "  - Modern Industrialization: Steam Age (Bronze) -> LV/MV/HV/EV/Quantum Electric processing.",
                            "  - NEW in ATM10 v8.8: Runic Enchantment Printer (post-ATM Star multiblock!) automates",
                            "    production of top-tier enchanted books (Mending I, Sharpness V) with MPA support.",
                            "  - NEW in ATM10 v8.8: Automatic Enchanting Apparatus controller recipe & full integration.",
                            "  - Oritech: Modular machine add-ons, Particle Accelerator, and NEW 8.8 refinery recipes",
                            "    specifically for Allthemodium, Vibranium, and Unobtainium metals!"
                    }
            ),
            new ModGuide(
                    "Mystical Agriculture & Productive Bees",
                    "Resources",
                    new String[]{"mystical agriculture", "productive bees"},
                    "How do I automate resources with Mystical Agriculture and Productive Bees?",
                    new String[]{
                            "Infinite Renewable Resource Generation:",
                            "  - Mystical Agriculture: Mine Inferium & Prosperity Ore -> Infusion Altar -> craft resource seeds.",
                            "    Speed up growth with Growth Accelerators, Lilypads of Fertility, and Harvester Pylons.",
                            "    Combine with Botany Pots or AE2 Growth Accelerators for compact lag-friendly farms.",
                            "  - Productive Bees: Craft Bee Cages, Advanced Beehives + Expansion Boxes, and Simulation Upgrades",
                            "    (keeps bees inside the hive for zero entity lag!).",
                            "  - Use Omega Productivity Upgrades + Centrifuges to produce ATM metals, Nether Stars, & alloys."
                    }
            ),
            new ModGuide(
                    "Industrial Foregoing & HNN",
                    "Automation",
                    new String[]{"industrial foregoing", "hostile neural"},
                    "How do I use Hostile Neural Networks and Industrial Foregoing?",
                    new String[]{
                            "Lag-Free Mob Loot & Plastic/Laser Tech:",
                            "  - Hostile Neural Networks (HNN): Craft a Deep Learner + Data Model -> kill 6 mobs to reach",
                            "    Basic tier -> run in a Simulation Chamber + Loot Fabricator for lag-free Ender Pearls,",
                            "    Wither Skeleton Skulls, Nether Stars, and Warden drops!",
                            "  - Industrial Foregoing: Fluid Extractor on logs -> Latex Processing Unit -> Plastic.",
                            "    Build Mob Slaughter Factory (Pink Slime + Liquid Meat), Dissolution Chamber, Stasis Chamber",
                            "    (freezes Withers for Ether Gas!), and Ore Laser Base for passive deep ores."
                    }
            ),
            new ModGuide(
                    "Ars Nouveau & Iron's Spells",
                    "Magic",
                    new String[]{"ars nouveau", "iron's spells", "magic"},
                    "How do I build custom spells in Ars Nouveau and Iron's Spells?",
                    new String[]{
                            "Spellcrafting, Source Automation & RPG Spellbooks:",
                            "  - Ars Nouveau: Craft a Novice Spell Book -> Press [C] to design custom spells",
                            "    (e.g. Projectile + Break + Fortune, Self + Leap + Slow Fall, Touch + Smelt).",
                            "    Generate Source via Agronomic / Volcanic / Mycelial Sourcelinks + Source Jars.",
                            "    In ATM10 8.8, automate Enchanting Apparatus & Imbuement Chambers via runic multiblocks!",
                            "  - Iron's Spells 'n Spellbooks: Find Scroll Forges & Inscription Tables to slot spells",
                            "    into Spell Books, upgrade Arcane Essence, and gear up in Wizard robes."
                    }
            ),
            new ModGuide(
                    "Forbidden & Arcanus / Occultism / Blood Magic",
                    "Magic",
                    new String[]{"forbidden", "occultism", "neo vitae", "blood magic"},
                    "How do I build the Hephaestus Forge and Occultism crushers?",
                    new String[]{
                            "Ritual Magic & ATM Star Ingredients:",
                            "  - Forbidden & Arcanus: Build the Hephaestus Forge multiblock (Tier 1-5) fed by Aureal,",
                            "    Souls, Blood, and Experience to craft Eternal Stella (indestructible tools!) & Star parts.",
                            "  - Occultism: Craft Dictionary of Spirits + Chalks to summon Foliot/Djinni/Marid Ore Crushers",
                            "    (up to 6x ore multiplication!) and Dimensional Storage Actuators.",
                            "  - Blood Magic / Neo Vitae: Build a Blood Altar + Sacrificial Dagger -> upgrade Slates & Orbs",
                            "    (ATM10 8.8 lets the Divinus Orb craft the Tome of Deus Sanguinis)."
                    }
            ),
            new ModGuide(
                    "Sophisticated Storage & Chest Organizer",
                    "Storage",
                    new String[]{"storage"},
                    "How do I upgrade Sophisticated Backpacks and use the Chest Organizer?",
                    new String[]{
                            "Early-to-Midgame Bulk Storage & 1-Click Sorting:",
                            "  - Sophisticated Backpacks & Storage: Upgrade wood chests/barrels/backpacks to Iron,",
                            "    Gold, Diamond, and Netherite tiers with Stack Upgrades (up to thousands per slot!),",
                            "    Magnet, Compacting, Feeding, and Smelting upgrades.",
                            "  - Built-In Chest Organizer (works on vanilla & modded containers):",
                            "    Click Sort / Deposit / Restock buttons right inside any chest GUI, or run",
                            "    /sort, /deposit, /restock, or /organize in chat!"
                    }
            ),
            new ModGuide(
                    "Dimensions (ATM, Twilight, Aether, Space)",
                    "Exploration",
                    new String[]{"allthemodium", "twilight", "aether", "ad astra", "the other", "bumblezone"},
                    "How do I reach the Mining Dimension, Twilight Forest, and The Aether?",
                    new String[]{
                            "All Major Dimensions (all Path-Traced with custom sky & lighting profiles!):",
                            "  - ATM Mining Dimension: Craft an Allthemodium Teleport Pad, place in Overworld, Shift+Right-Click.",
                            "  - The Other: Place the same ATM Teleport Pad in the Nether for Vibranium & Piglich Hearts.",
                            "  - The Beyond: Place the ATM Teleport Pad in The End for a peaceful void building dimension.",
                            "  - The Twilight Forest: 2x2 water pool surrounded by flowers, toss in a Diamond!",
                            "  - The Aether: Glowstone portal frame activated with a Water Bucket.",
                            "  - Ad Astra: Craft a NASA Workbench + Tier 1-4 Rockets to fly to the Moon, Mars, Venus & Glacio."
                    }
            ),
            new ModGuide(
                    "The ATM Star (Endgame Goal)",
                    "Endgame",
                    new String[]{"atm star", "star"},
                    "What do I need to craft the ATM Star?",
                    new String[]{
                            "The Ultimate Cross-Mod Endgame Milestone (100% Optional):",
                            "  - Ore Ladder: Allthemodium (Deep Dark) -> Vibranium (Nether Crimson/Warped) ->",
                            "    Unobtainium (End Highlands). Alloy them in the Powah Energizing Orb!",
                            "  - Combine 18 cross-mod endgame artifacts (Patrick Star, Nexium Emitter, Pulsating Black Hole,",
                            "    Oblivion Shard, Philosopher's Fuel, Dragon Soul, Withers Compass, Improbable Probability",
                            "    Device, Dimensional Seed, etc.) inside Create Mechanical Crafters.",
                            "  - Unlocks Creative Energy Cubes, Creative Wireless Grids, Starry Bee, and the ATM10 8.8",
                            "    Runic Enchantment Printer!",
                            "  - Tip: Run /bot plan allthetweaks:atm_star 1 to see a full dependency breakdown in <1 ms."
                    }
            )
    );

    private static final String[] CONTROLS_LINES = {
            "Key Controls (Zero-Conflict Defaults):",
            "  [F6]          Toggle Real-Time Vulkan Hardware Path Tracing + SER",
            "  [Hold ;]      Open the 8-wedge Quick Radial Wheel",
            "  [Tap ;]       Open Pack Options GUI (Beta Survival, Timber, Bots, Spectate, Museum)",
            "  [J]           JourneyMap Fullscreen Map & Minimap Options (bots shown as cyan markers)",
            "  [V]           Simple Voice Chat settings (UDP 25566, voice-to-bot orders)",
            "  [TAB]         Multiplayer Player List (shows Ada, Steve, Brock when enabled)",
            "",
            "Useful Commands:",
            "  /guide [term]            Open this Mod Guide & Quest Tracker (optionally pre-filtered)",
            "  /bot status              Show bots, Rust FFM DAG recipe count, & Ollama model status",
            "  /bot plan <item> [n]     Solve any ATM10 recipe tree in Rust (<1 ms)",
            "  /bot doctor              Diagnose FE/Item/Fluid & 5x5x5 multiblocks you look at",
            "  /bot feed / collect      Feed items into or collect outputs from looked-at machine",
            "  /bot spectate [name|next] (OP) Spectate Ada/Steve/Brock with live HUD + 3D marker",
            "  /bot return              (OP) Return from bot spectating to saved position & gamemode",
            "  /bot tp <name>           (OP) Teleport directly to a bot",
            "  /clearmarks              Remove stuck JourneyMap 6.0 death markers (server + client)",
            "  /sort | /deposit | /restock | /organize   Built-in Chest & Inventory Organizer",
            "  /timber [always|sneak|off]                Configure Timber tree felling",
            "  /betasurvival [nohunger|nosprint|combat]  Toggle Beta 1.7.3 survival rules independently",
            "  /worldamounts | /museum build | /sethome | /home | /spawn | /back"
    };

    private final Screen parent;
    private int activeTab;
    private String initialQuery;

    private EditBox searchBox;
    private Button btnJumpQuest;
    private Button btnAskAda;
    private final Button[] tabButtons = new Button[TAB_NAMES.length];

    private List<ChapterProgress> ftbChapters = List.of();
    private int overallCompleted = 0;
    private int overallTotal = 0;
    private int overallPercent = 0;
    private boolean ftbAvailable = false;

    private List<InstalledMod> installedMods = List.of();
    private List<ListRow> currentRows = new ArrayList<>();
    private int selectedIndex = 0;
    private int listScroll = 0;
    private int detailScroll = 0;

    // Layout geometry cached for mouse wheel & click hit-testing
    private int panelLeft, panelTop, panelW, panelH;
    private int listLeft, listTop, listW, listH;
    private int detailLeft, detailTop, detailW, detailH;
    private static final int ROW_H = 22;

    public DigitalGuideScreen(Screen parent) {
        this(parent, 0, "");
    }

    public DigitalGuideScreen(Screen parent, int startTab, String initialQuery) {
        super(Component.literal("ATM10 Path-Traced - Digital Guide & Quest Progress"));
        this.parent = parent;
        this.activeTab = Math.max(0, Math.min(TAB_NAMES.length - 1, startTab));
        this.initialQuery = initialQuery != null ? initialQuery.trim() : "";
    }

    @Override
    protected void init() {
        refreshFtbQuestProgress();
        loadInstalledMods();

        panelW = Math.min(620, this.width - 20);
        panelH = Math.min(370, this.height - 20);
        panelLeft = (this.width - panelW) / 2;
        panelTop = Math.max(8, (this.height - panelH) / 2);

        // Tabs row (below title + overall progress bar)
        int tabY = panelTop + 34;
        int tabGap = 4;
        int tabW = (panelW - 12 - tabGap * (TAB_NAMES.length - 1)) / TAB_NAMES.length;
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int idx = i;
            String label = (i == 2 && !installedMods.isEmpty())
                    ? ("All Mods (" + installedMods.size() + ")")
                    : TAB_NAMES[i];
            tabButtons[i] = addRenderableWidget(Button.builder(Component.literal(label), b -> switchTab(idx))
                    .bounds(panelLeft + 6 + i * (tabW + tabGap), tabY, tabW, 18)
                    .build());
        }

        // Search box
        int searchY = tabY + 22;
        int searchW = panelW - 148;
        String prevQuery = (searchBox != null) ? searchBox.getValue() : initialQuery;
        searchBox = new EditBox(this.font, panelLeft + 6, searchY, searchW, 16, Component.literal("Search mods or quests..."));
        searchBox.setHint(Component.literal("Search all mods, guides, or quest chapters..."));
        searchBox.setValue(prevQuery);
        searchBox.setResponder(q -> {
            listScroll = 0;
            detailScroll = 0;
            selectedIndex = 0;
            rebuildRows();
        });
        addRenderableWidget(searchBox);

        // Open FTB Quests button right of search bar
        addRenderableWidget(Button.builder(Component.literal("Open FTB Quests"), b -> openFtbQuestsGui())
                .bounds(panelLeft + 10 + searchW, searchY - 1, 132, 18)
                .build());

        // Split content area
        int contentTop = searchY + 21;
        int footerY = panelTop + panelH - 24;
        int contentH = Math.max(80, footerY - contentTop - 6);

        listLeft = panelLeft + 6;
        listTop = contentTop;
        listW = Math.min(205, (panelW - 18) * 36 / 100);
        listH = contentH;

        detailLeft = listLeft + listW + 6;
        detailTop = contentTop;
        detailW = panelLeft + panelW - 6 - detailLeft;
        detailH = contentH;

        // Footer action buttons (responsive widths so buttons NEVER overlap at any GUI scale!)
        int optW = Math.min(108, listW);
        addRenderableWidget(Button.builder(Component.literal("Pack Options (;)"),
                b -> Minecraft.getInstance().setScreen(new PackOptionsScreen(this)))
                .bounds(panelLeft + 6, footerY, optW, 18).build());

        int closeW = 50;
        int rightAvail = Math.max(90, detailW - closeW - 8);
        int jumpW = Math.max(54, (rightAvail - 4) / 2);
        int askW = Math.max(46, rightAvail - jumpW - 4);
        btnJumpQuest = addRenderableWidget(Button.builder(Component.literal("Jump to Quests"),
                b -> jumpToSelectedQuestChapter())
                .bounds(detailLeft, footerY, jumpW, 18).build());

        btnAskAda = addRenderableWidget(Button.builder(Component.literal("Ask Ada (AI)"),
                b -> askAdaAboutSelection())
                .bounds(detailLeft + jumpW + 4, footerY, askW, 18).build());

        addRenderableWidget(Button.builder(Component.literal("Close"), b -> onClose())
                .bounds(panelLeft + panelW - 6 - closeW, footerY, closeW, 18).build());

        if (!initialQuery.isEmpty() && activeTab == 0) {
            activeTab = 2; // jump straight to All Mods search when opened via /guide <term>
        }
        rebuildRows();
    }

    private void switchTab(int idx) {
        this.activeTab = idx;
        this.selectedIndex = 0;
        this.listScroll = 0;
        this.detailScroll = 0;
        rebuildRows();
    }

    private void loadInstalledMods() {
        if (!installedMods.isEmpty()) return;
        List<InstalledMod> mods = new ArrayList<>();
        try {
            for (IModInfo info : ModList.get().getMods()) {
                String id = info.getModId();
                String name = info.getDisplayName() != null && !info.getDisplayName().isBlank() ? info.getDisplayName() : id;
                String ver = info.getVersion() != null ? info.getVersion().toString() : "";
                String desc = info.getDescription() != null ? info.getDescription().trim().replace('\r', ' ') : "";
                mods.add(new InstalledMod(id, name, ver, desc));
            }
            mods.sort(Comparator.comparing(InstalledMod::displayName, String.CASE_INSENSITIVE_ORDER));
        } catch (Throwable ignored) {}
        installedMods = mods;
    }

    /** Soft-reflection bridge into FTB Quests ClientQuestFile (zero hard compile dependency). */
    private void refreshFtbQuestProgress() {
        List<ChapterProgress> list = new ArrayList<>();
        int sumDone = 0;
        int sumTotal = 0;
        boolean ok = false;
        try {
            Class<?> cqfCls = Class.forName("dev.ftb.mods.ftbquests.client.ClientQuestFile");
            boolean exists = Boolean.TRUE.equals(cqfCls.getMethod("exists").invoke(null));
            if (exists) {
                Object file = cqfCls.getField("INSTANCE").get(null);
                Object teamData = (file != null) ? cqfCls.getField("selfTeamData").get(file) : null;
                if (file != null && teamData != null) {
                    ok = true;
                    Class<?> qoCls = Class.forName("dev.ftb.mods.ftbquests.quest.QuestObject");
                    Class<?> tdCls = Class.forName("dev.ftb.mods.ftbquests.quest.TeamData");
                    var getRelProg = tdCls.getMethod("getRelativeProgress", qoCls);
                    var isComp = tdCls.getMethod("isCompleted", qoCls);
                    var hasUnclaimed = tdCls.getMethod("hasUnclaimedRewards", UUID.class, qoCls);
                    UUID playerUuid = (Minecraft.getInstance().player != null)
                            ? Minecraft.getInstance().player.getUUID() : new UUID(0L, 0L);

                    Object chaptersObj = file.getClass().getMethod("getAllChapters").invoke(file);
                    if (chaptersObj instanceof Iterable<?> it) {
                        for (Object ch : it) {
                            if (ch == null) continue;
                            long id = ((Number) ch.getClass().getMethod("getId").invoke(ch)).longValue();
                            Object titleObj = ch.getClass().getMethod("getTitle").invoke(ch);
                            String title = (titleObj instanceof Component c) ? c.getString() : String.valueOf(titleObj);
                            if (title == null || title.isBlank()) continue;
                            Object questsObj = ch.getClass().getMethod("getQuests").invoke(ch);
                            int qTotal = 0;
                            int qDone = 0;
                            if (questsObj instanceof Collection<?> qs) {
                                qTotal = qs.size();
                                for (Object q : qs) {
                                    if (q != null && Boolean.TRUE.equals(isComp.invoke(teamData, q))) {
                                        qDone++;
                                    }
                                }
                            }
                            if (qTotal == 0) continue;
                            int pct = 0;
                            try {
                                pct = ((Number) getRelProg.invoke(teamData, ch)).intValue();
                            } catch (Throwable ignored) {
                                pct = (qDone * 100) / Math.max(1, qTotal);
                            }
                            boolean unclaimed = false;
                            try {
                                unclaimed = Boolean.TRUE.equals(hasUnclaimed.invoke(teamData, playerUuid, ch));
                            } catch (Throwable ignored) {}
                            list.add(new ChapterProgress(id, title.trim(), qDone, qTotal, Math.max(0, Math.min(100, pct)), unclaimed));
                            sumDone += qDone;
                            sumTotal += qTotal;
                        }
                    }
                    // Sort: in-progress first, then completed, then unstarted (alphabetical within tier)
                    list.sort((a, b) -> {
                        int ra = (a.percent > 0 && a.percent < 100) ? 0 : (a.percent >= 100 ? 1 : 2);
                        int rb = (b.percent > 0 && b.percent < 100) ? 0 : (b.percent >= 100 ? 1 : 2);
                        if (ra != rb) return Integer.compare(ra, rb);
                        if (ra == 0 && a.percent != b.percent) return Integer.compare(b.percent, a.percent);
                        return a.title.compareToIgnoreCase(b.title);
                    });
                }
            }
        } catch (Throwable ignored) {}
        ftbAvailable = ok;
        ftbChapters = list;
        overallCompleted = sumDone;
        overallTotal = sumTotal;
        overallPercent = sumTotal > 0 ? Math.min(100, (sumDone * 100) / sumTotal) : 0;
    }

    private ChapterProgress matchChapterForGuide(ModGuide g) {
        if (ftbChapters.isEmpty() || g.questKeywords() == null) return null;
        for (String kw : g.questKeywords()) {
            String low = kw.toLowerCase(Locale.ROOT);
            for (ChapterProgress cp : ftbChapters) {
                if (cp.title().toLowerCase(Locale.ROOT).contains(low)) return cp;
            }
        }
        return null;
    }

    private ChapterProgress matchChapterForMod(InstalledMod m) {
        if (ftbChapters.isEmpty()) return null;
        String dn = m.displayName().toLowerCase(Locale.ROOT);
        String id = m.modId().toLowerCase(Locale.ROOT).replace('_', ' ');
        for (ChapterProgress cp : ftbChapters) {
            String ct = cp.title().toLowerCase(Locale.ROOT);
            if (ct.contains(dn) || dn.contains(ct) || (id.length() >= 4 && ct.contains(id))) {
                return cp;
            }
        }
        return null;
    }

    private ModGuide matchGuideForChapter(ChapterProgress cp) {
        String low = cp.title().toLowerCase(Locale.ROOT);
        for (ModGuide g : CURATED_GUIDES) {
            for (String kw : g.questKeywords()) {
                if (low.contains(kw.toLowerCase(Locale.ROOT))) return g;
            }
        }
        return null;
    }

    private void rebuildRows() {
        currentRows = new ArrayList<>();
        String q = (searchBox != null && searchBox.getValue() != null)
                ? searchBox.getValue().trim().toLowerCase(Locale.ROOT) : "";

        if (activeTab == 0) {
            for (ChapterProgress cp : ftbChapters) {
                if (!q.isEmpty() && !cp.title().toLowerCase(Locale.ROOT).contains(q)) continue;
                int col = cp.percent() >= 100 ? 0xFFFFD54F : (cp.percent() > 0 ? 0xFF66E088 : 0xFF8AA8C7);
                String sub = cp.completed() + "/" + cp.total() + " quests (" + cp.percent() + "%)"
                        + (cp.unclaimed() ? " [Reward!]" : "");
                currentRows.add(new ListRow(cp.title(), sub, cp.percent(), col, cp));
            }
        } else if (activeTab == 1) {
            for (ModGuide g : CURATED_GUIDES) {
                if (!q.isEmpty()) {
                    boolean hit = g.title().toLowerCase(Locale.ROOT).contains(q)
                            || g.category().toLowerCase(Locale.ROOT).contains(q);
                    if (!hit) {
                        for (String line : g.body()) {
                            if (line.toLowerCase(Locale.ROOT).contains(q)) { hit = true; break; }
                        }
                    }
                    if (!hit) continue;
                }
                ChapterProgress linked = matchChapterForGuide(g);
                int pct = linked != null ? linked.percent() : -1;
                String sub = linked != null
                        ? (g.category() + " | Quests: " + linked.completed() + "/" + linked.total() + " (" + pct + "%)")
                        : g.category();
                currentRows.add(new ListRow(g.title(), sub, pct, 0xFF7CE0FF, g));
            }
        } else if (activeTab == 2) {
            for (InstalledMod m : installedMods) {
                if (!q.isEmpty()
                        && !m.displayName().toLowerCase(Locale.ROOT).contains(q)
                        && !m.modId().toLowerCase(Locale.ROOT).contains(q)
                        && !m.description().toLowerCase(Locale.ROOT).contains(q)) {
                    continue;
                }
                ChapterProgress linked = matchChapterForMod(m);
                int pct = linked != null ? linked.percent() : -1;
                String sub = "@" + m.modId() + (m.version().isEmpty() ? "" : "  v" + m.version());
                currentRows.add(new ListRow(m.displayName(), sub, pct, 0xFFA8D8FF, m));
            }
        }

        if (selectedIndex >= currentRows.size()) selectedIndex = Math.max(0, currentRows.size() - 1);
        updateContextButtons();
    }

    private ChapterProgress getSelectedLinkedChapter() {
        if (currentRows.isEmpty() || selectedIndex < 0 || selectedIndex >= currentRows.size()) return null;
        Object payload = currentRows.get(selectedIndex).payload();
        if (payload instanceof ChapterProgress cp) return cp;
        if (payload instanceof ModGuide g) return matchChapterForGuide(g);
        if (payload instanceof InstalledMod m) return matchChapterForMod(m);
        return null;
    }

    private void updateContextButtons() {
        if (btnJumpQuest != null) {
            ChapterProgress cp = getSelectedLinkedChapter();
            btnJumpQuest.active = ftbAvailable;
            btnJumpQuest.setMessage(Component.literal(cp != null ? "Open Chapter" : "Open Quests"));
        }
        if (btnAskAda != null) {
            boolean inWorld = this.minecraft != null && this.minecraft.player != null && this.minecraft.getConnection() != null;
            btnAskAda.active = inWorld && activeTab != 3 && !currentRows.isEmpty();
        }
    }

    private void openFtbQuestsGui() {
        try {
            Class<?> cqfCls = Class.forName("dev.ftb.mods.ftbquests.client.ClientQuestFile");
            if (Boolean.TRUE.equals(cqfCls.getMethod("exists").invoke(null))) {
                cqfCls.getMethod("openGui").invoke(null);
            }
        } catch (Throwable ignored) {}
    }

    private void jumpToSelectedQuestChapter() {
        ChapterProgress cp = getSelectedLinkedChapter();
        try {
            Class<?> cqfCls = Class.forName("dev.ftb.mods.ftbquests.client.ClientQuestFile");
            if (!Boolean.TRUE.equals(cqfCls.getMethod("exists").invoke(null))) return;
            if (cp != null) {
                cqfCls.getMethod("openBookToQuestObject", long.class).invoke(null, cp.id());
            } else {
                cqfCls.getMethod("openGui").invoke(null);
            }
        } catch (Throwable ignored) {}
    }

    private void askAdaAboutSelection() {
        Minecraft mc = this.minecraft;
        if (mc == null || mc.player == null || mc.getConnection() == null) return;
        if (currentRows.isEmpty() || selectedIndex < 0 || selectedIndex >= currentRows.size()) return;
        Object payload = currentRows.get(selectedIndex).payload();
        String prompt;
        if (payload instanceof ModGuide g) {
            prompt = g.askTopic().toLowerCase(Locale.ROOT).contains("ada") ? g.askTopic() : ("Ada " + g.askTopic());
        } else if (payload instanceof ChapterProgress cp) {
            prompt = "Ada what should I do next in the " + cp.title() + " quest chapter?";
        } else if (payload instanceof InstalledMod m) {
            prompt = "Ada explain what the " + m.displayName() + " mod does and how to get started with it";
        } else {
            return;
        }
        mc.getConnection().sendChat(prompt);
        onClose();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (activeTab != 3 && button == 0
                && mouseX >= listLeft && mouseX <= listLeft + listW
                && mouseY >= listTop && mouseY <= listTop + listH) {
            int rowIdx = listScroll + (int) ((mouseY - listTop) / ROW_H);
            if (rowIdx >= 0 && rowIdx < currentRows.size()) {
                selectedIndex = rowIdx;
                detailScroll = 0;
                updateContextButtons();
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int delta = scrollY > 0 ? -1 : (scrollY < 0 ? 1 : 0);
        if (delta == 0) return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        if (activeTab != 3 && mouseX >= listLeft && mouseX <= listLeft + listW
                && mouseY >= listTop && mouseY <= listTop + listH) {
            int visible = Math.max(1, listH / ROW_H);
            int maxScroll = Math.max(0, currentRows.size() - visible);
            listScroll = Math.max(0, Math.min(maxScroll, listScroll + delta * 2));
            return true;
        }
        if (mouseX >= detailLeft && mouseX <= detailLeft + detailW
                && mouseY >= detailTop && mouseY <= detailTop + detailH) {
            detailScroll = Math.max(0, detailScroll + delta * 2);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(g, mouseX, mouseY, partialTick);
        // Draw crisp backdrop AFTER 1.21.1's menu blur so title, progress bar, and text stay razor-sharp!
        g.fill(panelLeft, panelTop, panelLeft + panelW, panelTop + panelH, 0xE60B111C);
        g.renderOutline(panelLeft, panelTop, panelW, panelH, 0xFF39A0ED);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);

        // Header title & live overall FTB Quest progress bar (drawn AFTER super.render so never blurred!)
        g.drawString(this.font, "ATM10 v8.8 Mod Encyclopedia & Quest Progress", panelLeft + 8, panelTop + 6, 0xFF7CE0FF, false);

        int barX = panelLeft + 8;
        int barY = panelTop + 18;
        int barW = panelW - 16;
        g.fill(barX, barY, barX + barW, barY + 11, 0xFF182436);
        if (ftbAvailable && overallTotal > 0) {
            int fillW = Math.max(0, Math.min(barW, (barW * overallPercent) / 100));
            if (fillW > 0) {
                g.fill(barX, barY, barX + fillW, barY + 11, overallPercent >= 100 ? 0xFFE6B800 : 0xFF2ECC71);
            }
            String progText = "Overall FTB Quest Progress: " + overallCompleted + " / " + overallTotal
                    + " (" + overallPercent + "%) across " + ftbChapters.size() + " chapters";
            g.drawCenteredString(this.font, trimToWidth(progText, barW - 6), barX + barW / 2, barY + 2, 0xFFFFFFFF);
        } else {
            g.drawCenteredString(this.font, trimToWidth("Join a world or server to track live FTB Quest progress", barW - 6),
                    barX + barW / 2, barY + 2, 0xFFB0C4DE);
        }

        // Highlight active tab underline
        if (activeTab >= 0 && activeTab < tabButtons.length && tabButtons[activeTab] != null) {
            Button tb = tabButtons[activeTab];
            g.fill(tb.getX(), tb.getY() + tb.getHeight(), tb.getX() + tb.getWidth(), tb.getY() + tb.getHeight() + 2, 0xFF55FFFF);
        }

        if (activeTab == 3) {
            renderControlsPane(g);
            return;
        }

        // Left list box
        g.fill(listLeft, listTop, listLeft + listW, listTop + listH, 0xCC0F1726);
        g.renderOutline(listLeft, listTop, listW, listH, 0xFF284261);

        int visible = Math.max(1, listH / ROW_H);
        if (currentRows.isEmpty()) {
            String emptyMsg = (activeTab == 0 && !ftbAvailable)
                    ? "Join a world to load quests"
                    : "No matches found";
            g.drawCenteredString(this.font, emptyMsg, listLeft + listW / 2, listTop + 20, 0xFF9FB4CC);
        } else {
            for (int i = 0; i < visible; i++) {
                int idx = listScroll + i;
                if (idx >= currentRows.size()) break;
                ListRow row = currentRows.get(idx);
                int ry = listTop + i * ROW_H;
                boolean sel = (idx == selectedIndex);
                boolean hov = mouseX >= listLeft && mouseX <= listLeft + listW && mouseY >= ry && mouseY < ry + ROW_H;
                if (sel) {
                    g.fill(listLeft + 1, ry + 1, listLeft + listW - 1, ry + ROW_H - 1, 0xFF1F3B5C);
                    g.fill(listLeft + 1, ry + 1, listLeft + 3, ry + ROW_H - 1, 0xFF55FFFF);
                } else if (hov) {
                    g.fill(listLeft + 1, ry + 1, listLeft + listW - 1, ry + ROW_H - 1, 0x6622334A);
                }
                String title = trimToWidth(row.label(), listW - 12);
                String sub = trimToWidth(row.sublabel(), listW - 12);
                g.drawString(this.font, title, listLeft + 6, ry + 2, sel ? 0xFFFFFFFF : row.accentColor(), false);
                g.drawString(this.font, sub, listLeft + 6, ry + 11, 0xFF9EB4CC, false);
                if (row.percent() >= 0) {
                    int pbW = listW - 12;
                    int pbFill = (pbW * Math.min(100, row.percent())) / 100;
                    g.fill(listLeft + 6, ry + ROW_H - 2, listLeft + 6 + pbW, ry + ROW_H - 1, 0xFF1A2535);
                    if (pbFill > 0) {
                        g.fill(listLeft + 6, ry + ROW_H - 2, listLeft + 6 + pbFill, ry + ROW_H - 1,
                                row.percent() >= 100 ? 0xFFFFD54F : 0xFF2ECC71);
                    }
                }
            }
        }

        // Right detail pane
        g.fill(detailLeft, detailTop, detailLeft + detailW, detailTop + detailH, 0xCC0F1726);
        g.renderOutline(detailLeft, detailTop, detailW, detailH, 0xFF284261);
        renderDetailPane(g);
    }

    private void renderControlsPane(GuiGraphics g) {
        int x = panelLeft + 6;
        int y = listTop;
        int w = panelW - 12;
        int h = listH;
        g.fill(x, y, x + w, y + h, 0xCC0F1726);
        g.renderOutline(x, y, w, h, 0xFF284261);

        int lineY = y + 6;
        int maxLines = Math.max(1, (h - 12) / 11);
        int maxScroll = Math.max(0, CONTROLS_LINES.length - maxLines);
        detailScroll = Math.min(detailScroll, maxScroll);
        for (int i = detailScroll; i < CONTROLS_LINES.length && lineY < y + h - 10; i++) {
            String ln = CONTROLS_LINES[i];
            int col = ln.startsWith("  ") ? 0xFFDCE8F7 : 0xFFFFE57F;
            g.drawString(this.font, trimToWidth(ln, w - 12), x + 6, lineY, col, false);
            lineY += 11;
        }
    }

    private void renderDetailPane(GuiGraphics g) {
        if (currentRows.isEmpty() || selectedIndex < 0 || selectedIndex >= currentRows.size()) {
            g.drawString(this.font, "Select an item on the left to view its guide & quest progress.",
                    detailLeft + 8, detailTop + 12, 0xFF9EB4CC, false);
            return;
        }
        Object payload = currentRows.get(selectedIndex).payload();
        List<String> lines = new ArrayList<>();
        String header = "";
        ChapterProgress linkedChapter = null;

        if (payload instanceof ChapterProgress cp) {
            header = cp.title();
            linkedChapter = cp;
            lines.add("Chapter Completion: " + cp.completed() + " / " + cp.total() + " quests (" + cp.percent() + "%)");
            if (cp.unclaimed()) {
                lines.add("Reward Status: You have UNCLAIMED quest rewards in this chapter!");
            }
            lines.add("Click [Open Chapter] below to jump straight to this chapter in FTB Quests.");
            lines.add("");
            ModGuide mg = matchGuideForChapter(cp);
            if (mg != null) {
                lines.add("Quick Reference Guide (" + mg.title() + "):");
                Collections.addAll(lines, mg.body());
            } else {
                lines.add("Tip: Search @" + cp.title().toLowerCase(Locale.ROOT).replace(" ", "")
                        + " in JEI to browse all items & recipes, or click [Ask Ada (AI)] for help!");
            }
        } else if (payload instanceof ModGuide mg) {
            header = mg.title() + "  [" + mg.category() + "]";
            linkedChapter = matchChapterForGuide(mg);
            Collections.addAll(lines, mg.body());
        } else if (payload instanceof InstalledMod m) {
            header = m.displayName();
            linkedChapter = matchChapterForMod(m);
            lines.add("Mod ID: " + m.modId() + "   |   Version: " + (m.version().isEmpty() ? "bundled" : m.version()));
            lines.add("JEI Filter: type  @" + m.modId() + "  in JEI to view all blocks, items & recipes.");
            lines.add("");
            if (!m.description().isEmpty()) {
                lines.add("Mod Description:");
                for (String para : m.description().split("\n")) {
                    if (!para.isBlank()) lines.add("  " + para.trim());
                }
            } else {
                lines.add("Library / content mod included in All the Mods 10 v8.8.");
            }
            lines.add("");
            lines.add("Need crafting steps? Click [Ask Ada (AI)] below or run /bot plan <item> 1.");
        }

        int curY = detailTop + 6;
        g.drawString(this.font, trimToWidth(header, detailW - 14), detailLeft + 7, curY, 0xFFFFE57F, false);
        curY += 13;

        if (linkedChapter != null) {
            int pbX = detailLeft + 7;
            int pbW = detailW - 14;
            g.fill(pbX, curY, pbX + pbW, curY + 10, 0xFF182436);
            int fw = (pbW * Math.min(100, linkedChapter.percent())) / 100;
            if (fw > 0) {
                g.fill(pbX, curY, pbX + fw, curY + 10, linkedChapter.percent() >= 100 ? 0xFFE6B800 : 0xFF2ECC71);
            }
            String lbl = "Quest Chapter: " + linkedChapter.title() + " (" + linkedChapter.completed()
                    + "/" + linkedChapter.total() + ", " + linkedChapter.percent() + "%)";
            g.drawCenteredString(this.font, trimToWidth(lbl, pbW - 4), pbX + pbW / 2, curY + 1, 0xFFFFFFFF);
            curY += 14;
        }

        // Word-wrap all body lines cleanly inside detailW
        List<FormattedCharSequence> wrapped = new ArrayList<>();
        int wrapW = Math.max(80, detailW - 16);
        for (String ln : lines) {
            if (ln.isEmpty()) {
                wrapped.add(FormattedCharSequence.EMPTY);
            } else {
                wrapped.addAll(this.font.split(Component.literal(ln), wrapW));
            }
        }
        int availLines = Math.max(1, (detailTop + detailH - curY - 4) / 10);
        int maxScroll = Math.max(0, wrapped.size() - availLines);
        detailScroll = Math.min(detailScroll, maxScroll);

        for (int i = detailScroll; i < wrapped.size() && curY < detailTop + detailH - 10; i++) {
            g.drawString(this.font, wrapped.get(i), detailLeft + 7, curY, 0xFFDCE8F7, false);
            curY += 10;
        }
    }

    private String trimToWidth(String s, int maxW) {
        if (s == null) return "";
        if (this.font.width(s) <= maxW) return s;
        String ell = "...";
        int target = Math.max(10, maxW - this.font.width(ell));
        return this.font.plainSubstrByWidth(s, target) + ell;
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(parent);
        }
    }
}
