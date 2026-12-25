package com.mrmcclean.moderntekkitbots;

import net.neoforged.neoforge.common.ModConfigSpec;

/** NeoForge 1.21.1 configuration for Modern Tekkit Bots, Beta Survival (split toggles), and Pack Options. */
public final class BotConfig {
    public static final ModConfigSpec SPEC;

    // Rust FFM & Persistent Bots
    public static final ModConfigSpec.BooleanValue USE_RUST_FFM;
    public static final ModConfigSpec.BooleanValue AUTO_SPAWN_PERSISTENT_BOTS;
    public static final ModConfigSpec.IntValue PERSISTENT_BOT_COUNT;
    public static final ModConfigSpec.BooleanValue BOT_SILENT_UNLESS_SPOKEN_TO;
    public static final ModConfigSpec.BooleanValue SHOW_BOTS_IN_TAB_LIST;
    public static final ModConfigSpec.BooleanValue SHOW_BOTS_ON_MINIMAP;
    public static final ModConfigSpec.BooleanValue ALLOW_NON_OP_SPECTATE;

    // Ollama LLM (GTX 1060 6GB server defaults + optional Client RTX GPU Offload)
    public static final ModConfigSpec.ConfigValue<String> OLLAMA_URL;
    public static final ModConfigSpec.ConfigValue<String> OLLAMA_MODEL;
    public static final ModConfigSpec.BooleanValue CLIENT_OFFLOAD_ENABLED;
    public static final ModConfigSpec.ConfigValue<String> CLIENT_OFFLOAD_URL;
    public static final ModConfigSpec.ConfigValue<String> CLIENT_OFFLOAD_MODEL;
    public static final ModConfigSpec.IntValue CLIENT_OFFLOAD_TIMEOUT_SECONDS;
    public static final ModConfigSpec.BooleanValue USE_JSON_SCHEMA;
    public static final ModConfigSpec.IntValue OLLAMA_NUM_CTX;
    public static final ModConfigSpec.IntValue PLAN_INTERVAL_SECONDS;
    public static final ModConfigSpec.IntValue QUIET_LOG_COOLDOWN_TICKS;

    // Pure-AI Raw Motor Control, Verified Replay Recorder & Overnight Server Training
    public static final ModConfigSpec.BooleanValue PURE_AI_MODE_DEFAULT;
    public static final ModConfigSpec.BooleanValue SELECTIVE_MICRO_AI;
    public static final ModConfigSpec.DoubleValue MICRO_AI_COMBAT_RANGE;
    public static final ModConfigSpec.DoubleValue MICRO_AI_RANGED_RANGE;
    public static final ModConfigSpec.DoubleValue MICRO_AI_BOSS_RANGE;
    public static final ModConfigSpec.DoubleValue MICRO_AI_LONG_RANGE;
    public static final ModConfigSpec.ConfigValue<String> PURE_AI_MODEL;
    public static final ModConfigSpec.IntValue PURE_AI_DECISION_INTERVAL_TICKS;
    public static final ModConfigSpec.BooleanValue REPLAY_RECORDING_ENABLED;
    public static final ModConfigSpec.BooleanValue RECORD_PLAYER_DEMOS;
    public static final ModConfigSpec.ConfigValue<String> REPLAY_OUTPUT_DIR;
    public static final ModConfigSpec.BooleanValue OVERNIGHT_TRAINING_ENABLED;
    public static final ModConfigSpec.IntValue OVERNIGHT_MAX_ACTIVE_BOTS;
    public static final ModConfigSpec.IntValue OVERNIGHT_STEP_INTERVAL_TICKS;
    public static final ModConfigSpec.IntValue OVERNIGHT_ARENA_RADIUS;

    // Voice
    public static final ModConfigSpec.BooleanValue VOICE_BRIDGE_ENABLED;
    public static final ModConfigSpec.ConfigValue<String> WHISPER_CLI_PATH;
    public static final ModConfigSpec.ConfigValue<String> WHISPER_MODEL_PATH;

    // Beta Survival (SEPARATE independent toggles for hunger, sprinting, and combat)
    public static final ModConfigSpec.BooleanValue BETA_NO_HUNGER_DEFAULT;
    public static final ModConfigSpec.BooleanValue BETA_NO_SPRINT_DEFAULT;
    public static final ModConfigSpec.BooleanValue BETA_COMBAT_DEFAULT;

    // Pack Options & World Generation
    public static final ModConfigSpec.BooleanValue TIMBER_ENABLED;
    public static final ModConfigSpec.ConfigValue<String> TIMBER_DEFAULT_MODE;
    public static final ModConfigSpec.BooleanValue TIMBER_NEEDS_AXE;
    public static final ModConfigSpec.BooleanValue TIMBER_MODDED_TREES;
    public static final ModConfigSpec.BooleanValue TIMBER_GIANT_TREES;
    public static final ModConfigSpec.BooleanValue TIMBER_GIANT_MUSHROOMS;
    public static final ModConfigSpec.BooleanValue TIMBER_REQUIRE_LEAVES;
    public static final ModConfigSpec.BooleanValue TIMBER_CLEAR_LEAVES;
    public static final ModConfigSpec.BooleanValue DEATH_CHEST_ENABLED;
    public static final ModConfigSpec.BooleanValue HELD_LIGHT_ENABLED;
    public static final ModConfigSpec.DoubleValue WORLD_ORE_MULTIPLIER;
    public static final ModConfigSpec.DoubleValue WORLD_BLOCKS_MULTIPLIER;
    public static final ModConfigSpec.DoubleValue WORLD_STRUCTURES_MULTIPLIER;
    public static final ModConfigSpec.DoubleValue WORLD_MOB_MULTIPLIER;
    public static final ModConfigSpec.DoubleValue WORLD_LOOT_MULTIPLIER;
    public static final ModConfigSpec.BooleanValue ESSENTIALS_ENABLED;
    public static final ModConfigSpec.BooleanValue FACTIONS_ENABLED;
    public static final ModConfigSpec.BooleanValue VANILLA_FIXES_ENABLED;
    public static final ModConfigSpec.BooleanValue INVENTORY_TWEAKS_ENABLED;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.push("rust_core");
        USE_RUST_FFM = b.comment("Use compiled rust_core native library via Java 21-25 FFM for 3D A*, recipe DAG, memory, and voice DSP.")
                .define("useRustFfm", true);
        AUTO_SPAWN_PERSISTENT_BOTS = b.comment("Automatically spawn persistent companion bots from moderntekkit-roster.properties when the server starts.")
                .define("autoSpawnPersistentBots", true);
        PERSISTENT_BOT_COUNT = b.comment("Number of persistent bots to auto-spawn on server startup (default 3: Ada, Steve, Brock).")
                .defineInRange("persistentBotCount", 3, 0, 16);
        BOT_SILENT_UNLESS_SPOKEN_TO = b.comment("Keep AI companion bots silent in chat unless a player explicitly speaks to them (default true).")
                .define("silentUnlessSpokenTo", true);
        SHOW_BOTS_IN_TAB_LIST = b.comment("Display active AI companion bots in the multiplayer TAB player list (default true).")
                .define("showBotsInTabList", true);
        SHOW_BOTS_ON_MINIMAP = b.comment("Sync active AI companion bot positions to JourneyMap minimap & fullscreen map markers (default true).")
                .define("showBotsOnMinimap", true);
        ALLOW_NON_OP_SPECTATE = b.comment("Allow non-operator players on dedicated servers to use /spectate world and /bot spectate (default false; Singleplayer is always open to all).")
                .define("allowNonOpSpectate", false);
        b.pop();

        b.push("ollama");
        OLLAMA_URL = b.comment("Local server Ollama base URL (fallback when client offload is disabled or offline; honors BOT_MODEL_URL or OLLAMA_HOST env vars).")
                .define("url", envUrl("BOT_MODEL_URL", envUrl("OLLAMA_HOST", "http://127.0.0.1:11434")));
        OLLAMA_MODEL = b.comment("Dedicated ATM10 Qwen3.5-4B model (honors BOT_MODEL env var; fits GTX 1060 6GB at Q4_K_M).")
                .define("model", envStr("BOT_MODEL", "atm10-qwen:4b"));
        CLIENT_OFFLOAD_ENABLED = b.comment("Route bot LLM inference to a client PC's Ollama server first to free 100% of server RAM/VRAM for ATM10.")
                .define("clientOffloadEnabled", false);
        CLIENT_OFFLOAD_URL = b.comment("Optional client PC Ollama base URL (e.g. http://<CLIENT_IP>:11434). Can also be changed live with /bot offload <url>.")
                .define("clientOffloadUrl", envUrl("BOT_OFFLOAD_URL", ""));
        CLIENT_OFFLOAD_MODEL = b.comment("Model to request on the client PC Ollama endpoint (e.g. atm10-qwen:4b or qwen3.5:9b).")
                .define("clientOffloadModel", envStr("BOT_OFFLOAD_MODEL", "atm10-qwen:4b"));
        CLIENT_OFFLOAD_TIMEOUT_SECONDS = b.comment("Fast failover timeout in seconds before falling back from client offload to local server Ollama.")
                .defineInRange("clientOffloadTimeoutSeconds", 8, 2, 30);
        USE_JSON_SCHEMA = b.comment("Enforce Ollama native JSON Schema grammar constraints on bot planning responses.")
                .define("useJsonSchema", true);
        OLLAMA_NUM_CTX = b.comment("Context cap (3072 matches atm10-qwen:4b Modelfile for zero HDD reloads on GTX 1060 6GB).")
                .defineInRange("numCtx", 3072, 1024, 16384);
        PLAN_INTERVAL_SECONDS = b.comment("Minimum seconds between autonomous LLM strategic planning calls per bot.")
                .defineInRange("planIntervalSeconds", 30, 5, 600);
        QUIET_LOG_COOLDOWN_TICKS = b.comment("Ticks before an identical quiet bot log line may repeat (default 1200 = 60s).")
                .defineInRange("quietLogCooldownTicks", 1200, 20, 72000);
        b.pop();

        b.push("pure_ai_learning");
        PURE_AI_MODE_DEFAULT = b.comment("Drive companion bots 100% from raw AI motor outputs online (default false: 3-Layer Hybrid with selective 0.8B micro-AI is recommended; overnight still uses Pure-AI automatically).")
                .define("pureAiModeDefault", false);
        SELECTIVE_MICRO_AI = b.comment("Chain-of-Action 3-Layer Hybrid: in normal Hybrid mode, hand off dynamic-range combat and idle/explore micro-foraging to minecraft-qwen:0.8b while 4B + Rust FFM + NeoForge Capabilities handle pathing, crafting, and machines (default true).")
                .define("selectiveMicroAi", true);
        MICRO_AI_COMBAT_RANGE = b.comment("Dynamic combat engagement range (blocks) for standard melee hostiles (default 8.0).")
                .defineInRange("microAiCombatRange", 8.0, 4.0, 32.0);
        MICRO_AI_RANGED_RANGE = b.comment("Dynamic combat engagement range (blocks) for mid-range ranged/explosive hostiles like skeletons, creepers, witches, shulkers (default 16.0).")
                .defineInRange("microAiRangedRange", 16.0, 6.0, 48.0);
        MICRO_AI_BOSS_RANGE = b.comment("Dynamic combat engagement range (blocks) for bosses and high-HP threats (maxHealth >= 60, e.g. Warden, Twilight/Aether/Cataclysm bosses; default 32.0).")
                .defineInRange("microAiBossRange", 32.0, 12.0, 64.0);
        MICRO_AI_LONG_RANGE = b.comment("Max variable combat range (blocks) for long-range artillery/flyers (Ghasts, Blazes, Dragons, Withers, high-follow-range mobs) and active attackers with line of sight (default 64.0, up to 100.0).")
                .defineInRange("microAiLongRange", 64.0, 24.0, 100.0);
        PURE_AI_MODEL = b.comment("Fast lightweight model used for Pure-AI raw motor control (honors BOT_PURE_AI_MODEL env var; falls back to ollama.model).")
                .define("pureAiModel", envStr("BOT_PURE_AI_MODEL", "minecraft-qwen:0.8b"));
        PURE_AI_DECISION_INTERVAL_TICKS = b.comment("Minimum server ticks between Pure-AI motor decisions when players are online (10 = 2 Hz).")
                .defineInRange("pureAiDecisionIntervalTicks", 10, 4, 40);
        REPLAY_RECORDING_ENABLED = b.comment("Automatically record verified-reward (state, action, reward, next_state) episodes to JSONL for sleep-cycle recursive training.")
                .define("replayRecordingEnabled", true);
        RECORD_PLAYER_DEMOS = b.comment("Also record anonymized human player gameplay transitions as imitation-learning demonstrations.")
                .define("recordPlayerDemos", true);
        REPLAY_OUTPUT_DIR = b.comment("Directory for JSONL verified replay episodes (relative to game/server root or absolute path).")
                .define("replayOutputDir", "moderntekkit-replay");
        OVERNIGHT_TRAINING_ENABLED = b.comment("Allow persistent bots to keep running Pure-AI training loops and recording episodes when 0 human players are online (default false; toggle anytime with /bot overnight).")
                .define("overnightTrainingEnabled", false);
        OVERNIGHT_MAX_ACTIVE_BOTS = b.comment("Maximum number of bots active simultaneously during overnight 0-player server training (keeps 4-core server CPUs smooth).")
                .defineInRange("overnightMaxActiveBots", 2, 1, 8);
        OVERNIGHT_STEP_INTERVAL_TICKS = b.comment("Ticks between Pure-AI motor chunks during overnight 0-player training (20 = 1 Hz).")
                .defineInRange("overnightStepIntervalTicks", 20, 8, 100);
        OVERNIGHT_ARENA_RADIUS = b.comment("Radius in blocks around each bot's spawn anchor during overnight training so bots never wander into unloaded chunks.")
                .defineInRange("overnightArenaRadius", 40, 12, 96);
        b.pop();

        b.push("voice");
        VOICE_BRIDGE_ENABLED = b.comment("Bridge Simple Voice Chat 48kHz audio through Rust VAD/resampler into local Whisper.")
                .define("voiceBridgeEnabled", true);
        WHISPER_CLI_PATH = b.comment("Path to local whisper-cli executable (optional).")
                .define("whisperCliPath", "moderntekkit-voice/whisper-cli.exe");
        WHISPER_MODEL_PATH = b.comment("Path to local ggml whisper model (optional).")
                .define("whisperModelPath", "moderntekkit-voice/ggml-base.en.bin");
        b.pop();

        b.push("beta_survival");
        BETA_NO_HUNGER_DEFAULT = b.comment("Default for /gamerule betaNoHunger: disable hunger bar and heal directly from food (independent of sprint).")
                .define("betaNoHungerDefault", true);
        BETA_NO_SPRINT_DEFAULT = b.comment("Default for /gamerule betaNoSprint: disable sprinting for classic Beta pace (independent of hunger).")
                .define("betaNoSprintDefault", false);
        BETA_COMBAT_DEFAULT = b.comment("Default for /gamerule betaCombat: remove 1.9 attack cooldown, crits, and sprint knockback.")
                .define("betaCombatDefault", false);
        b.pop();

        b.push("pack_options");
        TIMBER_ENABLED = b.comment("Enable whole-tree felling (Timber).")
                .define("timberEnabled", true);
        TIMBER_DEFAULT_MODE = b.comment("Default Timber mode per player: always, sneak, off.")
                .define("timberDefaultMode", "always");
        TIMBER_NEEDS_AXE = b.comment("Require an axe in main hand for Timber.")
                .define("timberNeedsAxe", true);
        TIMBER_MODDED_TREES = b.comment("Support modded ATM10 trees (Regions Unexplored, Twilight Forest, Aether, Eternal Starlight, Archwood, Menril, Edelwood, Mangrove, Nether stems).")
                .define("timberModdedTrees", true);
        TIMBER_GIANT_TREES = b.comment("Allow Timber on extra-large / giant 2x2+ and >64-log trees (up to 384 connected logs). Off by default so massive modded trees stay manual unless opted in.")
                .define("timberGiantTrees", false);
        TIMBER_GIANT_MUSHROOMS = b.comment("Allow Timber to fell vanilla & modded giant mushrooms.")
                .define("timberGiantMushrooms", true);
        TIMBER_REQUIRE_LEAVES = b.comment("House-safety guard: require at least 2 natural leaves/caps attached to the trunk before felling.")
                .define("timberRequireLeaves", true);
        TIMBER_CLEAR_LEAVES = b.comment("Clear connected non-persistent natural leaves around felled trees so modded canopies do not float.")
                .define("timberClearLeaves", true);
        DEATH_CHEST_ENABLED = b.comment("Place a Death Chest holding player items on death.")
                .define("deathChestEnabled", true);
        HELD_LIGHT_ENABLED = b.comment("Prevent hostile mob spawns near players holding torches, glowstone, lava, or emissive blocks.")
                .define("heldLightEnabled", true);
        WORLD_ORE_MULTIPLIER = b.comment("Ore drop multiplier for vanilla + all modded ores (0.0 to 4.0, 1.0 = normal).")
                .defineInRange("worldOreMultiplier", 1.0, 0.0, 4.0);
        WORLD_BLOCKS_MULTIPLIER = b.comment("Other underground block deposit multiplier (dirt, gravel, clay, sand, quicksoil; 0.0 to 4.0, 1.0 = normal).")
                .defineInRange("worldBlocksMultiplier", 1.0, 0.0, 4.0);
        WORLD_STRUCTURES_MULTIPLIER = b.comment("World structure & dungeon density multiplier (0.0 to 4.0, 1.0 = normal).")
                .defineInRange("worldStructuresMultiplier", 1.0, 0.0, 4.0);
        WORLD_MOB_MULTIPLIER = b.comment("Hostile mob spawn multiplier (0.0 to 4.0, 1.0 = normal).")
                .defineInRange("worldMobMultiplier", 1.0, 0.0, 4.0);
        WORLD_LOOT_MULTIPLIER = b.comment("Dungeon chest & mob loot multiplier (0.0 to 4.0, 1.0 = normal).")
                .defineInRange("worldLootMultiplier", 1.0, 0.0, 4.0);
        ESSENTIALS_ENABLED = b.comment("Enable /sethome, /home, /back, /spawn, /tpa, /tpaccept.")
                .define("essentialsEnabled", true);
        FACTIONS_ENABLED = b.comment("Enable /f factions and chunk land claims (off by default).")
                .define("factionsEnabled", false);
        VANILLA_FIXES_ENABLED = b.comment("Enable clean-room 1.21.1 vanilla bugfix backports (MC-54532 slime bounce, MC-276605 pearl portal, MC-1673 mobGriefing, MC-110386 self-target, MC-3266 XP overflow, MC-276963 water+lava fire loop, MC-277977 elytra teleport).")
                .define("vanillaFixesEnabled", true);
        INVENTORY_TWEAKS_ENABLED = b.comment("Enable Inventory Tweaks QoL (chest/inventory Sort/Match/Restock/Clear buttons, R/Middle-Click sort, Ctrl+Shift+Click move all matching, Ctrl+Click craft stack, wheel move; default true).")
                .define("inventoryTweaksEnabled", true);
        b.pop();

        SPEC = b.build();
    }

    private static String envStr(String key, String def) {
        String v = System.getProperty(key);
        if (v == null || v.trim().isEmpty()) v = System.getenv(key);
        return (v != null && !v.trim().isEmpty()) ? v.trim() : def;
    }

    private static String envUrl(String key, String def) {
        String v = envStr(key, "");
        if (v.isEmpty()) return def;
        return (v.startsWith("http://") || v.startsWith("https://")) ? v : ("http://" + v);
    }

    private BotConfig() {}
}
