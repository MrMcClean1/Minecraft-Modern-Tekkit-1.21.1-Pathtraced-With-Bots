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

    private UiLayout121 layout;

    @Override
    protected void init() {
        this.inWorld = this.minecraft != null && this.minecraft.getConnection() != null;
        int topReserve = Math.max(24, Math.min(34, this.height / 8));
        UiLayout121 l = this.layout = new UiLayout121(this.width, this.height, 9, true, false, 316, topReserve);
        int bh = l.btnH;
        int c0x = l.colX(0, 2), c0w = l.colW(0, 2);
        int c1x = l.colX(1, 2), c1w = l.colW(1, 2);

        btnNoHunger = addAction(Button.builder(labelNoHunger(), b -> {
            send("toggle_nohunger", "");
            BetaSurvival.clientNoHunger = !BetaSurvival.clientNoHunger;
            b.setMessage(labelNoHunger());
        }).bounds(c0x, l.rowY(0), c0w, bh).build());

        btnNoSprint = addAction(Button.builder(labelNoSprint(), b -> {
            send("toggle_nosprint", "");
            BetaSurvival.clientNoSprint = !BetaSurvival.clientNoSprint;
            b.setMessage(labelNoSprint());
        }).bounds(c1x, l.rowY(0), c1w, bh).build());

        btnCombat = addAction(Button.builder(labelCombat(), b -> {
            send("toggle_betacombat", "");
            BetaSurvival.clientBetaCombat = !BetaSurvival.clientBetaCombat;
            b.setMessage(labelCombat());
        }).bounds(l.colX(0, 4), l.rowY(1), l.colW(0, 4), bh).build());

        addAction(Button.builder(Component.literal("Timber Mode"), b -> send("cycle_timber", ""))
                .bounds(l.colX(1, 4), l.rowY(1), l.colW(1, 4), bh).build());
        addAction(Button.builder(Component.literal("Mod Trees"), b -> send("toggle_timber_modded", ""))
                .bounds(l.colX(2, 4), l.rowY(1), l.colW(2, 4), bh).build());
        addAction(Button.builder(Component.literal("Giant Trees"), b -> send("toggle_timber_giant", ""))
                .bounds(l.colX(3, 4), l.rowY(1), l.colW(3, 4), bh).build());

        addAction(Button.builder(Component.literal("World: Normal"), b -> send("world_preset", "normal"))
                .bounds(l.colX(0, 4), l.rowY(2), l.colW(0, 4), bh).build());
        addAction(Button.builder(Component.literal("World: Plenty"), b -> send("world_preset", "plenty"))
                .bounds(l.colX(1, 4), l.rowY(2), l.colW(1, 4), bh).build());
        addAction(Button.builder(Component.literal("World: Hard"), b -> send("world_preset", "hardcore"))
                .bounds(l.colX(2, 4), l.rowY(2), l.colW(2, 4), bh).build());
        addAction(Button.builder(Component.literal("Amounts..."),
                b -> Minecraft.getInstance().setScreen(new WorldAmountsScreen(this, false)))
                .bounds(l.colX(3, 4), l.rowY(2), l.colW(3, 4), bh).build());

        addAction(Button.builder(Component.literal("Spawn Ada"), b -> { send("bot_spawn", "Ada"); onClose(); })
                .bounds(l.colX(0, 4), l.rowY(3), l.colW(0, 4), bh).build());
        addAction(Button.builder(Component.literal("Follow Me"), b -> { send("bot_follow", ""); onClose(); })
                .bounds(l.colX(1, 4), l.rowY(3), l.colW(1, 4), bh).build());
        addAction(Button.builder(Component.literal("Doctor"), b -> { send("bot_doctor", ""); onClose(); })
                .bounds(l.colX(2, 4), l.rowY(3), l.colW(2, 4), bh).build());
        addAction(Button.builder(Component.literal("Bot Status"), b -> { send("bot_status", ""); onClose(); })
                .bounds(l.colX(3, 4), l.rowY(3), l.colW(3, 4), bh).build());

        btnBotSilent = addAction(Button.builder(labelBotSilent(), b -> {
            send("toggle_bot_silent", "");
            BotPositionsPayload.clientSilent = !BotPositionsPayload.clientSilent;
            b.setMessage(labelBotSilent());
        }).bounds(l.colX(0, 4), l.rowY(4), l.colW(0, 4), bh).build());
        btnBotTab = addAction(Button.builder(labelBotTab(), b -> {
            send("toggle_bot_tablist", "");
            BotPositionsPayload.clientShowInTab = !BotPositionsPayload.clientShowInTab;
            b.setMessage(labelBotTab());
        }).bounds(l.colX(1, 4), l.rowY(4), l.colW(1, 4), bh).build());
        btnBotMap = addAction(Button.builder(labelBotMap(), b -> {
            send("toggle_bot_minimap", "");
            BotPositionsPayload.clientShowOnMinimap = !BotPositionsPayload.clientShowOnMinimap;
            b.setMessage(labelBotMap());
        }).bounds(l.colX(2, 4), l.rowY(4), l.colW(2, 4), bh).build());
        addRenderableWidget(Button.builder(Component.literal("Digital Guide"),
                b -> Minecraft.getInstance().setScreen(new DigitalGuideScreen(this)))
                .bounds(l.colX(3, 4), l.rowY(4), l.colW(3, 4), bh).build());

        btnPureAi = addAction(Button.builder(labelPureAi(), b -> {
            send("toggle_pure_ai", "");
            BotPositionsPayload.clientPureAi = !BotPositionsPayload.clientPureAi;
            b.setMessage(labelPureAi());
        }).bounds(l.colX(0, 4), l.rowY(5), l.colW(0, 4), bh).build());
        btnAutoLearn = addAction(Button.builder(labelAutoLearn(), b -> {
            send("toggle_auto_learn", "");
            BotPositionsPayload.clientAutoLearn = !BotPositionsPayload.clientAutoLearn;
            b.setMessage(labelAutoLearn());
        }).bounds(l.colX(1, 4), l.rowY(5), l.colW(1, 4), bh).build());
        btnOvernight = addAction(Button.builder(labelOvernight(), b -> {
            send("toggle_overnight_train", "");
            BotPositionsPayload.clientOvernight = !BotPositionsPayload.clientOvernight;
            b.setMessage(labelOvernight());
        }).bounds(l.colX(2, 4), l.rowY(5), l.colW(2, 4), bh).build());
        addAction(Button.builder(Component.literal("Sleep Train"), b -> { send("trigger_sleep_train", ""); onClose(); })
                .bounds(l.colX(3, 4), l.rowY(5), l.colW(3, 4), bh).build());

        addAction(Button.builder(Component.literal("Set Home"), b -> { send("sethome", ""); onClose(); })
                .bounds(l.colX(0, 4), l.rowY(6), l.colW(0, 4), bh).build());
        addAction(Button.builder(Component.literal("Go Home"), b -> { send("home", ""); onClose(); })
                .bounds(l.colX(1, 4), l.rowY(6), l.colW(1, 4), bh).build());
        addAction(Button.builder(Component.literal("Spectate Bot"), b -> { send("bot_spectate_next", ""); onClose(); })
                .bounds(l.colX(2, 4), l.rowY(6), l.colW(2, 4), bh).build());
        addAction(Button.builder(Component.literal("Stop Spectate"), b -> { send("bot_spectate_stop", ""); onClose(); })
                .bounds(l.colX(3, 4), l.rowY(6), l.colW(3, 4), bh).build());

        addAction(Button.builder(Component.literal("Go Spawn"), b -> { send("spawn", ""); onClose(); })
                .bounds(l.colX(0, 4), l.rowY(7), l.colW(0, 4), bh).build());
        addAction(Button.builder(Component.literal("Go Back"), b -> { send("back", ""); onClose(); })
                .bounds(l.colX(1, 4), l.rowY(7), l.colW(1, 4), bh).build());
        addAction(Button.builder(Component.literal("6-Era Museum"), b -> { send("museum_build", ""); onClose(); })
                .bounds(l.colX(2, 4), l.rowY(7), l.colW(2, 4), bh).build());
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
        }).bounds(l.colX(3, 4), l.rowY(7), l.colW(3, 4), bh).build());

        btnInvTweaks = addRenderableWidget(Button.builder(labelInvTweaks(), b -> {
            ChestOrganizerClient.toggleInvTweaks();
            b.setMessage(labelInvTweaks());
        }).bounds(c0x, l.rowY(8), c0w, bh).build());
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(c1x, l.rowY(8), c1w, bh).build());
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
        int headerTop = this.layout != null ? this.layout.top : 26;
        int tY = Math.max(2, (headerTop - 18) / 2);
        g.drawCenteredString(this.font, this.title, this.width / 2, tY, 0xFFFFFF);
        String wk = ModernTekkitBotsClient.getWheelKeyLabel();
        String sub = this.inWorld
                ? "Hold [" + wk + "] in-game for Radial Wheel  |  Tap [" + wk + "] for this menu  |  [F6] Path Tracer"
                : "Join a world or server to use in-game pack controls  |  [" + wk + "] Radial Wheel  |  [F6] Path Tracer";
        if (tY + 10 <= headerTop - 8) {
            g.drawCenteredString(this.font, Component.literal(sub), this.width / 2, tY + 10, this.inWorld ? 0xA8D8FF : 0xFFCC66);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(parent);
        }
    }
}
