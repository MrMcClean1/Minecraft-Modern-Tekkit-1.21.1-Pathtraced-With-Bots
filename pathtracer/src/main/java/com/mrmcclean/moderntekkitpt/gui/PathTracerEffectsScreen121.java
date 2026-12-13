package com.mrmcclean.moderntekkitpt.gui;

import com.mrmcclean.moderntekkitpt.PtSettings121;
import com.mrmcclean.moderntekkitpt.vk.VulkanHardwareTracer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Path Tracer > Effects... : optional path tracing effects, each with its own live switch & hover tooltip.
 * Shared with Style presets (Beta / Faithful / Realistic) and per-dimension settings.
 */
public final class PathTracerEffectsScreen121 extends Screen {
    private final Screen parent;
    private final VulkanHardwareTracer tracer;
    private final Map<Button, String> helpMap = new LinkedHashMap<>();

    public PathTracerEffectsScreen121(Screen parent, VulkanHardwareTracer tracer) {
        super(Component.literal("Path Tracer Effects"));
        this.parent = parent;
        this.tracer = tracer;
    }

    @Override
    protected void init() {
        helpMap.clear();
        PtSettings121 s = PtSettings121.INSTANCE;
        int left = this.width / 2 - 155;
        int right = this.width / 2 + 5;
        int top = Math.max(30, Math.min(this.height / 6, this.height - 196));

        addToggle(left, top, () -> "Wet surfaces: " + onOff(s.fxWet),
                () -> s.fxWet = !s.fxWet,
                "Rain wets surfaces open to the sky so puddles reflect.");
        addToggle(right, top, () -> "Rain haze: " + onOff(s.fxHaze),
                () -> s.fxHaze = !s.fxHaze,
                "Rain pulls atmospheric fog closer during storms.");

        addToggle(left, top + 24, () -> "God rays: " + onOff(s.fxGodRays),
                () -> s.fxGodRays = !s.fxGodRays,
                "Volumetric sun shafts streaming through leaves and arches.");
        addToggle(right, top + 24, () -> "Snow sparkle: " + onOff(s.fxSparkle),
                () -> s.fxSparkle = !s.fxSparkle,
                "Snow and ice glint brightly in direct sunlight.");

        addToggle(left, top + 48, () -> "Waving plants: " + onOff(s.fxWaving),
                () -> s.fxWaving = !s.fxWaving,
                "Leaves, tall grass, flowers, and crops sway in the wind.");
        addToggle(right, top + 48, () -> "Water waves: " + onOff(s.fxWaves),
                () -> s.fxWaves = !s.fxWaves,
                "Animated water ripples so sky and sun reflections shimmer.");

        addToggle(left, top + 72, () -> "Cinematic shader: " + onOff(s.fxCinematic),
                () -> s.fxCinematic = !s.fxCinematic,
                "Volumetric clouds, valley mist, HDR bloom, and ACES grading.");
        addToggle(right, top + 72, () -> "Nights: " + (s.darkNights ? "Dark (Beta)" : "Bright"),
                () -> s.darkNights = !s.darkNights,
                "Dark dims ambient moonlight at night like classic Beta 1.7.3.");

        addToggle(left, top + 96, () -> "Machine light: " + onOff(s.machineLights),
                () -> s.machineLights = !s.machineLights,
                "Modded machines (Mekanism, Create, AE2, Powah, Furnaces) emit light.");
        addToggle(right, top + 96, () -> "Auto-Exposure: " + onOff(s.autoExposure),
                () -> { s.autoExposure = !s.autoExposure; tracer.invalidateHistory(); },
                "Eye adaptation keeps bright beaches warm and caves readable.");

        addToggle(left, top + 120, () -> "HDR Bloom: " + onOff(s.bloom),
                () -> s.bloom = !s.bloom,
                "Quarter-res anti-firefly glow around sun, torches, lava, and machines.");
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(right, top + 120, 150, 20).build());
    }

    private void addToggle(int x, int y, java.util.function.Supplier<String> label, Runnable toggle, String help) {
        Button b = Button.builder(Component.literal(label.get()), btn -> {
            toggle.run();
            btn.setMessage(Component.literal(label.get()));
        }).bounds(x, y, 150, 20).build();
        addRenderableWidget(b);
        helpMap.put(b, help);
    }

    private static String onOff(boolean v) {
        return v ? "ON" : "OFF";
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        int top = Math.max(30, Math.min(this.height / 6, this.height - 196));
        g.drawCenteredString(this.font, this.title, this.width / 2, Math.max(8, top - 16), 0xFFFFFF);

        String help = "Style presets set these too. Press Done on the main page to save.";
        for (var e : helpMap.entrySet()) {
            if (e.getKey().isMouseOver(mouseX, mouseY)) {
                help = e.getValue();
                break;
            }
        }
        g.drawCenteredString(this.font, Component.literal(help), this.width / 2, Math.min(this.height - 14, top + 150), 0xA8D8FF);
    }

    @Override
    public void onClose() {
        PtSettings121.INSTANCE.save();
        if (this.minecraft != null) {
            this.minecraft.setScreen(parent);
        }
    }
}
