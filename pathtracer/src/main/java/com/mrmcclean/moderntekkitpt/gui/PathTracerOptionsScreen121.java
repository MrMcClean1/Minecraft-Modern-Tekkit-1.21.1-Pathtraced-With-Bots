package com.mrmcclean.moderntekkitpt.gui;

import com.mrmcclean.moderntekkitpt.PtSettings121;
import com.mrmcclean.moderntekkitpt.vk.VulkanHardwareTracer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Full BetaPT / TekkitSMP-PT style Path Tracer Settings GUI for Minecraft 1.21.1 NeoForge.
 * Accessible from Pause Menu, Options, Video Settings (including Sodium), and Pack Options.
 * Changes apply immediately while watching the world behind the menu and save on Done.
 */
public final class PathTracerOptionsScreen121 extends Screen {
    private final Screen parent;
    private final VulkanHardwareTracer tracer;

    private Button styleButton;
    private Button qualityButton;

    public PathTracerOptionsScreen121(Screen parent, VulkanHardwareTracer tracer) {
        super(Component.literal("Path Tracer Settings"));
        this.parent = parent;
        this.tracer = tracer;
    }

    private UiLayout121 layout;

    @Override
    protected void init() {
        PtSettings121 s = PtSettings121.INSTANCE;
        UiLayout121 l = this.layout = new UiLayout121(this.width, this.height, 10, true, true);
        int c0x = l.colX(0, 2), c0w = l.colW(0, 2);
        int c1x = l.colX(1, 2), c1w = l.colW(1, 2);
        int rowH = l.btnH;

        int dimW = l.centerW(230);
        Button dimBtn = Button.builder(Component.literal(dimText()), b -> {
            s.setOwnSettings(!s.ownSettings());
            tracer.invalidateHistory();
            this.rebuildWidgets();
        }).bounds(l.centerX(dimW), l.rowY(0), dimW, rowH).build();
        dimBtn.active = s.inDimension() && this.minecraft != null && this.minecraft.level != null;
        addRenderableWidget(dimBtn);

        addRenderableWidget(Button.builder(Component.literal(enabledText()), b -> {
            tracer.toggle();
            b.setMessage(Component.literal(enabledText()));
        }).bounds(c0x, l.rowY(1), c0w, rowH).build());

        addRenderableWidget(Button.builder(Component.literal(denoiseText()), b -> {
            if (!s.denoise) {
                s.denoise = true;
                s.denoiserMode = PtSettings121.DENOISER_ADVANCED;
            } else if (s.denoiserMode == PtSettings121.DENOISER_ADVANCED) {
                s.denoiserMode = PtSettings121.DENOISER_STANDARD;
            } else {
                s.denoise = false;
            }
            tracer.invalidateHistory();
            b.setMessage(Component.literal(denoiseText()));
            refreshPresetLabels();
        }).bounds(c1x, l.rowY(1), c1w, rowH).build());

        addRenderableWidget(new PtSlider(c0x, l.rowY(2), c0w, rowH, s.realism, 20,
                v -> "Look: " + lookName(v),
                v -> { s.realism = v; refreshPresetLabels(); }));
        addRenderableWidget(new PtSlider(c1x, l.rowY(2), c1w, rowH, (s.brightness - 0.5f) / 1.5f, 30,
                v -> "Brightness: " + Math.round((0.5f + v * 1.5f) * 100) + "%",
                v -> s.brightness = 0.5f + v * 1.5f));

        addRenderableWidget(new PtSlider(c0x, l.rowY(3), c0w, rowH, (s.renderScale - 0.5f) / 0.5f, 10,
                v -> "Render scale: " + Math.round((0.5f + v * 0.5f) * 100) + "%",
                v -> { s.renderScale = 0.5f + v * 0.5f; refreshPresetLabels(); }));
        addRenderableWidget(new PtSlider(c1x, l.rowY(3), c1w, rowH, s.sharpen, 20,
                v -> "Sharpening: " + (v < 0.001f ? "OFF" : Math.round(v * 100) + "%"),
                v -> s.sharpen = v));

        addRenderableWidget(Button.builder(Component.literal(mobText()), b -> {
            s.entityShadows = !s.entityShadows;
            b.setMessage(Component.literal(mobText()));
            refreshPresetLabels();
        }).bounds(c0x, l.rowY(4), c0w, rowH).build());

        Button serBtn = Button.builder(Component.literal(serText()), b -> {
            s.useNvidiaSer = !s.useNvidiaSer;
            b.setMessage(Component.literal(serText()));
        }).bounds(c1x, l.rowY(4), c1w, rowH).build();
        serBtn.active = tracer.isSerSupported();
        addRenderableWidget(serBtn);

        addRenderableWidget(new PtSlider(c0x, l.rowY(5), c0w, rowH, s.cloudShadows, 20,
                v -> "Cloud shadows: " + (v < 0.001f ? "OFF" : Math.round(v * 100) + "%"),
                v -> s.cloudShadows = v));
        addRenderableWidget(new PtSlider(c1x, l.rowY(5), c1w, rowH, distanceToSlider(s.traceDistance), 15,
                v -> "Trace distance: " + distanceName(sliderToDistance(v)),
                v -> { s.traceDistance = sliderToDistance(v); refreshPresetLabels(); }));

        styleButton = addRenderableWidget(Button.builder(Component.literal(styleText()), b -> {
            PtSettings121.StylePreset p = PtSettings121.StylePreset.of(s);
            PtSettings121.StylePreset[] all = PtSettings121.StylePreset.values();
            PtSettings121.StylePreset next = (p == null) ? PtSettings121.StylePreset.FAITHFUL : all[(p.ordinal() + 1) % all.length];
            next.apply(s);
            this.rebuildWidgets();
        }).bounds(c0x, l.rowY(6), c0w, rowH).build());

        qualityButton = addRenderableWidget(Button.builder(Component.literal(qualityText()), b -> {
            PtSettings121.QualityPreset q = PtSettings121.QualityPreset.of(s);
            PtSettings121.QualityPreset[] all = PtSettings121.QualityPreset.values();
            PtSettings121.QualityPreset next = (q == null) ? PtSettings121.QualityPreset.HIGH : all[(q.ordinal() + 1) % all.length];
            next.apply(s);
            tracer.invalidateHistory();
            this.rebuildWidgets();
        }).bounds(c1x, l.rowY(6), c1w, rowH).build());

        addRenderableWidget(Button.builder(Component.literal("Reset"), b -> {
            s.resetDefaults();
            tracer.invalidateHistory();
            this.rebuildWidgets();
        }).bounds(l.colX(0, 4), l.rowY(7), l.colW(0, 4), rowH).build());

        addRenderableWidget(Button.builder(Component.literal(bounceText()), b -> {
            s.bounces = (s.bounces % 3) + 1;
            b.setMessage(Component.literal(bounceText()));
            refreshPresetLabels();
        }).bounds(l.colX(1, 4), l.rowY(7), l.colW(1, 4), rowH).build());

        addRenderableWidget(Button.builder(Component.literal(leavesText()), b -> {
            s.fastLeaves = !s.fastLeaves;
            b.setMessage(Component.literal(leavesText()));
            refreshPresetLabels();
        }).bounds(l.colX(2, 4), l.rowY(7), l.colW(2, 4), rowH).build());

        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(l.colX(3, 4), l.rowY(7), l.colW(3, 4), rowH).build());

        addRenderableWidget(Button.builder(Component.literal(heldText()), b -> {
            s.heldLights = (s.heldLights + 2) % 3;
            b.setMessage(Component.literal(heldText()));
        }).bounds(l.colX(0, 4), l.rowY(8), l.colW(0, 4), rowH).build());

        addRenderableWidget(Button.builder(Component.literal(reflectText()), b -> {
            s.reflections = (s.reflections + 2) % 3;
            b.setMessage(Component.literal(reflectText()));
            refreshPresetLabels();
        }).bounds(l.colX(1, 4), l.rowY(8), l.colW(1, 4), rowH).build());

        addRenderableWidget(Button.builder(Component.literal(dhText()), b -> {
            s.dhBlend = !s.dhBlend;
            b.setMessage(Component.literal(dhText()));
        }).bounds(l.colX(2, 4), l.rowY(8), l.colW(2, 4), rowH).build());

        addRenderableWidget(Button.builder(Component.literal("Effects..."),
                b -> Minecraft.getInstance().setScreen(new PathTracerEffectsScreen121(this, tracer)))
                .bounds(l.colX(3, 4), l.rowY(8), l.colW(3, 4), rowH).build());

        addRenderableWidget(Button.builder(Component.literal(f5CamText()), b -> {
            s.thirdPersonStyle = (s.thirdPersonStyle + 1) % 3;
            b.setMessage(Component.literal(f5CamText()));
        }).bounds(c0x, l.rowY(9), c0w, rowH).build());

        addRenderableWidget(Button.builder(Component.literal(rrText()), b -> {
            if (s.restirGi && s.dlssRayReconstruction) {
                s.dlssRayReconstruction = false;
            } else if (s.restirGi) {
                s.restirGi = false;
            } else {
                s.restirGi = true;
                s.dlssRayReconstruction = true;
            }
            tracer.invalidateHistory();
            b.setMessage(Component.literal(rrText()));
        }).bounds(c1x, l.rowY(9), c1w, rowH).build());
    }

    private void refreshPresetLabels() {
        if (styleButton != null) styleButton.setMessage(Component.literal(styleText()));
        if (qualityButton != null) qualityButton.setMessage(Component.literal(qualityText()));
    }

    private String dimText() {
        PtSettings121 s = PtSettings121.INSTANCE;
        if (!s.inDimension() || this.minecraft == null || this.minecraft.level == null) {
            return "Settings for: every dimension";
        }
        return s.ownSettings()
                ? "Settings for: " + s.activeDimensionName() + " only"
                : "Settings for: every dimension";
    }

    private String enabledText() {
        if (!tracer.isHwRtSupported()) return "Path tracer: HW RT n/a";
        return tracer.isPathBActive() ? "Path tracer: Vulkan RT" : "Path tracer: OFF";
    }

    private static String denoiseText() {
        PtSettings121 s = PtSettings121.INSTANCE;
        return "Denoiser: " + (!s.denoise ? "OFF" : s.denoiserMode == PtSettings121.DENOISER_ADVANCED ? "Advanced" : "Standard");
    }

    private static String mobText() {
        return "Path-traced mobs: " + (PtSettings121.INSTANCE.entityShadows ? "ON" : "OFF");
    }

    private String serText() {
        if (!tracer.isSerSupported()) return "NVIDIA SER: n/a";
        return "NVIDIA SER: " + (PtSettings121.INSTANCE.useNvidiaSer ? "ON" : "OFF");
    }

    private static String styleText() {
        PtSettings121.StylePreset p = PtSettings121.StylePreset.of(PtSettings121.INSTANCE);
        return "Style: " + (p == null ? "Custom" : p.label);
    }

    private static String qualityText() {
        PtSettings121.QualityPreset q = PtSettings121.QualityPreset.of(PtSettings121.INSTANCE);
        return "Quality: " + (q == null ? "Custom" : q.label);
    }

    private static String bounceText() { return "Bounces: " + PtSettings121.INSTANCE.bounces; }
    private static String leavesText() { return "Leaves: " + (PtSettings121.INSTANCE.fastLeaves ? "Fast" : "Fancy"); }

    private static String heldText() {
        int h = PtSettings121.INSTANCE.heldLights;
        return "Torch: " + (h == PtSettings121.HELD_EVERYONE ? "All" : h == PtSettings121.HELD_MINE ? "Yours" : "OFF");
    }

    private static String reflectText() {
        int r = PtSettings121.INSTANCE.reflections;
        return "Reflect: " + (r == PtSettings121.REFLECT_ALL ? "All" : r == PtSettings121.REFLECT_WATER ? "Water" : "OFF");
    }

    private static String dhText() {
        return "DH Blend: " + (PtSettings121.INSTANCE.dhBlend ? "ON" : "OFF");
    }

    private static String f5CamText() {
        int m = PtSettings121.INSTANCE.thirdPersonStyle;
        return "F5 Cam: " + (m == PtSettings121.F5_SHOULDER_RIGHT ? "Shoulder R (1.0.16)"
                : (m == PtSettings121.F5_SHOULDER_LEFT ? "Shoulder L" : "Behind"));
    }

    private static String rrText() {
        PtSettings121 s = PtSettings121.INSTANCE;
        if (!s.restirGi) return "ReSTIR/RR: SVGF Only";
        return "ReSTIR: ON | " + com.mrmcclean.moderntekkitpt.vk.StreamlineRrBridge.statusLabel(s.dlssRayReconstruction);
    }

    private static String lookName(float v) {
        int p = Math.round(v * 100);
        if (p == 0) return "Beta";
        if (p == 100) return "Realistic";
        return p + "% realistic";
    }

    private static int sliderToDistance(float v) {
        int i = Math.round(v * 15);
        return i == 0 ? 0 : (i == 15 ? 248 : 32 + (i - 1) * 16);
    }

    private static float distanceToSlider(int d) {
        if (d <= 0) return 0f;
        if (d >= 248) return 1f;
        return (1 + Math.round((d - 32) / 16f)) / 15f;
    }

    private static String distanceName(int d) {
        return d == 0 ? "Auto" : d + " blocks";
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        UiLayout121 l = this.layout != null ? this.layout : new UiLayout121(this.width, this.height, 10, true, true);
        g.drawCenteredString(this.font, this.title, this.width / 2, l.titleY, 0xFFFFFF);
        List<String> others = PtSettings121.INSTANCE.otherDimensionsWithOwnSettings();
        String footer = others.isEmpty()
                ? "GPU: " + tracer.deviceName() + "  |  [F6] Toggle PT  |  [F8] F5 Cam"
                : "Own settings also in: " + String.join(", ", others);
        g.drawCenteredString(this.font, Component.literal(footer), this.width / 2, l.footerY, 0xA8D8FF);
    }

    @Override
    public void onClose() {
        PtSettings121.INSTANCE.save();
        if (this.minecraft != null) {
            this.minecraft.setScreen(parent);
        }
    }

    private static final class PtSlider extends AbstractSliderButton {
        private final int steps;
        private final Function<Float, String> labelFn;
        private final Consumer<Float> applyFn;

        PtSlider(int x, int y, int w, int h, float initial, int steps,
                 Function<Float, String> labelFn, Consumer<Float> applyFn) {
            super(x, y, w, h, Component.literal(labelFn.apply(snap(initial, steps))), snap(initial, steps));
            this.steps = steps;
            this.labelFn = labelFn;
            this.applyFn = applyFn;
        }

        private static float snap(float v, int steps) {
            float clamped = Math.max(0f, Math.min(1f, v));
            return steps > 0 ? Math.round(clamped * steps) / (float) steps : clamped;
        }

        @Override
        protected void updateMessage() {
            float v = snap((float) this.value, steps);
            this.setMessage(Component.literal(labelFn.apply(v)));
        }

        @Override
        protected void applyValue() {
            float v = snap((float) this.value, steps);
            applyFn.accept(v);
        }
    }
}
