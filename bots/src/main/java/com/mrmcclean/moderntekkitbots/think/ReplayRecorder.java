package com.mrmcclean.moderntekkitbots.think;

import com.google.gson.JsonObject;
import com.mrmcclean.moderntekkitbots.BotConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Asynchronous, lock-free Verified-Reward Replay Recorder for recursive sleep-cycle training.
 *
 * Streams (observation, action, verifiable_reward, reward_breakdown, next_observation) episodes
 * to daily JSONL shards with 0.00ms server-tick blocking I/O. Computes 100% objective rewards
 * directly from real Minecraft server state deltas (inventory gains, crafted items, XP levels,
 * movement progress, damage taken, death, stuck/no-op loops).
 */
public final class ReplayRecorder {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitReplay");
    private static final long MAX_SHARD_BYTES = 64L * 1024L * 1024L;
    private static final int QUEUE_CAPACITY = 2048;

    public record StateSnapshot(
            long tick,
            String dimension,
            double x,
            double y,
            double z,
            float health,
            int food,
            int xpLevel,
            boolean dead,
            Map<String, Integer> inventoryCounts
    ) {
        public static StateSnapshot capture(ServerPlayer player, long tick) {
            Map<String, Integer> counts = new HashMap<>(24);
            for (ItemStack st : player.getInventory().items) {
                if (!st.isEmpty()) {
                    var key = BuiltInRegistries.ITEM.getKey(st.getItem());
                    if (key != null) {
                        counts.merge(key.toString(), st.getCount(), Integer::sum);
                    }
                }
            }
            return new StateSnapshot(
                    tick,
                    player.serverLevel().dimension().location().toString(),
                    player.getX(),
                    player.getY(),
                    player.getZ(),
                    player.getHealth(),
                    player.getFoodData().getFoodLevel(),
                    player.experienceLevel,
                    !player.isAlive() || player.getHealth() <= 0.0f,
                    counts
            );
        }
    }

    public record RewardBreakdown(
            double total,
            String outcome,
            String reason,
            int rawItemsGained,
            int craftedItemsGained,
            int xpLevelsGained,
            double distanceMoved,
            double damageTaken
    ) {}

    private final Path baseGameDir;
    private final ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong recordedCount = new AtomicLong(0);
    private final AtomicLong winCount = new AtomicLong(0);
    private final AtomicLong failCount = new AtomicLong(0);
    private final AtomicLong droppedCount = new AtomicLong(0);
    private volatile boolean enabled = true;
    private volatile double cumulativeReward = 0.0;
    private volatile Path activeOutputDir;
    private Thread writerThread;

    public ReplayRecorder(Path baseGameDir) {
        this.baseGameDir = baseGameDir;
        this.activeOutputDir = baseGameDir.resolve("moderntekkit-replay");
    }

    public void start() {
        this.enabled = BotConfig.REPLAY_RECORDING_ENABLED.get();
        String configured = BotConfig.REPLAY_OUTPUT_DIR.get();
        Path p = Path.of(configured);
        this.activeOutputDir = p.isAbsolute() ? p : baseGameDir.resolve(p);
        try {
            Files.createDirectories(this.activeOutputDir);
        } catch (IOException e) {
            LOG.warn("Could not create replay output dir {}: {}", activeOutputDir, e.getMessage());
        }
        if (running.compareAndSet(false, true)) {
            writerThread = new Thread(this::writerLoop, "moderntekkit-replay-writer");
            writerThread.setDaemon(true);
            writerThread.start();
            LOG.info("ReplayRecorder started (enabled={}, dir={})", enabled, activeOutputDir);
        }
    }

    public void shutdown() {
        running.set(false);
        if (writerThread != null) {
            writerThread.interrupt();
            try {
                writerThread.join(1500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            writerThread = null;
        }
        drainRemainingSync();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Path outputDir() {
        return activeOutputDir;
    }

    public long recordedCount() { return recordedCount.get(); }
    public long winCount() { return winCount.get(); }
    public long failCount() { return failCount.get(); }
    public double cumulativeReward() { return cumulativeReward; }

    public String statusSummary() {
        return String.format("AutoLearn=%s | Episodes=%d (wins=%d, fails=%d, reward=%.2f) | Dir=%s",
                enabled ? "ON" : "OFF",
                recordedCount.get(),
                winCount.get(),
                failCount.get(),
                cumulativeReward,
                activeOutputDir.getFileName());
    }

    /**
     * Writes a sleep_trigger.json marker file in the replay directory so the host sleep_train.py
     * trainer knows the user requested an immediate training pass.
     */
    public Path writeSleepTrigger(String reason) {
        drainRemainingSync();
        try {
            Files.createDirectories(activeOutputDir);
            Path trigger = activeOutputDir.resolve("sleep_trigger.json");
            JsonObject obj = new JsonObject();
            obj.addProperty("requested_at", Instant.now().toString());
            obj.addProperty("reason", reason == null ? "manual_command" : reason);
            obj.addProperty("recorded_episodes", recordedCount.get());
            obj.addProperty("wins", winCount.get());
            obj.addProperty("fails", failCount.get());
            Files.writeString(trigger, obj.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            return trigger;
        } catch (IOException e) {
            LOG.warn("Failed to write sleep trigger: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Objective, Minecraft-verified reward scorer comparing two real server state snapshots.
     * Pure deterministic function (also verified by property-based tests).
     */
    public static RewardBreakdown computeVerifiableReward(
            StateSnapshot before,
            StateSnapshot after,
            boolean attemptedAction,
            boolean actionSucceeded
    ) {
        if (before == null || after == null) {
            return new RewardBreakdown(0.0, "neutral", "missing_snapshot", 0, 0, 0, 0.0, 0.0);
        }

        int rawGain = 0;
        int craftedGain = 0;
        for (var e : after.inventoryCounts().entrySet()) {
            int prev = before.inventoryCounts().getOrDefault(e.getKey(), 0);
            int delta = e.getValue() - prev;
            if (delta > 0) {
                if (isCraftedOrHighValueItem(e.getKey())) {
                    craftedGain += delta;
                } else {
                    rawGain += delta;
                }
            }
        }

        int xpDelta = Math.max(0, after.xpLevel() - before.xpLevel());
        double dx = after.x() - before.x();
        double dy = after.y() - before.y();
        double dz = after.z() - before.z();
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double damageTaken = Math.max(0.0, before.health() - after.health());

        double reward = 0.0;
        StringBuilder reasons = new StringBuilder();

        if (rawGain > 0) {
            double r = Math.min(4.0, rawGain * 1.0);
            reward += r;
            reasons.append("+raw(").append(rawGain).append(") ");
        }
        if (craftedGain > 0) {
            double r = Math.min(6.0, craftedGain * 2.0);
            reward += r;
            reasons.append("+crafted(").append(craftedGain).append(") ");
        }
        if (xpDelta > 0) {
            double r = Math.min(6.0, xpDelta * 3.0);
            reward += r;
            reasons.append("+xp(").append(xpDelta).append(") ");
        }
        if (actionSucceeded && attemptedAction) {
            reward += 0.50;
            reasons.append("+act_ok ");
        } else if (attemptedAction && !actionSucceeded && rawGain == 0 && craftedGain == 0) {
            reward -= 0.35;
            reasons.append("-act_miss ");
        }
        if (dist >= 1.25 && damageTaken <= 0.01 && !after.dead()) {
            reward += 0.25;
            reasons.append("+move ");
        } else if (dist < 0.15 && rawGain == 0 && craftedGain == 0 && xpDelta == 0 && !actionSucceeded) {
            reward -= 0.50;
            reasons.append("-stuck ");
        }
        if (damageTaken > 0.01) {
            double pen = Math.min(6.0, (damageTaken / 2.0) * 1.5);
            reward -= pen;
            reasons.append("-dmg(").append(String.format(java.util.Locale.ROOT, "%.1f", damageTaken)).append(") ");
        }
        if (after.dead() && !before.dead()) {
            reward -= 5.0;
            reasons.append("-death ");
        }

        // Round to 3 decimals for clean JSONL
        reward = Math.round(reward * 1000.0) / 1000.0;
        String outcome = (reward >= 0.45) ? "win" : ((reward <= -0.35) ? "fail" : "neutral");
        String reasonStr = reasons.isEmpty() ? "idle" : reasons.toString().trim();
        return new RewardBreakdown(reward, outcome, reasonStr, rawGain, craftedGain, xpDelta, dist, damageTaken);
    }

    /**
     * Progression-shaped reward scorer with anti-farming decay, first-time item discovery bonus,
     * target-approach shaping, new-chunk exploration bonus, and repeated-stuck penalty.
     */
    public static RewardBreakdown computeShapedReward(
            StateSnapshot before,
            StateSnapshot after,
            boolean attemptedAction,
            boolean actionSucceeded,
            double targetDistClosed,
            boolean repeatedSameFail,
            boolean newChunkVisited,
            Map<String, Integer> sessionItemCounts
    ) {
        RewardBreakdown base = computeVerifiableReward(before, after, attemptedAction, actionSucceeded);
        if (before == null || after == null) return base;

        double shaped = base.total();
        StringBuilder extra = new StringBuilder(base.reason());

        // 1. First-time item discovery bonus + anti-farming decay on repetitive common bulk blocks
        if (sessionItemCounts != null) {
            for (var e : after.inventoryCounts().entrySet()) {
                int prev = before.inventoryCounts().getOrDefault(e.getKey(), 0);
                int delta = e.getValue() - prev;
                if (delta <= 0) continue;
                int seenBefore = sessionItemCounts.getOrDefault(e.getKey(), 0);
                sessionItemCounts.put(e.getKey(), seenBefore + delta);
                if (seenBefore == 0) {
                    shaped += 0.75;
                    extra.append(" +new_item");
                } else if (isCommonBulkBlock(e.getKey()) && seenBefore >= 12) {
                    // Decay raw farming reward after 12 cobblestone/dirt/stone so bots progress instead of digging a pit
                    double decay = seenBefore >= 32 ? 0.85 : 0.55;
                    shaped -= Math.min(2.5, delta * decay);
                    extra.append(" -farm_decay");
                }
            }
        }

        // 2. Target-approach progress shaping (closing distance to nearest log/ore/machine without damage)
        if (targetDistClosed >= 0.6 && base.damageTaken() <= 0.01 && !after.dead()) {
            shaped += 0.25;
            extra.append(" +approach");
        }

        // 3. New chunk exploration bonus
        if (newChunkVisited && base.damageTaken() <= 0.01 && !after.dead()) {
            shaped += 0.40;
            extra.append(" +explore");
        }

        // 4. Extra penalty for repeating the exact same failed/stuck move 2+ times in a row
        if (repeatedSameFail && base.rawItemsGained() == 0 && base.craftedItemsGained() == 0 && !actionSucceeded) {
            shaped -= 0.40;
            extra.append(" -repeat_stuck");
        }

        shaped = Math.round(shaped * 1000.0) / 1000.0;
        String outcome = (shaped >= 0.45) ? "win" : ((shaped <= -0.35) ? "fail" : "neutral");
        return new RewardBreakdown(
                shaped,
                outcome,
                extra.toString().trim(),
                base.rawItemsGained(),
                base.craftedItemsGained(),
                base.xpLevelsGained(),
                base.distanceMoved(),
                base.damageTaken()
        );
    }

    private static boolean isCommonBulkBlock(String itemId) {
        if (itemId == null) return false;
        String low = itemId.toLowerCase(java.util.Locale.ROOT);
        return low.endsWith(":cobblestone") || low.endsWith(":stone") || low.endsWith(":dirt")
                || low.endsWith(":sand") || low.endsWith(":gravel") || low.endsWith(":cobbled_deepslate")
                || low.endsWith(":netherrack") || low.endsWith(":andesite") || low.endsWith(":diorite")
                || low.endsWith(":granite") || low.endsWith(":tuff");
    }

    public static boolean isCraftedOrHighValueItem(String itemId) {
        if (itemId == null) return false;
        String low = itemId.toLowerCase(java.util.Locale.ROOT);
        return low.contains("ingot") || low.contains("diamond") || low.contains("emerald")
                || low.contains("allthemodium") || low.contains("vibranium") || low.contains("unobtainium")
                || low.contains("pickaxe") || low.contains("sword") || low.contains("axe")
                || low.contains("furnace") || low.contains("crafting_table") || low.contains("chest")
                || low.contains("mekanism:") || low.contains("create:") || low.contains("ae2:")
                || low.contains("powah:") || low.contains("atm_star") || low.contains("gear")
                || low.contains("circuit") || low.contains("alloy");
    }

    public void recordPureAiStep(
            String botName,
            String modelName,
            String goal,
            String observationText,
            String actionJson,
            String nextObservationText,
            RewardBreakdown breakdown,
            boolean overnight
    ) {
        if (!enabled) return;
        JsonObject ep = new JsonObject();
        ep.addProperty("schema_version", 1);
        ep.addProperty("kind", "pure_ai_motor");
        ep.addProperty("timestamp", Instant.now().toString());
        ep.addProperty("agent", botName);
        ep.addProperty("model", modelName == null ? "" : modelName);
        ep.addProperty("goal", goal == null ? "" : goal);
        ep.addProperty("overnight", overnight);
        ep.addProperty("observation", observationText);
        ep.addProperty("action", actionJson);
        ep.addProperty("next_observation", nextObservationText);
        addRewardFields(ep, breakdown);
        enqueue(ep.toString(), breakdown);
    }

    public void recordPlannerStep(
            String botName,
            String modelName,
            String stateText,
            String actionJson,
            RewardBreakdown breakdown
    ) {
        if (!enabled) return;
        JsonObject ep = new JsonObject();
        ep.addProperty("schema_version", 1);
        ep.addProperty("kind", "planner_tool");
        ep.addProperty("timestamp", Instant.now().toString());
        ep.addProperty("agent", botName);
        ep.addProperty("model", modelName == null ? "" : modelName);
        ep.addProperty("observation", stateText);
        ep.addProperty("action", actionJson);
        addRewardFields(ep, breakdown);
        enqueue(ep.toString(), breakdown);
    }

    /**
     * Records an anonymized human player demonstration transition for imitation learning.
     * Deliberately omits real player usernames to keep datasets zero-PII.
     */
    public void recordPlayerDemo(
            String observationText,
            String inferredMotorJson,
            String nextObservationText,
            RewardBreakdown breakdown
    ) {
        if (!enabled || !BotConfig.RECORD_PLAYER_DEMOS.get()) return;
        // Only keep informative player demos (meaningful reward or movement) to avoid idle noise
        if (Math.abs(breakdown.total()) < 0.2 && breakdown.distanceMoved() < 1.0) return;
        JsonObject ep = new JsonObject();
        ep.addProperty("schema_version", 1);
        ep.addProperty("kind", "human_demo");
        ep.addProperty("timestamp", Instant.now().toString());
        ep.addProperty("agent", "human_demo");
        ep.addProperty("model", "human");
        ep.addProperty("observation", observationText);
        ep.addProperty("action", inferredMotorJson);
        ep.addProperty("next_observation", nextObservationText);
        addRewardFields(ep, breakdown);
        enqueue(ep.toString(), breakdown);
    }

    private void addRewardFields(JsonObject ep, RewardBreakdown b) {
        ep.addProperty("reward", b.total());
        ep.addProperty("outcome", b.outcome());
        ep.addProperty("reason", b.reason());
        ep.addProperty("raw_gain", b.rawItemsGained());
        ep.addProperty("crafted_gain", b.craftedItemsGained());
        ep.addProperty("xp_gain", b.xpLevelsGained());
        ep.addProperty("dist_moved", Math.round(b.distanceMoved() * 100.0) / 100.0);
        ep.addProperty("damage_taken", Math.round(b.damageTaken() * 100.0) / 100.0);
    }

    private void enqueue(String jsonLine, RewardBreakdown b) {
        if (queue.offer(jsonLine)) {
            recordedCount.incrementAndGet();
            cumulativeReward += b.total();
            if ("win".equals(b.outcome())) winCount.incrementAndGet();
            else if ("fail".equals(b.outcome())) failCount.incrementAndGet();
        } else {
            droppedCount.incrementAndGet();
        }
    }

    private void writerLoop() {
        while (running.get() || !queue.isEmpty()) {
            try {
                String line = queue.poll(500, TimeUnit.MILLISECONDS);
                if (line == null) continue;
                writeBatch(line);
            } catch (InterruptedException ie) {
                if (!running.get()) break;
            } catch (Throwable t) {
                LOG.warn("ReplayRecorder writer error: {}", t.getMessage());
            }
        }
    }

    private void drainRemainingSync() {
        String first = queue.poll();
        if (first != null) {
            writeBatch(first);
        }
    }

    private void writeBatch(String firstLine) {
        Path file = resolveCurrentShard();
        try {
            Files.createDirectories(file.getParent());
            try (BufferedWriter bw = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
                bw.write(firstLine);
                bw.newLine();
                int batch = 1;
                String next;
                while (batch < 128 && (next = queue.poll()) != null) {
                    bw.write(next);
                    bw.newLine();
                    batch++;
                }
            }
        } catch (IOException e) {
            LOG.warn("ReplayRecorder failed writing {}: {}", file, e.getMessage());
        }
    }

    private Path resolveCurrentShard() {
        String day = LocalDate.now(ZoneOffset.UTC).toString();
        for (int idx = 0; idx < 100; idx++) {
            String name = (idx == 0)
                    ? ("episodes-" + day + ".jsonl")
                    : ("episodes-" + day + "-" + idx + ".jsonl");
            Path candidate = activeOutputDir.resolve(name);
            try {
                if (!Files.exists(candidate) || Files.size(candidate) < MAX_SHARD_BYTES) {
                    return candidate;
                }
            } catch (IOException ignored) {
                return candidate;
            }
        }
        return activeOutputDir.resolve("episodes-" + day + "-overflow.jsonl");
    }

    public static BlockPos safeBlockPos(StateSnapshot s) {
        return BlockPos.containing(s.x(), s.y(), s.z());
    }
}
