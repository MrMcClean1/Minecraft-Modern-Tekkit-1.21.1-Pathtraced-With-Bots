package com.mrmcclean.moderntekkitbots.client;

import com.mrmcclean.moderntekkitbots.betasurvival.ModernTekkitBotsClient;
import com.mrmcclean.moderntekkitbots.net.PackActionPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Hold-; (zero-conflict default) 8-wedge Quick Radial Wheel so players can command bots, run Machine Doctor,
 * cycle Timber, teleport Home/SetHome, or open Pack Options without typing commands.
 */
public final class RadialWheelScreen extends Screen {
    private record Slice(String label, String action, String arg, int color) {}

    private static final Slice[] SLICES = {
            new Slice("Spawn Ada",     "bot_spawn",    "Ada", 0xCC2E7D32),
            new Slice("Follow Me",     "bot_follow",   "",    0xCC1565C0),
            new Slice("Machine Doc",   "bot_doctor",   "",    0xCCEF6C00),
            new Slice("Bot Status",    "bot_status",   "",    0xCC6A1B9A),
            new Slice("Go Home",       "home",         "",    0xCC00838F),
            new Slice("Set Home",      "sethome",      "",    0xCC37474F),
            new Slice("Cycle Timber",  "cycle_timber", "",    0xCC558B2F),
            new Slice("Pack Options",  "open_options", "",    0xCC283593),
    };

    private int selected = -1;

    public RadialWheelScreen() {
        super(Component.literal("ATM10 PT Radial Wheel"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    public void confirmAndClose() {
        Minecraft mc = this.minecraft;
        if (mc == null) return;
        if (selected >= 0 && selected < SLICES.length) {
            Slice s = SLICES[selected];
            if ("open_options".equals(s.action())) {
                mc.setScreen(new PackOptionsScreen(null));
                return;
            }
            PacketDistributor.sendToServer(new PackActionPayload(s.action(), s.arg()));
        }
        mc.setScreen(null);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        updateSelection(mouseX, mouseY);
        if (button == 0) {
            confirmAndClose();
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void updateSelection(double mouseX, double mouseY) {
        double dx = mouseX - (this.width / 2.0);
        double dy = mouseY - (this.height / 2.0);
        double dist = Math.hypot(dx, dy);
        if (dist < 22.0) {
            selected = -1;
            return;
        }
        // Angle clockwise from North (-Y axis)
        double angle = Math.atan2(dx, -dy);
        if (angle < 0) angle += Math.PI * 2.0;
        double sector = (Math.PI * 2.0) / SLICES.length;
        selected = (int) Math.floor((angle + sector * 0.5) / sector) % SLICES.length;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        updateSelection(mouseX, mouseY);
        int cx = this.width / 2;
        int cy = this.height / 2;
        int radius = 86;

        // Center hub
        g.fill(cx - 44, cy - 16, cx + 44, cy + 16, 0xCC11161F);
        String centerText = selected >= 0 ? SLICES[selected].label() : ("Release " + ModernTekkitBotsClient.getWheelKeyLabel());
        g.drawCenteredString(this.font, Component.literal(centerText), cx, cy - 4, selected >= 0 ? 0xFFFFE066 : 0xCCCCCC);

        // 8 radial cards around center
        for (int i = 0; i < SLICES.length; i++) {
            double ang = (Math.PI * 2.0 * i) / SLICES.length;
            int bx = cx + (int) Math.round(Math.sin(ang) * radius);
            int by = cy - (int) Math.round(Math.cos(ang) * radius);
            boolean active = (i == selected);
            int hw = 44;
            int hh = 13;
            int bg = active ? 0xEEFFB300 : SLICES[i].color();
            int border = active ? 0xFFFFFFFF : 0xAA000000;
            g.fill(bx - hw - 1, by - hh - 1, bx + hw + 1, by + hh + 1, border);
            g.fill(bx - hw, by - hh, bx + hw, by + hh, bg);
            g.drawCenteredString(this.font, Component.literal(SLICES[i].label()), bx, by - 4, active ? 0x111111 : 0xFFFFFF);
        }
    }
}
