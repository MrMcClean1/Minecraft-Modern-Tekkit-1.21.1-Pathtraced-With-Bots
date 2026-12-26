package com.mrmcclean.moderntekkitbots.client;

import com.mrmcclean.moderntekkitbots.net.PackActionPayload;
import com.mrmcclean.moderntekkitbots.packoptions.WorldAmounts;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * BetaPT-style 5-Category World Generation Amounts GUI for Minecraft 1.21.1 NeoForge:
 *  - From Create New World: configures pending amounts for the brand-new world (ores, other blocks, structures, loot, mobs)
 *  - From Pack Options in-game: updates the current world/server live (with full ATM10 mod support!)
 */
public final class WorldAmountsScreen extends Screen {
    private final Screen parent;
    private final boolean forNewWorld;
    private final float[] values;
    private final Button[] catButtons = new Button[5];
    private Button presetButton;

    public WorldAmountsScreen(Screen parent, boolean forNewWorld) {
        super(Component.literal(forNewWorld ? "World Generation Amounts (New World)" : "This World's Generation Amounts"));
        this.parent = parent;
        this.forNewWorld = forNewWorld;
        if (forNewWorld) {
            if (WorldAmounts.pendingNewWorld == null) {
                WorldAmounts.pendingNewWorld = new float[]{1f, 1f, 1f, 1f, 1f};
            }
            this.values = WorldAmounts.pendingNewWorld;
        } else {
            this.values = WorldAmounts.currentArray();
        }
    }

    private UiLayout121 layout;

    @Override
    protected void init() {
        // Rows 0..2: 5 categories + preset; Rows 3..4: 3 info lines; Row 5: Done
        UiLayout121 l = this.layout = new UiLayout121(this.width, this.height, 6, true, false);
        int bh = l.btnH;

        for (int i = 0; i < 5; i++) {
            final int idx = i;
            int col = i % 2;
            int row = i / 2;
            catButtons[i] = addRenderableWidget(Button.builder(Component.literal(catLabel(idx)), b -> {
                float[] steps = WorldAmounts.STEPS;
                int k = 0;
                while (k < steps.length && steps[k] <= values[idx] + 1e-4f) k++;
                values[idx] = (k >= steps.length) ? steps[0] : steps[k];
                if (!forNewWorld && Minecraft.getInstance().getConnection() != null) {
                    PacketDistributor.sendToServer(new PackActionPayload("world_set", WorldAmounts.KEYS[idx] + ":" + values[idx]));
                }
                refreshLabels();
            }).bounds(l.colX(col, 2), l.rowY(row), l.colW(col, 2), bh).build());
        }

        presetButton = addRenderableWidget(Button.builder(Component.literal(presetLabel()), b -> {
            int p = (WorldAmounts.presetIndex(values) + 1) % WorldAmounts.PRESETS.length;
            String name = WorldAmounts.PRESETS[p];
            float[] pv = WorldAmounts.presetValues(name);
            System.arraycopy(pv, 0, values, 0, 5);
            if (!forNewWorld && Minecraft.getInstance().getConnection() != null) {
                PacketDistributor.sendToServer(new PackActionPayload("world_preset", name));
            }
            refreshLabels();
        }).bounds(l.colX(1, 2), l.rowY(2), l.colW(1, 2), bh).build());

        int dw = l.centerW(200);
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(l.centerX(dw), l.rowY(5), dw, bh).build());
    }

    private void refreshLabels() {
        for (int i = 0; i < 5; i++) {
            if (catButtons[i] != null) catButtons[i].setMessage(Component.literal(catLabel(i)));
        }
        if (presetButton != null) presetButton.setMessage(Component.literal(presetLabel()));
    }

    private String catLabel(int i) {
        return WorldAmounts.NAMES[i] + ": " + WorldAmounts.percent(values[i]);
    }

    private String presetLabel() {
        int p = WorldAmounts.presetIndex(values);
        if (p < 0) return "Preset: Custom";
        String n = WorldAmounts.PRESETS[p];
        return "Preset: " + Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        UiLayout121 l = this.layout != null ? this.layout : new UiLayout121(this.width, this.height, 6, true, false);
        int cx = this.width / 2;
        int infoTop = l.rowY(3);
        int maxInfoY = l.rowY(5) - 10;
        g.drawCenteredString(this.font, this.title, cx, l.titleY, 0xFFFFFF);
        if (infoTop <= maxInfoY) {
            g.drawCenteredString(this.font,
                    forNewWorld ? "Applies to vanilla + all ATM10 modded ores, loot, mobs & structures."
                            : "Updates this world live (requires op on multiplayer servers).",
                    cx, infoTop, 0xA8D8FF);
        }
        if (infoTop + 12 <= maxInfoY) {
            g.drawCenteredString(this.font,
                    "Classic World Types (Beta 1.7.3, Alpha 1.1.2, Indev, Skylands): switch World Type -> Moderner Beta!",
                    cx, infoTop + 12, 0xFFE57F);
        }
        if (infoTop + 24 <= maxInfoY) {
            g.drawCenteredString(this.font,
                    "Hardcore: 50% ores & dungeon loot, 150% hostile mobs.",
                    cx, infoTop + 24, 0xCCCCCC);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(parent);
        }
    }
}
