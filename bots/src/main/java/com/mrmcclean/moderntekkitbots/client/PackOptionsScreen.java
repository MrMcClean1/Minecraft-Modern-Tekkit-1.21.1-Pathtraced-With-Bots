package com.mrmcclean.moderntekkitbots.client;

import com.mrmcclean.moderntekkitbots.betasurvival.BetaSurvival;
import com.mrmcclean.moderntekkitbots.betasurvival.ModernTekkitBotsClient;
import com.mrmcclean.moderntekkitbots.net.BotPositionsPayload;
import com.mrmcclean.moderntekkitbots.net.PackActionPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Full clickable Modern Tekkit Options GUI (accessible from Pause Menu, Options Menu, or tapping ;).
 * Exposes independent Beta Survival toggles, Timber (mode, modded trees, giant trees), World Amounts presets, Bots, Museum, and Essentials.
 */
public final class PackOptionsScreen extends Screen {
    private final Screen parent;
    private Button btnNoHunger, btnNoSprint, btnCombat, btnBotSilent, btnBotTab, btnBotMap;
    private Button btnPureAi, btnAutoLearn, btnOvernight, btnInvTweaks;
    private boolean inWorld;

    public PackOptionsScreen(Screen parent) {
        super(Component.literal("ATM10 Path-Traced + Bots - Pack Options"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        this.inWorld = this.minecraft != null && this.minecraft.getConnection() != null;
        int cx = this.width / 2;
        int y = 32;
        int w2 = 152;
        int w4 = 74;
        int gap = 6;
        int left = cx - w2 - gap / 2;
        int right = cx + gap / 2;

        // Row 1: Independent Beta Survival Hunger & Sprint toggles
        btnNoHunger = addAction(Button.builder(labelNoHunger(), b -> {
            send("toggle_nohunger", "");
            BetaSurvival.clientNoHunger = !BetaSurvival.clientNoHunger;
            b.setMessage(labelNoHunger());
        }).bounds(left, y, w2, 20).build());

        btnNoSprint = addAction(Button.builder(labelNoSprint(), b -> {
            send("toggle_nosprint", "");
            BetaSurvival.clientNoSprint = !BetaSurvival.clientNoSprint;
            b.setMessage(labelNoSprint());
        }).bounds(right, y, w2, 20).build());
        y += 24;

        // Row 2: Beta Combat + Timber Mode / Modded Trees / Giant Trees (4 buttons)
        btnCombat = addAction(Button.builder(labelCombat(), b -> {
            send("toggle_betacombat", "");
            BetaSurvival.clientBetaCombat = !BetaSurvival.clientBetaCombat;
            b.setMessage(labelCombat());
        }).bounds(left, y, w4, 20).build());

        addAction(Button.builder(Component.literal("Timber Mode"), b -> send("cycle_timber", ""))
                .bounds(left + (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("Mod Trees"), b -> send("toggle_timber_modded", ""))
                .bounds(left + 2 * (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("Giant Trees"), b -> send("toggle_timber_giant", ""))
                .bounds(left + 3 * (w4 + 4), y, w4, 20).build());
        y += 28;

        // Row 3: World Amounts Presets + Full 5-Category World Amounts GUI
        addAction(Button.builder(Component.literal("World: Normal"), b -> send("world_preset", "normal"))
                .bounds(left, y, w4, 20).build());
        addAction(Button.builder(Component.literal("World: Plenty"), b -> send("world_preset", "plenty"))
                .bounds(left + (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("World: Hard"), b -> send("world_preset", "hardcore"))
                .bounds(left + 2 * (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("Amounts..."),
                b -> Minecraft.getInstance().setScreen(new WorldAmountsScreen(this, false)))
                .bounds(left + 3 * (w4 + 4), y, w4, 20).build());
        y += 28;

        // Row 4: AI Companions (Rust FFM + Ollama)
        addAction(Button.builder(Component.literal("Spawn Ada"), b -> { send("bot_spawn", "Ada"); onClose(); })
                .bounds(left, y, w4, 20).build());
        addAction(Button.builder(Component.literal("Follow Me"), b -> { send("bot_follow", ""); onClose(); })
                .bounds(left + (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("Doctor"), b -> { send("bot_doctor", ""); onClose(); })
                .bounds(left + 2 * (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("Bot Status"), b -> { send("bot_status", ""); onClose(); })
                .bounds(left + 3 * (w4 + 4), y, w4, 20).build());
        y += 24;

        // Row 5: Bot Chat Silence, TAB Player List, Minimap & Digital Guide
        btnBotSilent = addAction(Button.builder(labelBotSilent(), b -> {
            send("toggle_bot_silent", "");
            BotPositionsPayload.clientSilent = !BotPositionsPayload.clientSilent;
            b.setMessage(labelBotSilent());
        }).bounds(left, y, w4, 20).build());
        btnBotTab = addAction(Button.builder(labelBotTab(), b -> {
            send("toggle_bot_tablist", "");
            BotPositionsPayload.clientShowInTab = !BotPositionsPayload.clientShowInTab;
            b.setMessage(labelBotTab());
        }).bounds(left + (w4 + 4), y, w4, 20).build());
        btnBotMap = addAction(Button.builder(labelBotMap(), b -> {
            send("toggle_bot_minimap", "");
            BotPositionsPayload.clientShowOnMinimap = !BotPositionsPayload.clientShowOnMinimap;
            b.setMessage(labelBotMap());
        }).bounds(left + 2 * (w4 + 4), y, w4, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Digital Guide"),
                b -> Minecraft.getInstance().setScreen(new DigitalGuideScreen(this)))
                .bounds(left + 3 * (w4 + 4), y, w4, 20).build());
        y += 22;

        // Row 5b: Pure-AI Motor Mode, Verified Auto-Learn, Overnight Server Training (toggleable!), & Sleep Trigger
        btnPureAi = addAction(Button.builder(labelPureAi(), b -> {
            send("toggle_pure_ai", "");
            BotPositionsPayload.clientPureAi = !BotPositionsPayload.clientPureAi;
            b.setMessage(labelPureAi());
        }).bounds(left, y, w4, 20).build());
        btnAutoLearn = addAction(Button.builder(labelAutoLearn(), b -> {
            send("toggle_auto_learn", "");
            BotPositionsPayload.clientAutoLearn = !BotPositionsPayload.clientAutoLearn;
            b.setMessage(labelAutoLearn());
        }).bounds(left + (w4 + 4), y, w4, 20).build());
        btnOvernight = addAction(Button.builder(labelOvernight(), b -> {
            send("toggle_overnight_train", "");
            BotPositionsPayload.clientOvernight = !BotPositionsPayload.clientOvernight;
            b.setMessage(labelOvernight());
        }).bounds(left + 2 * (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("Sleep Train"), b -> { send("trigger_sleep_train", ""); onClose(); })
                .bounds(left + 3 * (w4 + 4), y, w4, 20).build());
        y += 22;

        // Row 6: Essentials + Admin Bot Spectate / Return
        addAction(Button.builder(Component.literal("Set Home"), b -> { send("sethome", ""); onClose(); })
                .bounds(left, y, w4, 20).build());
        addAction(Button.builder(Component.literal("Go Home"), b -> { send("home", ""); onClose(); })
                .bounds(left + (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("Spectate Bot"), b -> { send("bot_spectate_next", ""); onClose(); })
                .bounds(left + 2 * (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("Stop Spectate"), b -> { send("bot_spectate_stop", ""); onClose(); })
                .bounds(left + 3 * (w4 + 4), y, w4, 20).build());
        y += 22;

        // Row 7: Go Spawn, Go Back, Museum, & 1-Click Clear Death Marks
        addAction(Button.builder(Component.literal("Go Spawn"), b -> { send("spawn", ""); onClose(); })
                .bounds(left, y, w4, 20).build());
        addAction(Button.builder(Component.literal("Go Back"), b -> { send("back", ""); onClose(); })
                .bounds(left + (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("6-Era Museum"), b -> { send("museum_build", ""); onClose(); })
                .bounds(left + 2 * (w4 + 4), y, w4, 20).build());
        addAction(Button.builder(Component.literal("Clear Deaths"), b -> {
            int n = clearDeathMarkersSafe();
            send("clear_death_marks", "");
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal(
                        n > 0 ? "[ModernTekkit] Removed " + n + " JourneyMap death marker(s)!"
                              : "[ModernTekkit] Requested server & client JourneyMap death marker cleanup."), false);
            }
            onClose();
        }).bounds(left + 3 * (w4 + 4), y, w4, 20).build());
        y += 24;

        // Bottom row: Inventory Tweaks QoL toggle (works anywhere) + Done
        int bottomY = Math.min(y, this.height - 28);
        btnInvTweaks = addRenderableWidget(Button.builder(labelInvTweaks(), b -> {
            ChestOrganizerClient.toggleInvTweaks();
            b.setMessage(labelInvTweaks());
        }).bounds(left, bottomY, w2, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(right, bottomY, w2, 20).build());
    }

    private static int clearDeathMarkersSafe() {
        try {
            return JourneyMapBotPlugin.clearAllDeathMarkers();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private Button addAction(Button btn) {
        btn.active = this.inWorld;
        return addRenderableWidget(btn);
    }

    @Override
    public void tick() {
        super.tick();
        if (btnNoHunger != null) btnNoHunger.setMessage(labelNoHunger());
        if (btnNoSprint != null) btnNoSprint.setMessage(labelNoSprint());
        if (btnCombat != null) btnCombat.setMessage(labelCombat());
        if (btnBotSilent != null) btnBotSilent.setMessage(labelBotSilent());
        if (btnBotTab != null) btnBotTab.setMessage(labelBotTab());
        if (btnBotMap != null) btnBotMap.setMessage(labelBotMap());
        if (btnPureAi != null) btnPureAi.setMessage(labelPureAi());
        if (btnAutoLearn != null) btnAutoLearn.setMessage(labelAutoLearn());
        if (btnOvernight != null) btnOvernight.setMessage(labelOvernight());
        if (btnInvTweaks != null) btnInvTweaks.setMessage(labelInvTweaks());
    }

    private static Component labelInvTweaks() {
        return Component.literal("Inv Tweaks: " + (ChestOrganizerClient.isInvTweaksEnabled() ? "ON" : "OFF"));
    }

    private static Component labelPureAi() {
        return Component.literal("PureAI: " + (BotPositionsPayload.clientPureAi ? "ON" : "OFF"));
    }

    private static Component labelAutoLearn() {
        return Component.literal("Learn: " + (BotPositionsPayload.clientAutoLearn ? "ON" : "OFF"));
    }

    private static Component labelOvernight() {
        return Component.literal("Night: " + (BotPositionsPayload.clientOvernight ? "ON" : "OFF"));
    }

    private static Component labelBotSilent() {
        return Component.literal("Silent: " + (BotPositionsPayload.clientSilent ? "ON" : "OFF"));
    }

    private static Component labelBotTab() {
        return Component.literal("TAB: " + (BotPositionsPayload.clientShowInTab ? "ON" : "OFF"));
    }

    private static Component labelBotMap() {
        return Component.literal("Map: " + (BotPositionsPayload.clientShowOnMinimap ? "ON" : "OFF"));
    }

    private static Component labelNoHunger() {
        return Component.literal("Beta No-Hunger: " + (BetaSurvival.clientNoHunger ? "ON" : "OFF"));
    }

    private static Component labelNoSprint() {
        return Component.literal("Beta No-Sprint: " + (BetaSurvival.clientNoSprint ? "ON" : "OFF"));
    }

    private static Component labelCombat() {
        return Component.literal("Combat: " + (BetaSurvival.clientBetaCombat ? "ON" : "OFF"));
    }

    private static void send(String action, String arg) {
        if (Minecraft.getInstance().getConnection() == null) return;
        PacketDistributor.sendToServer(new PackActionPayload(action, arg));
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        String wk = ModernTekkitBotsClient.getWheelKeyLabel();
        String sub = this.inWorld
                ? "Hold [" + wk + "] in-game for Radial Wheel  |  Tap [" + wk + "] for this menu  |  [F6] Path Tracer"
                : "Join a world or server to use in-game pack controls  |  [" + wk + "] Radial Wheel  |  [F6] Path Tracer";
        g.drawCenteredString(this.font, Component.literal(sub), this.width / 2, 22, this.inWorld ? 0xA8D8FF : 0xFFCC66);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(parent);
        }
    }
}
