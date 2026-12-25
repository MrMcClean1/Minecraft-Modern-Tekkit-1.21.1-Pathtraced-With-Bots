package com.mrmcclean.moderntekkitbots;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mrmcclean.moderntekkitbots.betasurvival.BetaRulesPayload;
import com.mrmcclean.moderntekkitbots.betasurvival.BetaSurvival;
import com.mrmcclean.moderntekkitbots.entity.CompanionManager;
import com.mrmcclean.moderntekkitbots.ffi.RustCore;
import com.mrmcclean.moderntekkitbots.museum.HistoryMuseum;
import com.mrmcclean.moderntekkitbots.net.BotPositionsPayload;
import com.mrmcclean.moderntekkitbots.net.PackActionPayload;
import com.mrmcclean.moderntekkitbots.packoptions.*;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Modern Tekkit Bots & Pack Features (1.21.1 NeoForge):
 * - Rust FFM native core (3D A*, 40k-recipe DAG + EMC, episodic memory, voice DSP)
 * - Universal NeoForge Capabilities Machine Doctor 2.0 + Ollama JSON Schema agent
 * - Beta Survival with independent hunger, sprint, and combat toggles
 * - Timber, Death Chest, World Amounts, Held Light, Essentials, Factions, Goals, & 6-Era History Museum
 */
@Mod(ModernTekkitBots.MOD_ID)
public final class ModernTekkitBots {
    public static final String MOD_ID = "moderntekkitbots";
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitBots");

    private static volatile net.minecraft.server.MinecraftServer activeServer;
    private static volatile com.mrmcclean.moderntekkitbots.voice.VoiceChatBridge activeVoiceBridge;

    private final CompanionManager manager;
    private int goalCheckTick = 0;

    public static void onVoicePcm48k(java.util.UUID playerId, short[] pcm48k) {
        var vb = activeVoiceBridge;
        if (vb != null) {
            vb.onPlayerPcm48k(playerId, pcm48k);
        }
    }

    public ModernTekkitBots(IEventBus modBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.COMMON, BotConfig.SPEC);
        RustCore.init(FMLPaths.GAMEDIR.get());
        this.manager = new CompanionManager(FMLPaths.CONFIGDIR.get(), FMLPaths.GAMEDIR.get());
        PackGoals.init(FMLPaths.CONFIGDIR.get());

        modBus.addListener(this::onCommonSetup);
        modBus.addListener(this::onRegisterPayloads);

        // Server & common event listeners
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onServerTick);
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerChat);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedOut);

        // Beta Survival (independent hunger / sprint / combat)
        NeoForge.EVENT_BUS.addListener(BetaSurvival::onPlayerLogin);
        NeoForge.EVENT_BUS.addListener(BetaSurvival::onServerTick);
        NeoForge.EVENT_BUS.addListener(BetaSurvival::onPlayerTick);
        NeoForge.EVENT_BUS.addListener(BetaSurvival::onFinishEat);
        NeoForge.EVENT_BUS.addListener(BetaSurvival::onCriticalHit);
        NeoForge.EVENT_BUS.addListener(BetaSurvival::onKnockback);

        // Pack Options & QoL
        NeoForge.EVENT_BUS.addListener(Timber::onBlockBreak);
        NeoForge.EVENT_BUS.addListener(DeathChest::onLivingDrops);
        NeoForge.EVENT_BUS.addListener(WorldAmounts::onBlockDrops);
        NeoForge.EVENT_BUS.addListener(WorldAmounts::onLivingDrops);
        NeoForge.EVENT_BUS.addListener(WorldAmounts::onRightClickBlock);
        NeoForge.EVENT_BUS.addListener(WorldAmounts::onMobSpawnCheck);
        NeoForge.EVENT_BUS.addListener(Essentials::onDeath);
        NeoForge.EVENT_BUS.addListener(Factions::onBlockBreak);

        // Vanilla 1.21.1 Bugfix Backports (121-01..121-07, toggleable via BotConfig.VANILLA_FIXES_ENABLED)
        NeoForge.EVENT_BUS.addListener(VanillaFixes121::onLivingFall);
        NeoForge.EVENT_BUS.addListener(VanillaFixes121::onEnderPearlTeleport);
        NeoForge.EVENT_BUS.addListener(VanillaFixes121::onExplosionDetonate);
        NeoForge.EVENT_BUS.addListener(VanillaFixes121::onLivingIncomingDamage);
        NeoForge.EVENT_BUS.addListener(VanillaFixes121::onLivingChangeTarget);
        NeoForge.EVENT_BUS.addListener(VanillaFixes121::onPlayerXpLevelChange);
        NeoForge.EVENT_BUS.addListener(VanillaFixes121::onEntityTickPost);
        NeoForge.EVENT_BUS.addListener(VanillaFixes121::onEntityTeleport);
        NeoForge.EVENT_BUS.addListener(VanillaFixes121::onEntityTravelDimension);

        LOG.info("ModernTekkitBots initialized ({})", RustCore.status());
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(BetaSurvival::registerGameRules);
    }

    private void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        var reg = event.registrar("1");
        reg.playToClient(BetaRulesPayload.TYPE, BetaRulesPayload.STREAM_CODEC, (payload, ctx) -> {
            ctx.enqueueWork(() -> {
                BetaSurvival.clientNoHunger = payload.noHunger();
                BetaSurvival.clientNoSprint = payload.noSprint();
                BetaSurvival.clientBetaCombat = payload.betaCombat();
            });
        });
        reg.playToClient(BotPositionsPayload.TYPE, BotPositionsPayload.STREAM_CODEC, (payload, ctx) -> {
            ctx.enqueueWork(() -> BotPositionsPayload.applyClient(payload));
        });
        reg.playToServer(PackActionPayload.TYPE, PackActionPayload.STREAM_CODEC, (payload, ctx) -> {
            ctx.enqueueWork(() -> {
                if (ctx.player() instanceof ServerPlayer sp) {
                    handleGuiAction(sp, payload.action(), payload.arg());
                }
            });
        });
    }

    private void handleGuiAction(ServerPlayer sp, String action, String arg) {
        var server = sp.server;
        var ow = server.overworld();
        boolean isOp = sp.hasPermissions(2) || server.isSingleplayer();
        switch (action) {
            case "toggle_nohunger" -> {
                if (!isOp) {
                    PacketDistributor.sendToPlayer(sp, new BetaRulesPayload(BetaSurvival.isNoHunger(ow), BetaSurvival.isNoSprint(ow), BetaSurvival.isBetaCombat(ow)));
                    sp.sendSystemMessage(Component.literal("Requires operator permission to change world rules."));
                    return;
                }
                boolean next = !BetaSurvival.isNoHunger(ow);
                server.getGameRules().getRule(BetaSurvival.RULE_NO_HUNGER).set(next, server);
                PacketDistributor.sendToAllPlayers(new BetaRulesPayload(next, BetaSurvival.isNoSprint(ow), BetaSurvival.isBetaCombat(ow)));
                sp.sendSystemMessage(Component.literal("[BetaSurvival] betaNoHunger=" + next + " (sprint untouched)."));
            }
            case "toggle_nosprint" -> {
                if (!isOp) {
                    PacketDistributor.sendToPlayer(sp, new BetaRulesPayload(BetaSurvival.isNoHunger(ow), BetaSurvival.isNoSprint(ow), BetaSurvival.isBetaCombat(ow)));
                    sp.sendSystemMessage(Component.literal("Requires operator permission to change world rules."));
                    return;
                }
                boolean next = !BetaSurvival.isNoSprint(ow);
                server.getGameRules().getRule(BetaSurvival.RULE_NO_SPRINT).set(next, server);
                PacketDistributor.sendToAllPlayers(new BetaRulesPayload(BetaSurvival.isNoHunger(ow), next, BetaSurvival.isBetaCombat(ow)));
                sp.sendSystemMessage(Component.literal("[BetaSurvival] betaNoSprint=" + next + " (hunger untouched)."));
            }
            case "toggle_betacombat" -> {
                if (!isOp) {
                    PacketDistributor.sendToPlayer(sp, new BetaRulesPayload(BetaSurvival.isNoHunger(ow), BetaSurvival.isNoSprint(ow), BetaSurvival.isBetaCombat(ow)));
                    sp.sendSystemMessage(Component.literal("Requires operator permission to change world rules."));
                    return;
                }
                boolean next = !BetaSurvival.isBetaCombat(ow);
                server.getGameRules().getRule(BetaSurvival.RULE_BETA_COMBAT).set(next, server);
                PacketDistributor.sendToAllPlayers(new BetaRulesPayload(BetaSurvival.isNoHunger(ow), BetaSurvival.isNoSprint(ow), next));
                sp.sendSystemMessage(Component.literal("[BetaSurvival] betaCombat=" + next + "."));
            }
            case "cycle_timber" -> {
                String cur = Timber.getPlayerMode(sp.getUUID());
                String next = "always".equals(cur) ? "sneak" : ("sneak".equals(cur) ? "off" : "always");
                Timber.setPlayerMode(sp.getUUID(), next);
                sp.sendSystemMessage(Component.literal("[Timber] Mode set to: " + next + " (hold Shift in always mode to chop 1 log)"));
            }
            case "toggle_timber_modded" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to change global Timber modded options.")); return; }
                Timber.setModdedTrees(!Timber.isModdedTrees());
                sp.sendSystemMessage(Component.literal(Timber.statusSummary(sp.getUUID())));
            }
            case "toggle_timber_giant" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to change global Timber giant-tree options.")); return; }
                Timber.setGiantTrees(!Timber.isGiantTrees());
                sp.sendSystemMessage(Component.literal(Timber.statusSummary(sp.getUUID())));
            }
            case "toggle_timber_leaves" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to change global Timber leaf clearing.")); return; }
                Timber.setClearLeaves(!Timber.isClearLeaves());
                sp.sendSystemMessage(Component.literal(Timber.statusSummary(sp.getUUID())));
            }
            case "world_preset" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to change world amounts.")); return; }
                sp.sendSystemMessage(Component.literal(WorldAmounts.applyPreset(arg)));
            }
            case "world_set" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to change world amounts.")); return; }
                int colon = arg.indexOf(':');
                if (colon > 0) {
                    try {
                        String k = arg.substring(0, colon);
                        double v = Double.parseDouble(arg.substring(colon + 1));
                        sp.sendSystemMessage(Component.literal(WorldAmounts.set(k, v)));
                    } catch (NumberFormatException ignored) {}
                }
            }
            case "bot_spawn" -> manager.spawn(sp.serverLevel(), arg.isEmpty() ? "Ada" : arg, sp.blockPosition().offset(2, 0, 0), sp.getName().getString());
            case "bot_follow" -> manager.handleChatOrder(sp, "Ada follow me");
            case "bot_doctor" -> sp.sendSystemMessage(Component.literal("[MachineDoctor] " + manager.diagnoseLookedAtMachine(sp)));
            case "bot_status" -> sp.sendSystemMessage(Component.literal(manager.statusSummary()));
            case "bot_spectate_next" -> sp.sendSystemMessage(Component.literal(manager.spectateBot(sp, arg.isEmpty() ? "next" : arg)));
            case "bot_spectate_stop" -> sp.sendSystemMessage(Component.literal(manager.stopSpectating(sp)));
            case "bot_tp" -> sp.sendSystemMessage(Component.literal(manager.teleportToBot(sp, arg)));
            case "toggle_bot_silent" -> {
                boolean next = !manager.isSilentUnlessSpokenTo();
                manager.setSilentUnlessSpokenTo(server, next);
                sp.sendSystemMessage(Component.literal("[Bots] Silent unless spoken to: " + (next ? "ON" : "OFF")));
            }
            case "toggle_bot_tablist" -> {
                boolean next = !manager.isShowBotsInTabList();
                manager.setShowBotsInTabList(server, next);
                sp.sendSystemMessage(Component.literal("[Bots] Show in TAB player list: " + (next ? "ON" : "OFF")));
            }
            case "toggle_bot_minimap" -> {
                boolean next = !manager.isShowBotsOnMinimap();
                manager.setShowBotsOnMinimap(server, next);
                sp.sendSystemMessage(Component.literal("[Bots] Show on JourneyMap minimap: " + (next ? "ON" : "OFF")));
            }
            case "toggle_pure_ai" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to toggle Pure-AI mode.")); return; }
                boolean next = !manager.isPureAiMode();
                manager.setPureAiMode(server, next);
                sp.sendSystemMessage(Component.literal("[PureAI] Raw motor AI mode: " + (next ? "ON (zero A* scripting)" : "OFF (hybrid Rust+LLM)")));
            }
            case "toggle_auto_learn" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to toggle Auto-Learn replay recording.")); return; }
                boolean next = !manager.isAutoLearnEnabled();
                manager.setAutoLearnEnabled(server, next);
                sp.sendSystemMessage(Component.literal("[AutoLearn] Verified replay recording: " + (next ? "ON" : "OFF")));
            }
            case "toggle_overnight_train" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to toggle Overnight Server Training.")); return; }
                boolean next = !manager.isOvernightTrainingEnabled();
                manager.setOvernightTrainingEnabled(server, next);
                sp.sendSystemMessage(Component.literal("[Overnight] 0-player server training: " + (next ? "ON (disable anytime via /bot overnight false)" : "OFF")));
            }
            case "trigger_sleep_train" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to trigger sleep training.")); return; }
                var marker = manager.triggerSleepCycle("gui_button");
                sp.sendSystemMessage(Component.literal(marker != null
                        ? "[SleepTrain] Flushed replay episodes and wrote sleep trigger: " + marker.getFileName()
                        : "[SleepTrain] Could not write sleep trigger file."));
            }
            case "goals" -> sp.sendSystemMessage(Component.literal(PackGoals.summary(sp)));
            case "museum_build" -> {
                if (!isOp) { sp.sendSystemMessage(Component.literal("Requires operator permission to build the museum.")); return; }
                sp.sendSystemMessage(Component.literal("[Museum] " + HistoryMuseum.buildNear(sp)));
            }
            case "sethome" -> sp.sendSystemMessage(Component.literal(Essentials.setHome(sp)));
            case "home" -> sp.sendSystemMessage(Component.literal(Essentials.goHome(sp)));
            case "spawn" -> sp.sendSystemMessage(Component.literal(Essentials.goSpawn(sp)));
            case "back" -> sp.sendSystemMessage(Component.literal(Essentials.goBack(sp)));
            case "sort_container" -> {
                if (BotConfig.INVENTORY_TWEAKS_ENABLED.get()) sp.displayClientMessage(Component.literal(ChestOrganizer.sortOpenContainer(sp)), true);
            }
            case "sort_player" -> {
                if (BotConfig.INVENTORY_TWEAKS_ENABLED.get()) sp.displayClientMessage(Component.literal(ChestOrganizer.sortPlayerInventory(sp)), true);
            }
            case "deposit_matching" -> {
                if (BotConfig.INVENTORY_TWEAKS_ENABLED.get()) sp.displayClientMessage(Component.literal(ChestOrganizer.depositMatching(sp)), true);
            }
            case "restock_container" -> {
                if (BotConfig.INVENTORY_TWEAKS_ENABLED.get()) sp.displayClientMessage(Component.literal(ChestOrganizer.restockFromContainer(sp)), true);
            }
            case "deposit_all" -> {
                if (BotConfig.INVENTORY_TWEAKS_ENABLED.get()) sp.displayClientMessage(Component.literal(ChestOrganizer.depositAll(sp)), true);
            }
            case "organize_chests" -> sp.sendSystemMessage(Component.literal("[Organizer] " + ChestOrganizer.organizeNearbyChests(sp.serverLevel(), sp.blockPosition(), 8)));
            case "clear_death_marks" -> {
                int removed = clearServerJourneyMapDeathWaypoints(sp);
                sendClientClearDeathMarksPulse(sp);
                if (removed > 0) {
                    sp.sendSystemMessage(Component.literal("[ModernTekkit] Purged " + removed + " server JourneyMap death marker(s) for " + sp.getName().getString() + "."));
                }
            }
            default -> {}
        }
    }

    /**
     * Server-side JourneyMap 6.0 death-waypoint cleanup (soft reflection, zero hard dependency).
     * Uses JourneyMap 6.0's official PlayerWaypointData.getRecord(ServerPlayer) -> removeWaypoint(guid) -> saveRecord(rec)
     * so stuck death waypoints in world/data/journeymap/player_waypoints.dat are permanently purged.
     */
    @SuppressWarnings("unchecked")
    private static int clearServerJourneyMapDeathWaypoints(ServerPlayer sp) {
        int removed = 0;
        try {
            Class<?> pwdCls = Class.forName("journeymap.common.nbt.PlayerWaypointData");
            Object pwd = pwdCls.getMethod("getPlayerWaypointData").invoke(null);
            if (pwd == null) return 0;

            // 1. Official JourneyMap 6.0 API: getRecord(ServerPlayer) -> removeWaypoint(guid) -> saveRecord(rec)
            try {
                Object rec = pwdCls.getMethod("getRecord", ServerPlayer.class).invoke(pwd, sp);
                if (rec != null) {
                    Object wpsObj = rec.getClass().getMethod("getWaypoints").invoke(rec);
                    if (wpsObj instanceof java.util.Map<?, ?> wpMap) {
                        java.util.List<String> toRemove = new java.util.ArrayList<>();
                        for (var e : wpMap.entrySet()) {
                            Object wp = e.getValue();
                            if (wp == null) continue;
                            String name = String.valueOf(wp.getClass().getMethod("getName").invoke(wp)).toLowerCase(java.util.Locale.ROOT);
                            String grp = String.valueOf(wp.getClass().getMethod("getGroupId").invoke(wp)).toLowerCase(java.util.Locale.ROOT);
                            if (name.startsWith("death") || grp.contains("death")) {
                                toRemove.add(String.valueOf(e.getKey()));
                            }
                        }
                        var remM = rec.getClass().getMethod("removeWaypoint", String.class);
                        for (String guid : toRemove) {
                            remM.invoke(rec, guid);
                            removed++;
                        }
                        if (!toRemove.isEmpty()) {
                            pwdCls.getMethod("saveRecord", rec.getClass()).invoke(pwd, rec);
                        }
                    }
                }
            } catch (Throwable t) {
                LOG.warn("JourneyMap PlayerWaypointData.getRecord death clear fallback triggered: {}", t.toString());
            }

            // 2. Direct backing-map safety net in case any entry remained in waypointsByPlayer
            try {
                var field = pwdCls.getDeclaredField("waypointsByPlayer");
                field.setAccessible(true);
                Object mapObj = field.get(pwd);
                if (mapObj instanceof java.util.Map<?, ?> byPlayer) {
                    Object innerObj = byPlayer.get(sp.getUUID().toString());
                    if (innerObj instanceof java.util.Map<?, ?> wpMap) {
                        java.util.List<Object> keysToRemove = new java.util.ArrayList<>();
                        for (var e : wpMap.entrySet()) {
                            Object wp = e.getValue();
                            if (wp == null) continue;
                            String name = String.valueOf(wp.getClass().getMethod("getName").invoke(wp)).toLowerCase(java.util.Locale.ROOT);
                            String grp = String.valueOf(wp.getClass().getMethod("getGroupId").invoke(wp)).toLowerCase(java.util.Locale.ROOT);
                            if (name.startsWith("death") || grp.contains("death")) {
                                keysToRemove.add(e.getKey());
                            }
                        }
                        for (Object k : keysToRemove) {
                            wpMap.remove(k);
                            removed++;
                        }
                    }
                }
            } catch (Throwable t) {
                LOG.warn("JourneyMap waypointsByPlayer fallback error: {}", t.toString());
            }

            if (removed > 0) {
                pwdCls.getMethod("setDirty").invoke(pwd);
                sp.server.overworld().getDataStorage().save();
                LOG.info("Purged {} server JourneyMap death waypoint(s) for {}", removed, sp.getName().getString());
            }
        } catch (Throwable t) {
            LOG.warn("JourneyMap server death waypoint clear failed: {}", t.toString());
        }
        return removed;
    }

    private void sendClientClearDeathMarksPulse(ServerPlayer sp) {
        int flags = (manager.isPureAiMode() ? BotPositionsPayload.FLAG_PURE_AI : 0)
                | (manager.isAutoLearnEnabled() ? BotPositionsPayload.FLAG_AUTO_LEARN : 0)
                | (manager.isOvernightTrainingEnabled() ? BotPositionsPayload.FLAG_OVERNIGHT : 0)
                | BotPositionsPayload.FLAG_CLEAR_DEATH_MARKS;
        PacketDistributor.sendToPlayer(sp, new BotPositionsPayload(
                manager.isSilentUnlessSpokenTo(),
                manager.isShowBotsInTabList(),
                manager.isShowBotsOnMinimap(),
                flags,
                java.util.List.of()
        ));
    }

    private void onServerStarted(ServerStartedEvent event) {
        activeServer = event.getServer();
        BetaSurvival.applyConfigDefaults(event.getServer());
        WorldAmounts.onServerStarted(event.getServer());
        Timber.loadFromConfig();
        manager.onServerStarted(event.getServer());
        activeVoiceBridge = new com.mrmcclean.moderntekkitbots.voice.VoiceChatBridge(
                FMLPaths.GAMEDIR.get(),
                (uuid, transcript) -> manager.handleVoiceTranscript(activeServer, uuid, transcript)
        );
        LOG.info("VoiceChatBridge initialized (voicechatLoaded={}, enabled={})",
                activeVoiceBridge.isSimpleVoiceChatPresent(), BotConfig.VOICE_BRIDGE_ENABLED.get());
    }

    private void onServerStopping(ServerStoppingEvent event) {
        if (activeVoiceBridge != null) {
            activeVoiceBridge.shutdown();
            activeVoiceBridge = null;
        }
        activeServer = null;
        manager.onServerStopping();
    }

    private void onServerTick(ServerTickEvent.Post event) {
        manager.tick(event.getServer());
        if (++goalCheckTick % 100 == 0) {
            for (ServerPlayer p : event.getServer().getPlayerList().getPlayers()) {
                PackGoals.checkInventory(p);
            }
        }
    }

    private void onServerChat(ServerChatEvent event) {
        manager.handleChatOrder(event.getPlayer(), event.getRawText());
    }

    private void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            manager.onPlayerLoggedIn(sp);
        }
    }

    private void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            manager.onPlayerLoggedOut(sp);
        }
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        var d = event.getDispatcher();

        // /bot commands
        d.register(Commands.literal("bot")
                .then(Commands.literal("status").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(manager.statusSummary()
                            + " | " + com.mrmcclean.moderntekkitbots.think.OllamaAgent.offloadSummary()), false);
                    return 1;
                }))
                .then(Commands.literal("offload")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.literal("off").executes(ctx -> {
                            com.mrmcclean.moderntekkitbots.think.OllamaAgent.setClientOffload(false, "", null);
                            ctx.getSource().sendSuccess(() -> Component.literal("[BotOffload] Disabled client offload. "
                                    + com.mrmcclean.moderntekkitbots.think.OllamaAgent.offloadSummary()), true);
                            return 1;
                        }))
                        .then(Commands.argument("url", StringArgumentType.string())
                                .executes(ctx -> {
                                    String url = StringArgumentType.getString(ctx, "url");
                                    com.mrmcclean.moderntekkitbots.think.OllamaAgent.setClientOffload(true, url, null);
                                    ctx.getSource().sendSuccess(() -> Component.literal("[BotOffload] Routed bot LLM to client: "
                                            + com.mrmcclean.moderntekkitbots.think.OllamaAgent.offloadSummary()), true);
                                    return 1;
                                })
                                .then(Commands.argument("model", StringArgumentType.string()).executes(ctx -> {
                                    String url = StringArgumentType.getString(ctx, "url");
                                    String model = StringArgumentType.getString(ctx, "model");
                                    com.mrmcclean.moderntekkitbots.think.OllamaAgent.setClientOffload(true, url, model);
                                    ctx.getSource().sendSuccess(() -> Component.literal("[BotOffload] Routed bot LLM to client: "
                                            + com.mrmcclean.moderntekkitbots.think.OllamaAgent.offloadSummary()), true);
                                    return 1;
                                }))))
                .then(Commands.literal("spawn")
                        .then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            String name = StringArgumentType.getString(ctx, "name");
                            manager.spawn(p.serverLevel(), name, p.blockPosition().offset(2, 0, 0), p.getName().getString());
                            return 1;
                        })))
                .then(Commands.literal("doctor").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal("[MachineDoctor] " + manager.diagnoseLookedAtMachine(p)), false);
                    return 1;
                }))
                .then(Commands.literal("feed")
                        .executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            ctx.getSource().sendSuccess(() -> Component.literal("[MachineFeed] " + manager.feedLookedAtMachine(p, "")), false);
                            return 1;
                        })
                        .then(Commands.argument("item", StringArgumentType.string()).executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            String item = StringArgumentType.getString(ctx, "item");
                            ctx.getSource().sendSuccess(() -> Component.literal("[MachineFeed] " + manager.feedLookedAtMachine(p, item)), false);
                            return 1;
                        })))
                .then(Commands.literal("collect").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal("[MachineCollect] " + manager.collectLookedAtMachine(p)), false);
                    return 1;
                }))
                .then(Commands.literal("organize").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal("[Organizer] " + ChestOrganizer.organizeNearbyChests(p.serverLevel(), p.blockPosition(), 8)), false);
                    return 1;
                }))
                .then(Commands.literal("plan")
                        .then(Commands.argument("item", StringArgumentType.string())
                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 640)).executes(ctx -> {
                                    ServerPlayer p = ctx.getSource().getPlayer();
                                    String item = StringArgumentType.getString(ctx, "item");
                                    int count = IntegerArgumentType.getInteger(ctx, "count");
                                    ctx.getSource().sendSuccess(() -> Component.literal("[RustPlanner] " + manager.solveRecipeRust(p, 0L, item, count)), false);
                                    return 1;
                                }))))
                .then(Commands.literal("silent")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal("[Bots] silentUnlessSpokenTo=" + manager.isSilentUnlessSpokenTo()), false);
                            return 1;
                        })
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            manager.setSilentUnlessSpokenTo(ctx.getSource().getServer(), v);
                            ctx.getSource().sendSuccess(() -> Component.literal("[Bots] Silent unless spoken to: " + (v ? "ON" : "OFF")), true);
                            return 1;
                        })))
                .then(Commands.literal("tablist")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal("[Bots] showBotsInTabList=" + manager.isShowBotsInTabList()), false);
                            return 1;
                        })
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            manager.setShowBotsInTabList(ctx.getSource().getServer(), v);
                            ctx.getSource().sendSuccess(() -> Component.literal("[Bots] Show in TAB player list: " + (v ? "ON" : "OFF")), true);
                            return 1;
                        })))
                .then(Commands.literal("minimap")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal("[Bots] showBotsOnMinimap=" + manager.isShowBotsOnMinimap()), false);
                            return 1;
                        })
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            manager.setShowBotsOnMinimap(ctx.getSource().getServer(), v);
                            ctx.getSource().sendSuccess(() -> Component.literal("[Bots] Show on JourneyMap minimap: " + (v ? "ON" : "OFF")), true);
                            return 1;
                        })))
                .then(Commands.literal("pureai")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal("[PureAI] " + manager.learningStatusSummary()), false);
                            return 1;
                        })
                        .then(Commands.argument("enabled", BoolArgumentType.bool())
                                .requires(s -> s.hasPermission(2))
                                .executes(ctx -> {
                                    boolean v = BoolArgumentType.getBool(ctx, "enabled");
                                    manager.setPureAiMode(ctx.getSource().getServer(), v);
                                    ctx.getSource().sendSuccess(() -> Component.literal("[PureAI] Raw motor AI mode: "
                                            + (v ? "ON (raw WASD/look/jump/attack/use, zero A*)" : "OFF (hybrid Rust+LLM)")), true);
                                    return 1;
                                })))
                .then(Commands.literal("autolearn")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal("[AutoLearn] " + manager.learningStatusSummary()), false);
                            return 1;
                        })
                        .then(Commands.argument("enabled", BoolArgumentType.bool())
                                .requires(s -> s.hasPermission(2))
                                .executes(ctx -> {
                                    boolean v = BoolArgumentType.getBool(ctx, "enabled");
                                    manager.setAutoLearnEnabled(ctx.getSource().getServer(), v);
                                    ctx.getSource().sendSuccess(() -> Component.literal("[AutoLearn] Verified replay recording: " + (v ? "ON" : "OFF")), true);
                                    return 1;
                                })))
                .then(Commands.literal("overnight")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal("[Overnight] overnightServerTrain="
                                    + manager.isOvernightTrainingEnabled() + " | " + manager.learningStatusSummary()), false);
                            return 1;
                        })
                        .then(Commands.argument("enabled", BoolArgumentType.bool())
                                .requires(s -> s.hasPermission(2))
                                .executes(ctx -> {
                                    boolean v = BoolArgumentType.getBool(ctx, "enabled");
                                    manager.setOvernightTrainingEnabled(ctx.getSource().getServer(), v);
                                    ctx.getSource().sendSuccess(() -> Component.literal("[Overnight] 0-player server Pure-AI training: "
                                            + (v ? "ON (toggle off anytime with /bot overnight false)" : "OFF (zero-hitch idle restored)")), true);
                                    return 1;
                                })))
                .then(Commands.literal("sleep")
                        .requires(s -> s.hasPermission(2))
                        .executes(ctx -> {
                            var marker = manager.triggerSleepCycle("bot_sleep_command");
                            ctx.getSource().sendSuccess(() -> Component.literal(marker != null
                                    ? "[SleepTrain] Flushed episodes & wrote trigger (" + marker.getFileName() + "). " + manager.learningStatusSummary()
                                    : "[SleepTrain] Failed to write sleep trigger."), true);
                            return 1;
                        }))
                .then(Commands.literal("spectate")
                        .executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, "next")), false);
                            return 1;
                        })
                        .then(Commands.argument("target", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            String target = StringArgumentType.getString(ctx, "target");
                            ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, target)), false);
                            return 1;
                        })))
                .then(Commands.literal("watch")
                        .executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, "next")), false);
                            return 1;
                        })
                        .then(Commands.argument("target", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            String target = StringArgumentType.getString(ctx, "target");
                            ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, target)), false);
                            return 1;
                        })))
                .then(Commands.literal("return")
                        .executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            ctx.getSource().sendSuccess(() -> Component.literal(manager.stopSpectating(p)), false);
                            return 1;
                        }))
                .then(Commands.literal("tp")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            String name = StringArgumentType.getString(ctx, "name");
                            ctx.getSource().sendSuccess(() -> Component.literal(manager.teleportToBot(p, name)), false);
                            return 1;
                        })))
                .then(Commands.literal("vulkan").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal("[RustVulkanProbe] " + RustCore.probeVulkanJson()), false);
                    return 1;
                })));

        // Replace vanilla's conflicting /spectate <EntityArgument> root node so /spectate <bot|world|next|return|cam>
        // never throws "No entity was found" when spectating companion bots or entering free world-observer mode!
        try {
            var root = d.getRoot();
            for (String fName : new String[]{"children", "literals"}) {
                var f = com.mojang.brigadier.tree.CommandNode.class.getDeclaredField(fName);
                f.setAccessible(true);
                Object map = f.get(root);
                if (map instanceof java.util.Map<?, ?> m) m.remove("spectate");
            }
        } catch (Throwable ignored) {}

        // /spectate [world | <botName> | bot <name> | next | auto | cam <shoulder|behind|pov|free> | return]
        var spectateCmd = Commands.literal("spectate")
                .executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, "world")), false);
                    return 1;
                })
                .then(Commands.literal("world").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, "world")), false);
                    return 1;
                }))
                .then(Commands.literal("next").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, "next")), false);
                    return 1;
                }))
                .then(Commands.literal("auto").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, "auto")), false);
                    return 1;
                }))
                .then(Commands.literal("return").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal(manager.stopSpectating(p)), false);
                    return 1;
                }))
                .then(Commands.literal("bot")
                        .executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, "next")), false);
                            return 1;
                        })
                        .then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, StringArgumentType.getString(ctx, "name"))), false);
                            return 1;
                        })))
                .then(Commands.literal("cam")
                        .then(Commands.argument("style", StringArgumentType.word()).executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            ctx.getSource().sendSuccess(() -> Component.literal(manager.setSpectateCamStyle(p, StringArgumentType.getString(ctx, "style"))), false);
                            return 1;
                        })))
                .then(Commands.argument("target", StringArgumentType.word()).executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal(manager.spectateBot(p, StringArgumentType.getString(ctx, "target"))), false);
                    return 1;
                }));
        var spectateNode = d.register(spectateCmd);
        d.register(Commands.literal("watch").redirect(spectateNode));

        // /betasurvival hunger|sprint|combat true|false|status (SEPARATE toggles!)
        d.register(Commands.literal("betasurvival")
                .executes(ctx -> {
                    var ow = ctx.getSource().getServer().overworld();
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            "BetaSurvival: betaNoHunger=" + BetaSurvival.isNoHunger(ow)
                                    + ", betaNoSprint=" + BetaSurvival.isNoSprint(ow)
                                    + ", betaCombat=" + BetaSurvival.isBetaCombat(ow)), false);
                    return 1;
                })
                .then(Commands.literal("nohunger")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            ctx.getSource().getServer().getGameRules().getRule(BetaSurvival.RULE_NO_HUNGER).set(v, ctx.getSource().getServer());
                            ctx.getSource().sendSuccess(() -> Component.literal("Set betaNoHunger=" + v + " (sprint toggle untouched)."), true);
                            return 1;
                        })))
                .then(Commands.literal("nosprint")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            ctx.getSource().getServer().getGameRules().getRule(BetaSurvival.RULE_NO_SPRINT).set(v, ctx.getSource().getServer());
                            ctx.getSource().sendSuccess(() -> Component.literal("Set betaNoSprint=" + v + " (hunger toggle untouched)."), true);
                            return 1;
                        })))
                .then(Commands.literal("combat")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            ctx.getSource().getServer().getGameRules().getRule(BetaSurvival.RULE_BETA_COMBAT).set(v, ctx.getSource().getServer());
                            ctx.getSource().sendSuccess(() -> Component.literal("Set betaCombat=" + v + "."), true);
                            return 1;
                        }))));

        // /museum build (6-Era History Museum connected to Through the Ages!)
        d.register(Commands.literal("museum")
                .then(Commands.literal("build")
                        .requires(s -> s.hasPermission(2))
                        .executes(ctx -> {
                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                            ctx.getSource().sendSuccess(() -> Component.literal("[Museum] " + HistoryMuseum.buildNear(p)), true);
                            return 1;
                        })));

        // /timber [always|sneak|off|on|status] & modded tree toggles
        d.register(Commands.literal("timber")
                .executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    ctx.getSource().sendSuccess(() -> Component.literal(Timber.statusSummary(p.getUUID())), false);
                    return 1;
                })
                .then(Commands.literal("modded")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            Timber.setModdedTrees(v);
                            ctx.getSource().sendSuccess(() -> Component.literal("[Timber] Modded ATM10 trees: " + (v ? "ON" : "OFF")), true);
                            return 1;
                        })))
                .then(Commands.literal("giant")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            Timber.setGiantTrees(v);
                            ctx.getSource().sendSuccess(() -> Component.literal("[Timber] Giant trees (up to 384 logs): " + (v ? "ON" : "OFF")), true);
                            return 1;
                        })))
                .then(Commands.literal("mushrooms")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            Timber.setGiantMushrooms(v);
                            ctx.getSource().sendSuccess(() -> Component.literal("[Timber] Giant mushrooms: " + (v ? "ON" : "OFF")), true);
                            return 1;
                        })))
                .then(Commands.literal("leaves")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            Timber.setClearLeaves(v);
                            ctx.getSource().sendSuccess(() -> Component.literal("[Timber] Fast natural leaf clearing: " + (v ? "ON" : "OFF")), true);
                            return 1;
                        })))
                .then(Commands.literal("houseguard")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            Timber.setRequireLeaves(v);
                            ctx.getSource().sendSuccess(() -> Component.literal("[Timber] House-safety leaf check: " + (v ? "ON" : "OFF")), true);
                            return 1;
                        })))
                .then(Commands.literal("global")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("enabled", BoolArgumentType.bool()).executes(ctx -> {
                            boolean v = BoolArgumentType.getBool(ctx, "enabled");
                            Timber.setEnabled(v);
                            ctx.getSource().sendSuccess(() -> Component.literal("[Timber] Global Timber enabled: " + (v ? "ON" : "OFF")), true);
                            return 1;
                        })))
                .then(Commands.argument("mode", StringArgumentType.word()).executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    String mode = StringArgumentType.getString(ctx, "mode");
                    if ("status".equalsIgnoreCase(mode)) {
                        ctx.getSource().sendSuccess(() -> Component.literal(Timber.statusSummary(p.getUUID())), false);
                        return 1;
                    }
                    Timber.setPlayerMode(p.getUUID(), mode);
                    ctx.getSource().sendSuccess(() -> Component.literal("Timber mode set to: " + Timber.getPlayerMode(p.getUUID())), false);
                    return 1;
                })));

        // /worldamounts [preset <name> | <key> <mult>]
        d.register(Commands.literal("worldamounts")
                .executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(WorldAmounts.summary()), false);
                    return 1;
                })
                .then(Commands.literal("preset")
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
                            String res = WorldAmounts.applyPreset(StringArgumentType.getString(ctx, "name"));
                            ctx.getSource().sendSuccess(() -> Component.literal(res), true);
                            return 1;
                        })))
                .then(Commands.argument("key", StringArgumentType.word())
                        .requires(s -> s.hasPermission(2))
                        .then(Commands.argument("mult", DoubleArgumentType.doubleArg(0.0, 4.0)).executes(ctx -> {
                            String res = WorldAmounts.set(StringArgumentType.getString(ctx, "key"), DoubleArgumentType.getDouble(ctx, "mult"));
                            ctx.getSource().sendSuccess(() -> Component.literal(res), true);
                            return 1;
                        }))));

        // /goals
        d.register(Commands.literal("goals").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            ctx.getSource().sendSuccess(() -> Component.literal(PackGoals.summary(p)), false);
            return 1;
        }));

        // /clearmarks (removes stuck server + live client JourneyMap 6.0 death waypoints instantly)
        d.register(Commands.literal("clearmarks").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            int n = clearServerJourneyMapDeathWaypoints(p);
            sendClientClearDeathMarksPulse(p);
            ctx.getSource().sendSuccess(() -> Component.literal(
                    n > 0 ? "[ModernTekkit] Cleared " + n + " JourneyMap death marker(s) on server & client!"
                          : "[ModernTekkit] Cleared live client JourneyMap death markers (0 remaining on server)."), false);
            return 1;
        }));

        // Chest & Inventory Organizer commands
        d.register(Commands.literal("sort").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            ctx.getSource().sendSuccess(() -> Component.literal(ChestOrganizer.sortOpenContainer(p)), false);
            return 1;
        }));
        d.register(Commands.literal("deposit").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            ctx.getSource().sendSuccess(() -> Component.literal(ChestOrganizer.depositMatching(p)), false);
            return 1;
        }));
        d.register(Commands.literal("restock").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            ctx.getSource().sendSuccess(() -> Component.literal(ChestOrganizer.restockFromContainer(p)), false);
            return 1;
        }));
        d.register(Commands.literal("organize").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            ctx.getSource().sendSuccess(() -> Component.literal("[Organizer] " + ChestOrganizer.organizeNearbyChests(p.serverLevel(), p.blockPosition(), 8)), false);
            return 1;
        }));

        // Essentials
        d.register(Commands.literal("sethome").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            String msg = Essentials.setHome(p);
            ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
            return 1;
        }));
        d.register(Commands.literal("home").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            String msg = Essentials.goHome(p);
            ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
            return 1;
        }));
        d.register(Commands.literal("back").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            String msg = Essentials.goBack(p);
            ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
            return 1;
        }));
        d.register(Commands.literal("spawn").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            String msg = Essentials.goSpawn(p);
            ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
            return 1;
        }));
        d.register(Commands.literal("tpa")
                .then(Commands.argument("target", EntityArgument.player()).executes(ctx -> {
                    ServerPlayer from = ctx.getSource().getPlayerOrException();
                    ServerPlayer to = EntityArgument.getPlayer(ctx, "target");
                    String msg = Essentials.tpa(from, to);
                    ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                    return 1;
                })));
        d.register(Commands.literal("tpaccept").executes(ctx -> {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            String msg = Essentials.tpAccept(p);
            ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
            return 1;
        }));

        // Factions
        d.register(Commands.literal("f")
                .then(Commands.literal("info").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    String msg = Factions.info(p);
                    ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                    return 1;
                }))
                .then(Commands.literal("create").then(Commands.argument("name", StringArgumentType.word()).executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    String msg = Factions.create(p, StringArgumentType.getString(ctx, "name"));
                    ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                    return 1;
                })))
                .then(Commands.literal("claim").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    String msg = Factions.claim(p);
                    ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                    return 1;
                }))
                .then(Commands.literal("unclaim").executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    String msg = Factions.unclaim(p);
                    ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                    return 1;
                })));
    }
}
