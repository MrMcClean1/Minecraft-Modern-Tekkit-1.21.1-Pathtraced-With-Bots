package com.mrmcclean.moderntekkitbots.think;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mrmcclean.moderntekkitbots.BotConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Pure-AI Raw Motor Controller for Modern Tekkit Bots.
 *
 * When Pure-AI mode is enabled, companion bots are controlled directly by the local model's
 * low-level motor action chunks (forward, strafe, dyaw, dpitch, jump, sneak, sprint, attack,
 * use, hotbar, duration_ticks) from an egocentric 5x3x5 voxel slice + entity radar + inventory
 * observation, with ZERO hardcoded A* pathfinding or scripted combat/mining loops.
 *
 * Server-safety invariant: NEVER triggers blocking chunk loads; strictly guards every
 * voxel read with level.isLoaded(pos).
 */
public final class PureAiController {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitPureAI");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public record MotorAction(
            int forward,
            int strafe,
            float dyaw,
            float dpitch,
            boolean jump,
            boolean sneak,
            boolean sprint,
            boolean attack,
            boolean use,
            int hotbar,
            int durationTicks,
            String say
    ) {
        public String toCompactJson() {
            JsonObject o = new JsonObject();
            o.addProperty("forward", forward);
            o.addProperty("strafe", strafe);
            o.addProperty("dyaw", Math.round(dyaw * 10.0f) / 10.0f);
            o.addProperty("dpitch", Math.round(dpitch * 10.0f) / 10.0f);
            o.addProperty("jump", jump);
            o.addProperty("sneak", sneak);
            o.addProperty("sprint", sprint);
            o.addProperty("attack", attack);
            o.addProperty("use", use);
            o.addProperty("hotbar", hotbar);
            o.addProperty("duration_ticks", durationTicks);
            o.addProperty("say", say == null ? "" : say);
            return o.toString();
        }
    }

    public static final class PureAiState {
        public volatile boolean requestInFlight = false;
        public volatile boolean plannerInFlight = false;
        public MotorAction activeAction = null;
        public int ticksRemaining = 0;
        public int totalChunkTicks = 10;
        public boolean chunkActionSucceeded = false;
        public boolean chunkAttemptedAction = false;
        public String startObs = "";
        public ReplayRecorder.StateSnapshot startSnapshot = null;
        public double lastReward = 0.0;
        public String lastOutcome = "neutral";
        public long nextDecisionTick = 0;
        public long nextStrategicPlanTick = 0;
        public String strategicSubGoal = "";
        public String lastModelUsed = "";
        public BlockPos anchorOrigin = null;
        public boolean pendingSwingBroadcast = false;
        public boolean overnightChunksForced = false;
        public int forcedCenterCx = 0;
        public int forcedCenterCz = 0;
        // Short-term episodic action history (breaks stuck/whiff loops)
        public final ArrayDeque<String> recentHistory = new ArrayDeque<>(5);
        public String lastActionSig = "";
        public int consecutiveFails = 0;
        // Target approach & anti-farming progression tracking
        public double startNearestTargetDist = -1.0;
        public double currentNearestTargetDist = -1.0;
        public final Map<String, Integer> sessionItemCounts = new HashMap<>();
        public final Set<Long> visitedChunks = new HashSet<>();

        public void recordHistory(MotorAction act, String outcome, String reason) {
            if (act == null) return;
            StringBuilder s = new StringBuilder(24);
            if (act.forward() > 0) s.append("fwd");
            else if (act.forward() < 0) s.append("back");
            if (act.strafe() != 0) s.append(act.strafe() > 0 ? "+R" : "+L");
            if (Math.abs(act.dyaw()) >= 10f) s.append(act.dyaw() > 0 ? "+turnR" : "+turnL");
            if (act.jump()) s.append("+jmp");
            if (act.attack()) s.append("+atk");
            if (act.use()) s.append("+use");
            if (s.isEmpty()) s.append("wait");
            String sig = s.toString();
            boolean failed = "fail".equals(outcome) || (reason != null && (reason.contains("-stuck") || reason.contains("-act_miss")));
            if (failed && sig.equals(lastActionSig)) {
                consecutiveFails++;
            } else if (failed) {
                consecutiveFails = 1;
            } else {
                consecutiveFails = 0;
            }
            lastActionSig = sig;
            String shortReason = (reason == null || reason.isBlank()) ? outcome : reason.split("\\s+")[0];
            String entry = sig + "->" + shortReason;
            if (recentHistory.size() >= 4) {
                recentHistory.pollFirst();
            }
            recentHistory.addLast(entry);
        }
    }

    public static final String MOTOR_SCHEMA_JSON = """
            {
              "type": "object",
              "properties": {
                "forward": { "type": "integer", "minimum": -1, "maximum": 1 },
                "strafe": { "type": "integer", "minimum": -1, "maximum": 1 },
                "dyaw": { "type": "number", "minimum": -90, "maximum": 90 },
                "dpitch": { "type": "number", "minimum": -45, "maximum": 45 },
                "jump": { "type": "boolean" },
                "sneak": { "type": "boolean" },
                "sprint": { "type": "boolean" },
                "attack": { "type": "boolean" },
                "use": { "type": "boolean" },
                "hotbar": { "type": "integer", "minimum": 0, "maximum": 8 },
                "duration_ticks": { "type": "integer", "minimum": 4, "maximum": 20 },
                "say": { "type": "string" }
              },
              "required": ["forward", "strafe", "dyaw", "dpitch", "jump", "sneak", "sprint", "attack", "use", "hotbar", "duration_ticks", "say"]
            }
            """;

    public static final String PURE_AI_SYSTEM_PROMPT = """
            You are a Pure-AI Minecraft 1.21.1 (ATM10 v8.8) agent outputting RAW MOTOR CONTROLS directly.
            No scripted pathfinder or auto-miner is active: your outputs move, turn, jump, mine, fight, and eat.
            Voxel legend: .=air #=solid W=water L=lava O=ore T=log M=machine/chest H=hazard ?=unloaded.
            Use TARGETS bearings (deg: +right, -left) to turn toward logs/ores/drops and walk to them;
            use NEXT for your current progression objective; check HIST and if stuck or missing, turn >=40 deg and move!
            Maximize verifiable survival and resource progress: attack=true only when looking at a target/mob,
            jump over 1-block ledges, avoid lava/hazards, and use=true while holding food when HP is low.
            Leave say="" unless directly asked to speak. Output valid JSON matching the exact motor schema.
            """;

    private PureAiController() {}

    /**
     * Backward-compatible 5-arg overload for callers and tests without PureAiState.
     */
    public static String buildObservation(
            ServerLevel level,
            ServerPlayer agent,
            String goal,
            double lastReward,
            String lastOutcome
    ) {
        return buildObservation(level, agent, goal, lastReward, lastOutcome, null);
    }

    /**
     * Builds a compact egocentric observation (~160-230 tokens) using ONLY loaded chunks (zero sync chunk gen),
     * enriched with nearest resource bearings (TARGETS), 2-tier progression objective (NEXT), and short-term
     * action/outcome memory (HIST) to prevent stuck/whiff loops.
     */
    public static String buildObservation(
            ServerLevel level,
            ServerPlayer agent,
            String goal,
            double lastReward,
            String lastOutcome,
            PureAiState state
    ) {
        BlockPos feet = BlockPos.containing(agent.getX(), agent.getY() + 0.1, agent.getZ());
        float yaw = Mth.wrapDegrees(agent.getYRot());
        float pitch = Mth.clamp(agent.getXRot(), -90f, 90f);

        String effectiveGoal = (state != null && state.strategicSubGoal != null && !state.strategicSubGoal.isBlank())
                ? state.strategicSubGoal
                : (goal == null || goal.isEmpty() ? "survive_gather" : goal);

        StringBuilder sb = new StringBuilder(640);
        sb.append("SELF pos=").append(feet.getX()).append(',').append(feet.getY()).append(',').append(feet.getZ())
                .append(" yaw=").append((int) yaw).append(" pitch=").append((int) pitch)
                .append(" hp=").append((int) agent.getHealth()).append("/20")
                .append(" food=").append(agent.getFoodData().getFoodLevel())
                .append(" ground=").append(agent.onGround() ? 1 : 0)
                .append(" water=").append(agent.isInWater() ? 1 : 0)
                .append(" slot=").append(agent.getInventory().selected)
                .append(" held=").append(shortItemName(agent.getMainHandItem()))
                .append(" goal=").append(effectiveGoal)
                .append(" last_r=").append(String.format(Locale.ROOT, "%.2f", lastReward))
                .append("(").append(lastOutcome).append(")\n");

        // Look raycast (max 5 blocks, loaded chunks only)
        String lookTarget = raycastLookTarget(level, agent, 5.0);
        sb.append("LOOK ").append(lookTarget).append('\n');

        // 2-tier progression next step (fast deterministic inventory check + 4B strategic hint)
        sb.append("NEXT: ").append(computeNextProgressionStep(agent, state)).append('\n');

        // Short-term action history (breaks repeated miss/stuck loops)
        if (state != null && !state.recentHistory.isEmpty()) {
            sb.append("HIST: ").append(String.join(" | ", state.recentHistory));
            if (state.consecutiveFails >= 2) {
                sb.append(" !STUCK(turn>=45d&move)");
            }
            sb.append('\n');
        }

        // Compact egocentric 5x3x5 local voxel grid rotated to agent's horizontal facing
        double yawRad = Math.toRadians(yaw);
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -fwdZ;
        double rightZ = fwdX;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        sb.append("VOXELS(F+2..F-2 x R-2..R+2):\n");
        String[] layerNames = {"Y-1:", "Y+0:", "Y+1:"};
        for (int ly = -1; ly <= 1; ly++) {
            sb.append(layerNames[ly + 1]);
            for (int f = 2; f >= -2; f--) {
                if (f < 2) sb.append('/');
                for (int r = -2; r <= 2; r++) {
                    int wx = feet.getX() + (int) Math.round(fwdX * f + rightX * r);
                    int wy = feet.getY() + ly;
                    int wz = feet.getZ() + (int) Math.round(fwdZ * f + rightZ * r);
                    cursor.set(wx, wy, wz);
                    if (!level.isLoaded(cursor)) {
                        sb.append('?');
                    } else {
                        sb.append(classifyVoxelChar(level.getBlockState(cursor)));
                    }
                }
            }
            sb.append('\n');
        }

        // Fast loaded-chunk compass scan (radius 10, y -2..+3) for nearest log, ore, and machine/chest
        String targetsLine = scanNearbyResourceTargets(level, agent, yaw, state);
        if (!targetsLine.isEmpty()) {
            sb.append("TARGETS:").append(targetsLine).append('\n');
        }

        // Smart variable threat radar: incoming projectiles/fireballs (<=28m), melee (8m), ranged (16m), bosses (32m),
        // and long-range artillery/flyers like Ghasts/Blazes/Dragons up to microAiLongRange (64m-100m with LOS).
        double longRange = BotConfig.MICRO_AI_LONG_RANGE.get();
        double scanRadius = Math.max(14.0, Math.min(80.0, longRange));
        double vertRadius = Math.min(36.0, Math.max(12.0, scanRadius * 0.5));
        AABB box = new AABB(feet).inflate(scanRadius, vertRadius, scanRadius);
        List<Entity> nearby = level.getEntities(agent, box, e -> {
            if (!e.isAlive()) return false;
            if (isIncomingProjectile(agent, e)) return true;
            if (e instanceof ItemEntity) return e.distanceToSqr(agent) <= 14.0 * 14.0;
            if (e instanceof LivingEntity le) {
                if (isHostileThreat(le)) return isThreatInRange(agent, le);
                return e.distanceToSqr(agent) <= 14.0 * 14.0;
            }
            return false;
        });
        nearby.sort(Comparator.comparingDouble(e -> {
            double d = e.distanceToSqr(agent);
            if (isIncomingProjectile(agent, e)) return d * 0.05; // Highest priority: dodge/deflect fireballs!
            if (e instanceof LivingEntity le && (isBossThreat(le) || isLongRangeArtillery(le))) return d * 0.25;
            return d;
        }));
        sb.append("ENTITIES:");
        if (nearby.isEmpty()) {
            sb.append(" none");
        } else {
            int shown = 0;
            for (Entity e : nearby) {
                if (shown++ >= 6) break;
                double ex = e.getX() - agent.getX();
                double ez = e.getZ() - agent.getZ();
                double dist = Math.sqrt(ex * ex + ez * ez);
                double angTo = Math.toDegrees(Math.atan2(-ex, ez));
                double rel = Mth.wrapDegrees((float) (angTo - yaw));
                String tag;
                if (isIncomingProjectile(agent, e)) {
                    tag = "!!";
                } else if (e instanceof LivingEntity le && (isBossThreat(le) || isLongRangeArtillery(le))) {
                    tag = "!!";
                } else if (e instanceof LivingEntity le && isHostileThreat(le)) {
                    tag = "!";
                } else if (e instanceof ItemEntity) {
                    tag = "$";
                } else {
                    tag = "";
                }
                String ename = (e instanceof ItemEntity ie)
                        ? ("drop:" + shortItemName(ie.getItem()))
                        : BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
                sb.append(' ').append(tag).append(ename)
                        .append('@').append(String.format(Locale.ROOT, "%.1f", dist))
                        .append('(').append((int) rel).append("d)");
            }
        }
        sb.append('\n');

        // Compact hotbar summary
        sb.append("HOTBAR:");
        for (int i = 0; i < 9; i++) {
            ItemStack st = agent.getInventory().getItem(i);
            if (!st.isEmpty()) {
                sb.append(' ').append(i).append(':').append(st.getCount()).append('x').append(shortItemName(st));
            }
        }
        return sb.toString();
    }

    /** True for any hostile entity including FlyingMob/Ghast/Phantom/Slime/Shulker/EnderDragon (Enemy) and bosses. */
    public static boolean isHostileThreat(LivingEntity le) {
        if (le == null || le instanceof ServerPlayer) return false;
        return le instanceof Enemy || le instanceof Monster || isBossThreat(le);
    }

    /** Dynamic threat classification for variable combat engagement ranges (bosses, long-range artillery, ranged, melee). */
    public static boolean isBossThreat(LivingEntity le) {
        if (le == null || le instanceof ServerPlayer) return false;
        if (le.getMaxHealth() >= 60.0f) return true;
        var key = BuiltInRegistries.ENTITY_TYPE.getKey(le.getType());
        if (key == null) return false;
        String p = key.getPath().toLowerCase(Locale.ROOT);
        return p.contains("boss") || p.contains("wither") || p.contains("ender_dragon")
                || p.contains("warden") || p.contains("hydra") || p.contains("naga")
                || p.contains("lich") || p.contains("valkyrie_queen") || p.contains("slider")
                || p.contains("sun_spirit") || p.contains("leviathan") || p.contains("ignis");
    }

    /** Long-range artillery / flying snipers (Ghast 64-100m, Blaze 48m, Dragon, Wither, or any hostile with FOLLOW_RANGE >= 48). */
    public static boolean isLongRangeArtillery(LivingEntity le) {
        if (le == null || le instanceof ServerPlayer) return false;
        var key = BuiltInRegistries.ENTITY_TYPE.getKey(le.getType());
        if (key != null) {
            String p = key.getPath().toLowerCase(Locale.ROOT);
            if (p.contains("ghast") || p.contains("ender_dragon") || p.contains("wither")
                    || p.contains("blaze") || p.contains("phantom") || p.contains("wyvern")
                    || p.contains("dragon") || p.contains("valkyrie") || p.contains("sun_spirit")
                    || p.contains("harpy") || p.contains("artillery")) {
                return true;
            }
        }
        if (le instanceof Enemy) {
            var fr = le.getAttribute(Attributes.FOLLOW_RANGE);
            if (fr != null && fr.getValue() >= 48.0) return true;
        }
        return false;
    }

    public static boolean isRangedOrExplosive(LivingEntity le) {
        if (le == null) return false;
        var key = BuiltInRegistries.ENTITY_TYPE.getKey(le.getType());
        if (key == null) return false;
        String p = key.getPath().toLowerCase(Locale.ROOT);
        return p.contains("skeleton") || p.contains("creeper") || p.contains("blaze")
                || p.contains("ghast") || p.contains("pillager") || p.contains("witch")
                || p.contains("evoker") || p.contains("shulker") || p.contains("guardian")
                || p.contains("breeze") || p.contains("bogged") || p.contains("stray")
                || p.contains("archer") || p.contains("mage");
    }

    /** Detects incoming hostile projectiles (Ghast fireballs, Blaze fireballs, Wither skulls, arrows, shulker bullets) heading toward the bot. */
    public static boolean isIncomingProjectile(ServerPlayer agent, Entity e) {
        if (!(e instanceof Projectile proj) || !e.isAlive() || e.onGround()) return false;
        if (proj.getOwner() == agent) return false;
        double d2 = e.distanceToSqr(agent);
        if (d2 > 28.0 * 28.0 || d2 < 0.04) return false;
        Vec3 vel = e.getDeltaMovement();
        if (vel.lengthSqr() < 0.004) return false;
        Vec3 toBot = agent.getEyePosition().subtract(e.position());
        double dot = vel.normalize().dot(toBot.normalize());
        return dot > 0.35;
    }

    /** Computes variable combat range per entity based on threat class, FOLLOW_RANGE attribute, and live aggro. */
    public static double requiredCombatRange(ServerPlayer agent, LivingEntity le) {
        double longMax = BotConfig.MICRO_AI_LONG_RANGE.get();
        double base;
        if (isLongRangeArtillery(le)) {
            double fr = longMax;
            var attr = le.getAttribute(Attributes.FOLLOW_RANGE);
            if (attr != null && attr.getValue() >= 32.0) fr = attr.getValue();
            base = Math.min(longMax, Math.max(BotConfig.MICRO_AI_BOSS_RANGE.get(), fr));
        } else if (isBossThreat(le)) {
            base = BotConfig.MICRO_AI_BOSS_RANGE.get();
        } else if (isRangedOrExplosive(le)) {
            base = BotConfig.MICRO_AI_RANGED_RANGE.get();
        } else {
            base = BotConfig.MICRO_AI_COMBAT_RANGE.get();
        }
        // Active aggro / recent attacker escalation: if this mob is targeting or just hurt the bot, scale up to its follow range
        boolean targetingBot = (le instanceof Mob m && m.getTarget() == agent)
                || (agent != null && agent.getLastHurtByMob() == le);
        if (targetingBot) {
            double fr = 24.0;
            var attr = le.getAttribute(Attributes.FOLLOW_RANGE);
            if (attr != null && attr.getValue() > fr) fr = attr.getValue();
            base = Math.min(longMax, Math.max(base, fr));
        }
        return base;
    }

    /** Smart threat check: beyond rangedRange (16m), requires line of sight or recent damage so mobs behind thick walls don't false-trigger. */
    public static boolean isThreatInRange(ServerPlayer agent, LivingEntity le) {
        if (agent == null || le == null || !isHostileThreat(le)) return false;
        double req = requiredCombatRange(agent, le);
        double d2 = agent.distanceToSqr(le);
        if (d2 > req * req) return false;
        double closeR = BotConfig.MICRO_AI_RANGED_RANGE.get();
        if (d2 <= closeR * closeR) return true;
        return agent.getLastHurtByMob() == le || agent.hasLineOfSight(le);
    }

    private static String computeNextProgressionStep(ServerPlayer agent, PureAiState state) {
        int logs = 0, planks = 0, cobble = 0, iron = 0, osmium = 0;
        boolean hasWoodPick = false, hasStonePick = false, hasIronPick = false, hasTable = false, hasFurnace = false;
        for (ItemStack st : agent.getInventory().items) {
            if (st.isEmpty()) continue;
            String p = shortItemName(st);
            if (p.endsWith("_log") || p.endsWith("_stem")) logs += st.getCount();
            else if (p.endsWith("_planks")) planks += st.getCount();
            else if (p.equals("cobblestone") || p.equals("cobbled_deepslate")) cobble += st.getCount();
            else if (p.equals("raw_iron") || p.equals("iron_ingot") || p.equals("iron_ore")) iron += st.getCount();
            else if (p.contains("osmium")) osmium += st.getCount();
            else if (p.equals("wooden_pickaxe")) hasWoodPick = true;
            else if (p.equals("stone_pickaxe")) hasStonePick = true;
            else if (p.equals("iron_pickaxe") || p.equals("diamond_pickaxe") || p.contains("allthemodium_pickaxe")) hasIronPick = true;
            else if (p.equals("crafting_table")) hasTable = true;
            else if (p.equals("furnace")) hasFurnace = true;
        }
        String strat = (state != null && state.strategicSubGoal != null && !state.strategicSubGoal.isBlank())
                ? ("[" + state.strategicSubGoal + "] ")
                : "";
        if (logs < 4 && planks < 8 && !hasWoodPick && !hasStonePick && !hasIronPick) {
            return strat + "chop logs (" + logs + "/4) for crafting_table & pickaxe";
        }
        if (cobble < 8 && !hasStonePick && !hasIronPick) {
            return strat + "mine cobblestone (" + cobble + "/8) for stone_pickaxe & furnace";
        }
        if (iron < 3 && !hasIronPick) {
            return strat + "find & mine iron_ore/coal_ore (" + iron + "/3 iron)";
        }
        if (osmium < 4) {
            return strat + "mine osmium_ore/certus_quartz (" + osmium + "/4) for Mekanism & AE2";
        }
        if (!hasTable || !hasFurnace) {
            return strat + "gather wood/stone & craft tools/furnace";
        }
        return strat + "explore new chunks, mine ATM10 ores & collect drops";
    }

    /**
     * Fast loaded-chunk compass scan (radius 10, y -2..+3, zero chunk loads) for nearest log, ore, and machine/chest.
     * Returns compact bearing tags like " oak_log@4.2m(+35d) iron_ore@6.8m(-20d)" and updates state.currentNearestTargetDist.
     */
    private static String scanNearbyResourceTargets(ServerLevel level, ServerPlayer agent, float yaw, PureAiState state) {
        BlockPos feet = BlockPos.containing(agent.getX(), agent.getY() + 0.1, agent.getZ());
        BlockPos.MutableBlockPos cur = new BlockPos.MutableBlockPos();

        BlockPos bestLog = null; String bestLogName = ""; double bestLogD2 = Double.MAX_VALUE;
        BlockPos bestOre = null; String bestOreName = ""; double bestOreD2 = Double.MAX_VALUE;
        BlockPos bestMach = null; String bestMachName = ""; double bestMachD2 = Double.MAX_VALUE;

        // Stride-1 near (<=6), stride-2 outer (7..10) keeps scan under ~0.04ms per decision
        for (int dy = -2; dy <= 3; dy++) {
            int wy = feet.getY() + dy;
            for (int dx = -10; dx <= 10; dx++) {
                int stepZ = (Math.abs(dx) > 6) ? 2 : 1;
                for (int dz = -10; dz <= 10; dz += stepZ) {
                    if (dx == 0 && dz == 0 && dy == 0) continue;
                    int wx = feet.getX() + dx;
                    int wz = feet.getZ() + dz;
                    cur.set(wx, wy, wz);
                    if (!level.isLoaded(cur)) continue;
                    BlockState bs = level.getBlockState(cur);
                    if (bs.isAir()) continue;
                    char c = classifyVoxelChar(bs);
                    if (c != 'T' && c != 'O' && c != 'M') continue;
                    double d2 = dx * dx + dy * dy + dz * dz;
                    if (c == 'T' && d2 < bestLogD2) {
                        bestLogD2 = d2;
                        bestLog = cur.immutable();
                        var k = BuiltInRegistries.BLOCK.getKey(bs.getBlock());
                        bestLogName = k != null ? k.getPath() : "log";
                    } else if (c == 'O' && d2 < bestOreD2) {
                        bestOreD2 = d2;
                        bestOre = cur.immutable();
                        var k = BuiltInRegistries.BLOCK.getKey(bs.getBlock());
                        bestOreName = k != null ? k.getPath() : "ore";
                    } else if (c == 'M' && d2 < bestMachD2) {
                        bestMachD2 = d2;
                        bestMach = cur.immutable();
                        var k = BuiltInRegistries.BLOCK.getKey(bs.getBlock());
                        bestMachName = k != null ? k.getPath() : "machine";
                    }
                }
            }
        }

        double nearestAny = Double.MAX_VALUE;
        StringBuilder out = new StringBuilder(96);
        if (bestLog != null) {
            double d = Math.sqrt(bestLogD2);
            nearestAny = Math.min(nearestAny, d);
            out.append(formatBearingTag(bestLogName, agent, bestLog, yaw, d));
        }
        if (bestOre != null) {
            double d = Math.sqrt(bestOreD2);
            nearestAny = Math.min(nearestAny, d);
            out.append(formatBearingTag(bestOreName, agent, bestOre, yaw, d));
        }
        if (bestMach != null) {
            double d = Math.sqrt(bestMachD2);
            nearestAny = Math.min(nearestAny, d);
            out.append(formatBearingTag(bestMachName, agent, bestMach, yaw, d));
        }
        if (state != null) {
            state.currentNearestTargetDist = (nearestAny < Double.MAX_VALUE) ? nearestAny : -1.0;
        }
        return out.toString();
    }

    private static String formatBearingTag(String name, ServerPlayer agent, BlockPos pos, float yaw, double dist) {
        double ex = (pos.getX() + 0.5) - agent.getX();
        double ez = (pos.getZ() + 0.5) - agent.getZ();
        double angTo = Math.toDegrees(Math.atan2(-ex, ez));
        int rel = (int) Mth.wrapDegrees((float) (angTo - yaw));
        String sign = rel >= 0 ? "+" : "";
        return " " + name + "@" + String.format(Locale.ROOT, "%.1f", dist) + "m(" + sign + rel + "d)";
    }

    private static String raycastLookTarget(ServerLevel level, ServerPlayer agent, double reach) {
        Vec3 eye = agent.getEyePosition();
        Vec3 look = agent.getLookAngle();
        Vec3 end = eye.add(look.scale(reach));
        BlockPos endPos = BlockPos.containing(end);
        if (!level.isLoaded(endPos)) return "unloaded";
        HitResult hr = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, agent));
        if (hr instanceof BlockHitResult bhr && hr.getType() == HitResult.Type.BLOCK) {
            BlockPos bp = bhr.getBlockPos();
            if (!level.isLoaded(bp)) return "unloaded";
            BlockState bs = level.getBlockState(bp);
            var key = BuiltInRegistries.BLOCK.getKey(bs.getBlock());
            double d = eye.distanceTo(hr.getLocation());
            return (key != null ? key.getPath() : "block") + "@" + String.format(Locale.ROOT, "%.1f", d);
        }
        return "air";
    }

    private static char classifyVoxelChar(BlockState st) {
        if (st.isAir()) return '.';
        if (st.is(Blocks.LAVA)) return 'L';
        if (st.is(Blocks.WATER)) return 'W';
        if (st.is(Blocks.FIRE) || st.is(Blocks.CACTUS) || st.is(Blocks.MAGMA_BLOCK) || st.is(Blocks.SWEET_BERRY_BUSH)) {
            return 'H';
        }
        if (st.is(BlockTags.LOGS)) return 'T';
        var key = BuiltInRegistries.BLOCK.getKey(st.getBlock());
        if (key != null) {
            String path = key.getPath();
            if (path.contains("_ore") || path.startsWith("ore_")) return 'O';
            if (path.contains("chest") || path.contains("furnace") || path.contains("crafting_table")
                    || path.contains("machine") || path.contains("generator") || path.contains("crusher")) {
                return 'M';
            }
        }
        return st.blocksMotion() ? '#' : '.';
    }

    private static String shortItemName(ItemStack st) {
        if (st == null || st.isEmpty()) return "hand";
        var k = BuiltInRegistries.ITEM.getKey(st.getItem());
        return k != null ? k.getPath() : "item";
    }

    /**
     * Queries Ollama asynchronously for the next Pure-AI raw motor action chunk.
     * Respects client-offload endpoint first, then falls back to server-local Ollama, then safe exploration.
     */
    public static CompletableFuture<MotorAction> requestMotorActionAsync(
            String botName,
            String observation,
            PureAiState state
    ) {
        String pureModel = BotConfig.PURE_AI_MODEL.get();
        if (pureModel == null || pureModel.isBlank()) {
            pureModel = BotConfig.OLLAMA_MODEL.get();
        }
        String fallbackModel = BotConfig.OLLAMA_MODEL.get();

        String offloadUrl = OllamaAgent.getActiveOffloadEndpoint();
        if (offloadUrl != null && !offloadUrl.isEmpty()) {
            final String targetModel = pureModel;
            int timeoutSec = BotConfig.CLIENT_OFFLOAD_TIMEOUT_SECONDS.get();
            double temp = (state != null && state.consecutiveFails >= 2) ? 0.70 : 0.35;
            return sendMotorRequest(offloadUrl + "/api/chat", targetModel, timeoutSec, botName, observation, temp)
                    .thenCompose(act -> {
                        if (act != null) {
                            state.lastModelUsed = targetModel + "@offload";
                            return CompletableFuture.completedFuture(breakDeadlockIfStuck(act, state));
                        }
                        return requestLocalMotor(botName, observation, targetModel, fallbackModel, state);
                    });
        }
        return requestLocalMotor(botName, observation, pureModel, fallbackModel, state);
    }

    private static CompletableFuture<MotorAction> requestLocalMotor(
            String botName,
            String observation,
            String primaryModel,
            String fallbackModel,
            PureAiState state
    ) {
        String localEndpoint = BotConfig.OLLAMA_URL.get().replaceAll("/+$", "") + "/api/chat";
        double temp = (state != null && state.consecutiveFails >= 2) ? 0.70 : 0.35;
        return sendMotorRequest(localEndpoint, primaryModel, 10, botName, observation, temp)
                .thenCompose(act -> {
                    if (act != null) {
                        state.lastModelUsed = primaryModel;
                        return CompletableFuture.completedFuture(breakDeadlockIfStuck(act, state));
                    }
                    if (fallbackModel != null && !fallbackModel.equals(primaryModel)) {
                        return sendMotorRequest(localEndpoint, fallbackModel, 12, botName, observation, temp)
                                .thenApply(fb -> {
                                    if (fb != null) {
                                        state.lastModelUsed = fallbackModel;
                                        return breakDeadlockIfStuck(fb, state);
                                    }
                                    state.lastModelUsed = "offline_explore";
                                    return safeExploratoryMotor();
                                });
                    }
                    state.lastModelUsed = "offline_explore";
                    return CompletableFuture.completedFuture(safeExploratoryMotor());
                });
    }

    /** Breaks repeated zero-motion deadlocks when a bot has already failed >= 2 consecutive chunks with -stuck. */
    private static MotorAction breakDeadlockIfStuck(MotorAction act, PureAiState state) {
        if (act == null || state == null || state.consecutiveFails < 2) return act;
        boolean noMotion = act.forward() == 0 && act.strafe() == 0 && Math.abs(act.dyaw()) < 10f && !act.attack() && !act.use();
        if (!noMotion) return act;
        float turn = ThreadLocalRandom.current().nextBoolean() ? 55f : -55f;
        return new MotorAction(1, 0, turn, 0f, true, false, false, false, false, act.hotbar(), 12, "");
    }

    private static CompletableFuture<MotorAction> sendMotorRequest(
            String endpointUrl,
            String model,
            int timeoutSeconds,
            String botName,
            String observation,
            double temperature
    ) {
        JsonObject payload = new JsonObject();
        payload.addProperty("model", model);
        payload.addProperty("stream", false);
        payload.addProperty("think", false);
        payload.addProperty("keep_alive", "30m");

        JsonArray messages = new JsonArray();
        JsonObject sys = new JsonObject();
        sys.addProperty("role", "system");
        sys.addProperty("content", PURE_AI_SYSTEM_PROMPT + "\nAgent=" + botName);
        messages.add(sys);

        JsonObject usr = new JsonObject();
        usr.addProperty("role", "user");
        usr.addProperty("content", observation);
        messages.add(usr);
        payload.add("messages", messages);

        if (BotConfig.USE_JSON_SCHEMA.get()) {
            payload.add("format", JsonParser.parseString(MOTOR_SCHEMA_JSON));
        }

        JsonObject opts = new JsonObject();
        opts.addProperty("temperature", temperature);
        opts.addProperty("num_predict", 180);
        opts.addProperty("num_ctx", Math.min(2048, BotConfig.OLLAMA_NUM_CTX.get()));
        payload.add("options", opts);

        HttpRequest req;
        try {
            req = HttpRequest.newBuilder()
                    .uri(URI.create(endpointUrl))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                    .build();
        } catch (IllegalArgumentException badUri) {
            return CompletableFuture.completedFuture(null);
        }

        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                .thenApply(resp -> {
                    if (resp.statusCode() != 200) {
                        LOG.debug("PureAI HTTP {} from {} (model={})", resp.statusCode(), endpointUrl, model);
                        return null;
                    }
                    return parseMotorAction(resp.body());
                })
                .exceptionally(ex -> {
                    LOG.debug("PureAI endpoint {} unreachable: {}", endpointUrl, ex.getMessage());
                    return null;
                });
    }

    public static MotorAction parseMotorAction(String ollamaBody) {
        try {
            JsonObject root = JsonParser.parseString(ollamaBody).getAsJsonObject();
            String content = root.has("message")
                    ? root.getAsJsonObject("message").get("content").getAsString()
                    : ollamaBody;
            content = OllamaAgent.sanitizeModelJson(content);
            JsonObject o = JsonParser.parseString(content).getAsJsonObject();
            int fwd = clampInt(getInt(o, "forward", 0), -1, 1);
            int strafe = clampInt(getInt(o, "strafe", 0), -1, 1);
            float dyaw = Mth.clamp(getFloat(o, "dyaw", 0f), -90f, 90f);
            float dpitch = Mth.clamp(getFloat(o, "dpitch", 0f), -45f, 45f);
            boolean jump = getBool(o, "jump", false);
            boolean sneak = getBool(o, "sneak", false);
            boolean sprint = getBool(o, "sprint", false) && !sneak;
            boolean attack = getBool(o, "attack", false);
            boolean use = getBool(o, "use", false);
            if (sprint && fwd == 0 && strafe == 0 && !attack && !use) {
                fwd = 1; // Honor explicit sprint intent when forward defaulted to 0
            }
            int hotbar = clampInt(getInt(o, "hotbar", 0), 0, 8);
            int dur = clampInt(getInt(o, "duration_ticks", 10), 4, 20);
            String say = o.has("say") && o.get("say").isJsonPrimitive() ? o.get("say").getAsString() : "";
            return new MotorAction(fwd, strafe, dyaw, dpitch, jump, sneak, sprint, attack, use, hotbar, dur, say);
        } catch (Exception e) {
            return null;
        }
    }

    /** Clean stochastic exploratory motor step when Ollama is offline so overnight tests never stall. */
    public static MotorAction safeExploratoryMotor() {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        float dyaw = (rng.nextFloat() - 0.5f) * 50f;
        int fwd = rng.nextInt(10) < 7 ? 1 : 0;
        boolean jump = rng.nextInt(10) < 2;
        boolean attack = rng.nextInt(10) < 4;
        return new MotorAction(fwd, 0, dyaw, 0f, jump, false, false, attack, false, 0, 10, "");
    }

    /**
     * Executes ONE tick of raw motor physics directly on FakePlayer (zero A* / scripted pathing).
     * Strictly checks level.isLoaded(...) before every block query so it NEVER triggers sync chunk gen.
     */
    public static void tickRawMotor(
            ServerLevel level,
            FakePlayer bot,
            PureAiState state,
            boolean overnightArenaClamp
    ) {
        MotorAction act = state.activeAction;
        if (act == null || state.ticksRemaining <= 0) return;

        int denom = Math.max(1, state.totalChunkTicks);
        float newYaw = Mth.wrapDegrees(bot.getYRot() + (act.dyaw() / denom));
        float newPitch = Mth.clamp(bot.getXRot() + (act.dpitch() / denom), -85f, 85f);
        bot.setYRot(newYaw);
        bot.setYHeadRot(newYaw);
        bot.setXRot(newPitch);
        bot.getInventory().selected = clampInt(act.hotbar(), 0, 8);
        bot.setShiftKeyDown(act.sneak());
        bot.setSprinting(act.sprint() && act.forward() > 0 && !act.sneak());

        // Compute horizontal displacement from raw forward/strafe relative to facing yaw
        double speed = act.sneak() ? 0.09 : (act.sprint() ? 0.27 : 0.20);
        double yawRad = Math.toRadians(newYaw);
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -fwdZ;
        double rightZ = fwdX;
        double vx = (fwdX * act.forward() + rightX * act.strafe());
        double vz = (fwdZ * act.forward() + rightZ * act.strafe());
        double len = Math.sqrt(vx * vx + vz * vz);
        if (len > 1e-4) {
            vx = (vx / len) * speed;
            vz = (vz / len) * speed;
        }

        double curX = bot.getX();
        double curY = bot.getY();
        double curZ = bot.getZ();

        // Auto-unbury: if bot's feet or head are embedded inside a solid block, lift cleanly to nearest open surface (up to 32 blocks)
        BlockPos curFeet = BlockPos.containing(curX, curY + 0.05, curZ);
        BlockPos curHead = curFeet.above();
        if (level.isLoaded(curFeet) && level.isLoaded(curHead)
                && (level.getBlockState(curFeet).blocksMotion() || level.getBlockState(curHead).blocksMotion())) {
            BlockPos rescued = findSafeUnburyPos(level, curFeet);
            if (rescued != null) {
                curX = rescued.getX() + 0.5;
                curY = rescued.getY();
                curZ = rescued.getZ() + 0.5;
                bot.moveTo(curX, curY, curZ, newYaw, newPitch);
            }
        }

        double nextX = curX + vx;
        double nextY = curY;
        double nextZ = curZ + vz;

        // Keep overnight bots safely within loaded arena radius around their anchor origin
        if (overnightArenaClamp && state.anchorOrigin != null) {
            int maxR = BotConfig.OVERNIGHT_ARENA_RADIUS.get();
            double ox = nextX - (state.anchorOrigin.getX() + 0.5);
            double oz = nextZ - (state.anchorOrigin.getZ() + 0.5);
            if (ox * ox + oz * oz > (double) maxR * maxR) {
                nextX = curX;
                nextZ = curZ;
                bot.setYRot(Mth.wrapDegrees(newYaw + 35f));
            }
        }

        BlockPos destFeet = BlockPos.containing(nextX, curY + 0.05, nextZ);
        BlockPos destHead = destFeet.above();
        if (level.isLoaded(destFeet) && level.isLoaded(destHead)) {
            boolean feetBlocked = level.getBlockState(destFeet).blocksMotion();
            boolean headBlocked = level.getBlockState(destHead).blocksMotion();
            if (feetBlocked) {
                // Allow 1-block jump/step-up when jumping and headroom is clear
                BlockPos upFeet = destFeet.above();
                BlockPos upHead = upFeet.above();
                if (act.jump() && level.isLoaded(upHead)
                        && !level.getBlockState(upFeet).blocksMotion()
                        && !level.getBlockState(upHead).blocksMotion()) {
                    nextY = Math.floor(curY) + 1.0;
                } else {
                    nextX = curX;
                    nextZ = curZ;
                }
            } else if (headBlocked) {
                nextX = curX;
                nextZ = curZ;
            }
        } else {
            // Never walk into unloaded chunks!
            nextX = curX;
            nextZ = curZ;
        }

        // Simple gravity (fall down at most 0.45 blocks/tick if air below and loaded)
        BlockPos below = BlockPos.containing(nextX, nextY - 0.1, nextZ);
        boolean onGround = true;
        if (level.isLoaded(below)) {
            BlockState belowSt = level.getBlockState(below);
            if (!belowSt.blocksMotion()) {
                nextY = Math.max(level.getMinBuildHeight() + 2, nextY - 0.40);
                onGround = false;
            } else {
                nextY = Math.max(nextY, below.getY() + 1.0);
            }
        }
        bot.moveTo(nextX, nextY, nextZ, newYaw, newPitch);
        bot.setOnGround(onGround);

        // Pick up nearby dropped items within 2.2 blocks (realistic Minecraft pickup magnet)
        AABB pickupBox = bot.getBoundingBox().inflate(1.6, 1.0, 1.6);
        for (ItemEntity ie : level.getEntitiesOfClass(ItemEntity.class, pickupBox, Entity::isAlive)) {
            ItemStack st = ie.getItem();
            if (!st.isEmpty() && bot.getInventory().add(st.copy())) {
                ie.discard();
            }
        }

        // Execute discrete attack / use actions on the first tick of the chunk (or mid-chunk)
        if (state.ticksRemaining == state.totalChunkTicks) {
            if (act.attack()) {
                state.chunkAttemptedAction = true;
                state.pendingSwingBroadcast = true;
                if (performRawAttack(level, bot)) {
                    state.chunkActionSucceeded = true;
                }
            }
            if (act.use()) {
                state.chunkAttemptedAction = true;
                if (performRawUse(level, bot)) {
                    state.chunkActionSucceeded = true;
                }
            }
        }

        state.ticksRemaining--;
    }

    /** Finds nearest 2-tall open air pocket above curFeet (straight up 1..32, then 5x5 spiral up to +32) without loading chunks. */
    public static BlockPos findSafeUnburyPos(ServerLevel level, BlockPos origin) {
        if (level == null || origin == null) return null;
        for (int up = 1; up <= 32; up++) {
            BlockPos cand = origin.above(up);
            BlockPos candHead = cand.above();
            if (level.isLoaded(candHead)
                    && !level.getBlockState(cand).blocksMotion()
                    && !level.getBlockState(candHead).blocksMotion()) {
                return cand;
            }
        }
        for (int r = 1; r <= 2; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    for (int up = 0; up <= 32; up++) {
                        BlockPos cand = origin.offset(dx, up, dz);
                        BlockPos candHead = cand.above();
                        if (level.isLoaded(candHead)
                                && !level.getBlockState(cand).blocksMotion()
                                && !level.getBlockState(candHead).blocksMotion()) {
                            return cand;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static boolean performRawAttack(ServerLevel level, FakePlayer bot) {
        bot.swing(InteractionHand.MAIN_HAND);
        // 1a. Deflect incoming fireballs / attackable projectiles within 4.5 blocks in front!
        Vec3 eye = bot.getEyePosition();
        Vec3 look = bot.getLookAngle();
        AABB projBox = bot.getBoundingBox().expandTowards(look.scale(4.5)).inflate(1.2);
        for (Projectile proj : level.getEntitiesOfClass(Projectile.class, projBox, e -> e.isAlive() && e.getOwner() != bot)) {
            Vec3 to = proj.position().subtract(eye).normalize();
            if (to.dot(look) > 0.45) {
                bot.attack(proj);
                return true;
            }
        }

        // 1b. Check living entity in front within 3.5 blocks
        AABB reachBox = bot.getBoundingBox().expandTowards(look.scale(3.5)).inflate(1.0);
        LivingEntity bestMob = null;
        double bestDist = Double.MAX_VALUE;
        for (LivingEntity le : level.getEntitiesOfClass(LivingEntity.class, reachBox, e -> e != bot && e.isAlive())) {
            Vec3 to = le.getEyePosition().subtract(eye).normalize();
            if (to.dot(look) > 0.55) {
                double d = le.distanceToSqr(bot);
                if (d < bestDist) {
                    bestDist = d;
                    bestMob = le;
                }
            }
        }
        if (bestMob != null) {
            bot.attack(bestMob);
            return true;
        }

        // 2. Otherwise mine targeted breakable block within 4.5 blocks (loaded chunks only)
        Vec3 end = eye.add(look.scale(4.5));
        if (!level.isLoaded(BlockPos.containing(end))) return false;
        HitResult hr = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, bot));
        if (hr instanceof BlockHitResult bhr && hr.getType() == HitResult.Type.BLOCK) {
            BlockPos bp = bhr.getBlockPos();
            if (!level.isLoaded(bp)) return false;
            BlockState bs = level.getBlockState(bp);
            float hardness = bs.getDestroySpeed(level, bp);
            if (!bs.isAir() && hardness >= 0.0f && hardness <= 25.0f) {
                // Collect realistic drops straight into inventory or world
                var drops = net.minecraft.world.level.block.Block.getDrops(bs, level, bp, level.getBlockEntity(bp), bot, bot.getMainHandItem());
                level.destroyBlock(bp, false, bot);
                for (ItemStack drop : drops) {
                    if (!drop.isEmpty() && !bot.getInventory().add(drop.copy())) {
                        net.minecraft.world.level.block.Block.popResource(level, bp, drop);
                    }
                }
                return true;
            }
        }
        return false;
    }

    private static boolean performRawUse(ServerLevel level, FakePlayer bot) {
        ItemStack held = bot.getMainHandItem();
        if (held.isEmpty()) return false;

        // Eat food if hurt or hungry
        FoodProperties food = held.getFoodProperties(bot);
        if (food != null && (bot.getHealth() < bot.getMaxHealth() - 1.0f || bot.getFoodData().needsFood())) {
            bot.heal(Math.max(2.0f, food.nutrition() * 0.5f));
            bot.getFoodData().eat(food);
            held.shrink(1);
            return true;
        }

        // Place block if holding a BlockItem and looking at an adjacent empty loaded space
        if (held.getItem() instanceof BlockItem bi) {
            Vec3 eye = bot.getEyePosition();
            Vec3 end = eye.add(bot.getLookAngle().scale(4.0));
            if (!level.isLoaded(BlockPos.containing(end))) return false;
            HitResult hr = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, bot));
            if (hr instanceof BlockHitResult bhr && hr.getType() == HitResult.Type.BLOCK) {
                BlockPos placePos = bhr.getBlockPos().relative(bhr.getDirection());
                if (level.isLoaded(placePos) && level.getBlockState(placePos).canBeReplaced()
                        && !placePos.equals(bot.blockPosition()) && !placePos.equals(bot.blockPosition().above())) {
                    level.setBlock(placePos, bi.getBlock().defaultBlockState(), 3);
                    held.shrink(1);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Infers a rough raw motor action JSON from a human player's delta between two snapshots
     * for anonymized imitation-learning demonstrations.
     */
    public static String inferHumanMotorJson(
            ReplayRecorder.StateSnapshot before,
            ReplayRecorder.StateSnapshot after,
            float yaw,
            float pitch,
            int hotbar,
            int durationTicks
    ) {
        double dx = after.x() - before.x();
        double dy = after.y() - before.y();
        double dz = after.z() - before.z();
        double yawRad = Math.toRadians(yaw);
        double fwdDot = dx * (-Math.sin(yawRad)) + dz * Math.cos(yawRad);
        double rightDot = dx * (-Math.cos(yawRad)) + dz * (-Math.sin(yawRad));
        int fwd = fwdDot > 0.35 ? 1 : (fwdDot < -0.35 ? -1 : 0);
        int strafe = rightDot > 0.35 ? 1 : (rightDot < -0.35 ? -1 : 0);
        boolean jump = dy > 0.45;
        boolean sprint = (dx * dx + dz * dz) > (durationTicks * 0.23) * (durationTicks * 0.23);
        boolean gained = after.inventoryCounts().size() > before.inventoryCounts().size()
                || after.inventoryCounts().values().stream().mapToInt(Integer::intValue).sum()
                   > before.inventoryCounts().values().stream().mapToInt(Integer::intValue).sum();
        MotorAction inferred = new MotorAction(fwd, strafe, 0f, 0f, jump, false, sprint, gained, false,
                clampInt(hotbar, 0, 8), clampInt(durationTicks, 4, 20), "");
        return inferred.toCompactJson();
    }

    private static int getInt(JsonObject o, String k, int def) {
        return (o.has(k) && o.get(k).isJsonPrimitive()) ? o.get(k).getAsInt() : def;
    }

    private static float getFloat(JsonObject o, String k, float def) {
        return (o.has(k) && o.get(k).isJsonPrimitive()) ? o.get(k).getAsFloat() : def;
    }

    private static boolean getBool(JsonObject o, String k, boolean def) {
        return (o.has(k) && o.get(k).isJsonPrimitive()) ? o.get(k).getAsBoolean() : def;
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
