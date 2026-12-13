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

    @Override
    protected void init() {
        int cx = this.width / 2;
        int top = Math.max(44, this.height / 6);

        for (int i = 0; i < 5; i++) {
            final int idx = i;
            int x = cx - 155 + (i % 2) * 160;
            int y = top + 24 * (i / 2);
            catButtons[i] = addRenderableWidget(Button.builder(Component.literal(catLabel(idx)), b -> {
                float[] steps = WorldAmounts.STEPS;
                int k = 0;
                while (k < steps.length && steps[k] <= values[idx] + 1e-4f) k++;
                values[idx] = (k >= steps.length) ? steps[0] : steps[k];
                if (!forNewWorld && Minecraft.getInstance().getConnection() != null) {
                    PacketDistributor.sendToServer(new PackActionPayload("world_set", WorldAmounts.KEYS[idx] + ":" + values[idx]));
                }
                refreshLabels();
            }).bounds(x, y, 150, 20).build());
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
        }).bounds(cx + 5, top + 48, 150, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(cx - 100, Math.min(this.height - 28, top + 144), 200, 20).build());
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
        int cx = this.width / 2;
        int top = Math.max(44, this.height / 6);
        g.drawCenteredString(this.font, this.title, cx, 18, 0xFFFFFF);
        g.drawCenteredString(this.font,
                forNewWorld ? "Applies to vanilla + all ATM10 modded ores, loot, mobs & structures."
                        : "Updates this world live (requires op on multiplayer servers).",
                cx, top + 82, 0xA8D8FF);
        g.drawCenteredString(this.font,
                "Classic World Types (Beta 1.7.3, Alpha 1.1.2, Indev, Skylands): switch World Type -> Moderner Beta!",
                cx, top + 96, 0xFFE57F);
        g.drawCenteredString(this.font,
                "Hardcore: 50% ores & dungeon loot, 150% hostile mobs.",
                cx, top + 110, 0xCCCCCC);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(parent);
        }
    }
}
