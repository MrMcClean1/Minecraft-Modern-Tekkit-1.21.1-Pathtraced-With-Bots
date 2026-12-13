package com.mrmcclean.moderntekkitbots.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Polished 4-tab ATM10 Path-Traced Digital Guide Screen.
 * Replaces ValkyrieLib's unfinished stub ("Test Menu / Test Text yo") when right-clicking
 * the starter Digital Guide (`valkyrielib:guide`) and is also accessible from Pack Options.
 */
public final class DigitalGuideScreen extends Screen {
    private static final String[] TABS = {
            "Getting Started",
            "AI Bots & Voice",
            "ATM10 & ATM Star",
            "EnviroTech"
    };

    private static final List<String[]> PAGES = List.of(
            new String[]{
                    "Welcome to All the Mods 10 Path-Traced + AI Bots (ATM10 v8.7 / 1.21.1)",
                    "",
                    "Key Controls (zero-conflict defaults):",
                    "  [F6]     Toggle Real-Time Vulkan Hardware Ray Tracing + SER",
                    "  [Hold ;] Open the 8-wedge Quick Radial Wheel",
                    "  [Tap ;]  Open Full Pack Options GUI (Beta Survival, Timber, Bots, Museum)",
                    "  [J]      Open JourneyMap Fullscreen Map & Minimap Options",
                    "  [V]      Simple Voice Chat settings (UDP 25566, voice-to-bot orders)",
                    "",
                    "Beta 1.7.3 Survival Defaults:",
                    "  - Beta No-Hunger is ON (food heals hearts directly, no hunger bar).",
                    "  - Sprinting is ON by default (toggle hunger, sprint, and combat separately).",
                    "  - Timber is ON for normal & modded trees (giant 2x2+ trees OFF by default).",
                    "  - FTB Quests are 100% optional: play sandbox or follow quests anytime."
            },
            new String[]{
                    "Autonomous AI Companions (Ada, Steve, Brock) + Local Whisper Voice",
                    "",
                    "Bots stay silent by default unless you speak to them (no chat spam!):",
                    "  - Chat: say 'Ada follow me', 'Steve mine iron', or 'Brock check this machine'",
                    "  - Voice: talk over Simple Voice Chat (UDP 25566) -> Rust VAD -> Whisper",
                    "  - Multiplayer: bots appear in the TAB player list and on JourneyMap minimap.",
                    "",
                    "Useful Bot Commands:",
                    "  /bot status              Show Rust FFM DAG, Ollama model, & bot status",
                    "  /bot plan <item> [n]     Solve any of ATM10's 85,500+ recipes in Rust (<1ms)",
                    "  /bot doctor              Diagnose FE/Item/Fluid + 5x5x5 multiblocks",
                    "  /bot feed [item]         Feed items into the machine you are looking at",
                    "  /bot collect             Collect finished outputs from a machine",
                    "  /bot silent <on|off>     Toggle silent-unless-spoken-to (default: ON)",
                    "  /bot tablist <on|off>    Show or hide bots in the TAB player list",
                    "  /bot minimap <on|off>    Show or hide bots on JourneyMap minimap"
            },
            new String[]{
                    "ATM10 Progression & The ATM Star (Optional Endgame Goal)",
                    "",
                    "Ore & Dimension Ladder:",
                    "  1. Allthemodium: Deep Dark cave walls (Netherite pickaxe) or Warden bounty.",
                    "  2. Mining Dimension: Place ATM Teleport Pad in Overworld (shift + right-click).",
                    "  3. Vibranium: Crimson/Warped Nether ceilings & The Other.",
                    "  4. Unobtainium: End Highlands (needs Vibranium pickaxe).",
                    "",
                    "Major Tech & Magic Pillars:",
                    "  - Tech: Create 6, Mekanism (Fission/SPS), AE2 + ExtendedAE, Powah!,",
                    "    Modern Industrialization, Industrial Foregoing, Flux Networks.",
                    "  - Resources: Mystical Agriculture, Productive Bees, Hostile Neural Networks.",
                    "  - Magic & Exploration: Forbidden & Arcanus (Hephaestus Forge), Ars Nouveau,",
                    "    Iron's Spells, Occultism, Twilight Forest, The Aether, Eternal Starlight.",
                    "  - Endgame: Combine 18 cross-mod artifacts to craft the ATM Star & Creative gear."
            },
            new String[]{
                    "Environmental Tech & ValkyrieLib Quick Reference",
                    "",
                    "Environmental Core / Tech Multiblocks:",
                    "  - Solar Arrays (Tier 1-8): Place Controller + Structure Frames + Photovoltaic",
                    "    Cells + Structure Panels in a pyramid. Generates passive FE from sunlight.",
                    "  - Void Ore / Resource / Botanic Miners: Place Controller facing down with an",
                    "    unobstructed laser beam down to bedrock (or void). Use colored Lenses to",
                    "    bias specific ores (e.g., yellow/orange for gold/copper, black for coal).",
                    "  - Nanobot Beacon: Applies area-wide player buffs (Speed, Haste, Regeneration,",
                    "    Flight) using Programmed Memory Chips crafted in the Memory Programmer.",
                    "  - Assembler & Lens Grinder: Craft higher-tier structure frames, crystal tiers",
                    "    (Litherite -> Erodium -> Kyronite -> Pladium -> Ionite -> Aethium -> Nanorite).",
                    "",
                    "Tip: Search '@envirotech' or '@envirocore' in JEI for exact tier recipes."
            }
    );

    private final Screen parent;
    private int activeTab = 0;

    public DigitalGuideScreen(Screen parent) {
        super(Component.literal("ATM10 Path-Traced - Digital Guide"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int panelW = Math.min(440, this.width - 24);
        int left = (this.width - panelW) / 2;
        int tabW = (panelW - 12) / TABS.length;
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            Button b = Button.builder(Component.literal(TABS[i]), btn -> activeTab = idx)
                    .bounds(left + i * (tabW + 4), 28, tabW, 20)
                    .build();
            addRenderableWidget(b);
        }

        int bottomY = Math.min(this.height - 28, 250);
        addRenderableWidget(Button.builder(Component.literal("Pack Options (;)"),
                b -> Minecraft.getInstance().setScreen(new PackOptionsScreen(this)))
                .bounds(left, bottomY, 130, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Close"),
                b -> onClose())
                .bounds(left + panelW - 90, bottomY, 90, 20).build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        int panelW = Math.min(440, this.width - 24);
        int left = (this.width - panelW) / 2;
        int top = 54;
        int bottom = Math.min(this.height - 34, 244);

        g.fill(left - 4, top - 4, left + panelW + 4, bottom, 0xCC101622);
        g.renderOutline(left - 4, top - 4, panelW + 8, bottom - top + 4, 0xFF39A0ED);

        g.drawCenteredString(this.font, this.title, this.width / 2, 10, 0x7CE0FF);

        String[] lines = PAGES.get(activeTab);
        int y = top + 4;
        for (int i = 0; i < lines.length; i++) {
            if (y > bottom - 12) break;
            int col = (i == 0) ? 0xFFE57F : (lines[i].startsWith("  ") ? 0xDCE8F7 : 0x8BE9FD);
            g.drawString(this.font, lines[i], left + 6, y, col, false);
            y += 11;
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(parent);
        }
    }
}
