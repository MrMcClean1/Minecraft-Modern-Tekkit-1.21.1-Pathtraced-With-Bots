package com.mrmcclean.moderntekkitpt;

import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Full live in-game Path Tracer settings ported from BetaPT / TekkitSMP-PT onto Minecraft 1.21.1 NeoForge.
 * Supports shared settings OR per-dimension overrides (Overworld, Nether, End, Twilight Forest, The Aether, etc.).
 * Persists to `.minecraft/config/moderntekkitpt-settings.properties`.
 */
public final class PtSettings121 {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitPT-Settings");

    public static final int DENOISER_STANDARD = 0;
    public static final int DENOISER_ADVANCED = 1;

    public static final int REFLECT_OFF = 0;
    public static final int REFLECT_WATER = 1;
    public static final int REFLECT_ALL = 2;

    public static final int HELD_OFF = 0;
    public static final int HELD_MINE = 1;
    public static final int HELD_EVERYONE = 2;

    public static final int F5_BEHIND = 0;
    public static final int F5_SHOULDER_RIGHT = 1;
    public static final int F5_SHOULDER_LEFT = 2;

    public static final float DEFAULT_REALISM = 0.70f;
    public static final float DEFAULT_CLOUD_SHADOWS = 0.35f;

    public static final PtSettings121 INSTANCE = new PtSettings121();

    // Main Path Tracer Options (matching BetaPT / TekkitSMP-PT)
    public boolean denoise = true;
    public int denoiserMode = DENOISER_ADVANCED;
    public float realism = DEFAULT_REALISM;          // 0.0 = Beta, 1.0 = Realistic
    public float brightness = 1.0f;                  // 0.50 .. 2.00
    public float renderScale = 1.0f;                 // 0.50 .. 1.00
    public float sharpen = 0.35f;                    // 0.00 .. 1.00
    public boolean entityShadows = true;             // Path-traced mobs & entities
    public boolean useNvidiaSer = true;              // NVIDIA SER (vkpath_ser.spv)
    public float cloudShadows = DEFAULT_CLOUD_SHADOWS; // 0.00 .. 1.00
    public int traceDistance = 0;                    // 0 = Auto, else 32..248 blocks
    public int bounces = 2;                          // 1..3
    public boolean fastLeaves = false;               // false = Fancy, true = Fast
    public int heldLights = HELD_EVERYONE;           // All / Yours / OFF
    public int reflections = REFLECT_WATER;          // All / Water / OFF
    public boolean dhBlend = true;                   // Seamless Distant Horizons far LOD blend
    public boolean restirGi = true;                  // ReSTIR DI/GI stratified 16-candidate RIS + spatiotemporal reuse
    public boolean dlssRayReconstruction = true;     // Streamline DLSS-RR (auto-fallback to ReSTIR+SVGF if DLL absent)
    public int thirdPersonStyle = F5_BEHIND; // 0=Centered (default aligned), 1=Shoulder Right (aim-converged), 2=Shoulder Left
    public float shoulderOffset = 0.55f;     // Over-the-shoulder side camera offset (blocks)
    public float shoulderLiftY = 0.08f;      // Subtle shoulder camera vertical lift (blocks)
    public float wallClipPadding = 0.18f;    // Wall collision clearance for shoulder camera
    public boolean aimConvergenceEnabled = true;
    public float defaultAimDistance = 5.5f;  // Fallback convergence distance when looking at sky
    public float minAimDistance = 2.0f;      // Minimum convergence distance clamp
    public float maxAimDistance = 16.0f;     // Maximum convergence distance clamp
    public float aimConvergeSmoothing = 0.25f; // Per-frame reach smoothing factor (0.05..1.0)

    // Effects Page (Path Tracer > Effects...)
    public boolean fxWet = true;
    public boolean fxHaze = true;
    public boolean fxGodRays = true;
    public boolean fxSparkle = true;
    public boolean fxWaving = true;
    public boolean fxWaves = true;
    public boolean fxCinematic = true;
    public boolean darkNights = false;
    public boolean machineLights = true;
    public boolean autoExposure = true;
    public boolean bloom = true;

    public enum StylePreset {
        BETA("Beta", 0.0f, false, false, false, false, false, false, false, true, false),
        FAITHFUL("Faithful", 0.50f, true, false, true, false, false, true, false, false, true),
        REALISTIC("Realistic", 1.0f, true, true, true, true, true, true, true, false, true);

        public final String label;
        final float realism;
        final boolean wet, haze, godRays, sparkle, waving, waves, cinematic, darkNights, bloom;

        StylePreset(String label, float realism, boolean wet, boolean haze, boolean godRays, boolean sparkle,
                    boolean waving, boolean waves, boolean cinematic, boolean darkNights, boolean bloom) {
            this.label = label;
            this.realism = realism;
            this.wet = wet;
            this.haze = haze;
            this.godRays = godRays;
            this.sparkle = sparkle;
            this.waving = waving;
            this.waves = waves;
            this.cinematic = cinematic;
            this.darkNights = darkNights;
            this.bloom = bloom;
        }

        public void apply(PtSettings121 s) {
            s.realism = realism;
            s.fxWet = wet;
            s.fxHaze = haze;
            s.fxGodRays = godRays;
            s.fxSparkle = sparkle;
            s.fxWaving = waving;
            s.fxWaves = waves;
            s.fxCinematic = cinematic;
            s.darkNights = darkNights;
            s.bloom = bloom;
        }

        public boolean matches(PtSettings121 s) {
            return Math.abs(s.realism - realism) < 0.02f
                    && s.fxWet == wet && s.fxHaze == haze && s.fxGodRays == godRays
                    && s.fxSparkle == sparkle && s.fxWaving == waving && s.fxWaves == waves
                    && s.fxCinematic == cinematic && s.darkNights == darkNights && s.bloom == bloom;
        }

        public static StylePreset of(PtSettings121 s) {
            for (StylePreset p : values()) {
                if (p.matches(s)) return p;
            }
            return null;
        }
    }

    public enum QualityPreset {
        VERY_LOW("Very Low", 0.50f, 64, 1, DENOISER_STANDARD, REFLECT_OFF, false, true),
        LOW("Low", 0.60f, 96, 1, DENOISER_STANDARD, REFLECT_WATER, false, true),
        MEDIUM("Medium", 0.75f, 128, 1, DENOISER_ADVANCED, REFLECT_WATER, true, false),
        HIGH("High", 0.85f, 192, 2, DENOISER_ADVANCED, REFLECT_WATER, true, false),
        VERY_HIGH("Very High", 1.00f, 248, 2, DENOISER_ADVANCED, REFLECT_ALL, true, false),
        ULTRA("Ultra", 1.00f, 248, 3, DENOISER_ADVANCED, REFLECT_ALL, true, false);

        public final String label;
        final float scale;
        final int distance, bounces, denoiser, reflections;
        final boolean mobs, fastLeaves;

        QualityPreset(String label, float scale, int distance, int bounces, int denoiser, int reflections, boolean mobs, boolean fastLeaves) {
            this.label = label;
            this.scale = scale;
            this.distance = distance;
            this.bounces = bounces;
            this.denoiser = denoiser;
            this.reflections = reflections;
            this.mobs = mobs;
            this.fastLeaves = fastLeaves;
        }

        public void apply(PtSettings121 s) {
            s.renderScale = scale;
            s.traceDistance = distance;
            s.bounces = bounces;
            s.denoise = true;
            s.denoiserMode = denoiser;
            s.reflections = reflections;
            s.entityShadows = mobs;
            s.fastLeaves = fastLeaves;
        }

        public boolean matches(PtSettings121 s) {
            return Math.abs(s.renderScale - scale) < 0.01f
                    && s.traceDistance == distance && s.bounces == bounces && s.denoise
                    && s.denoiserMode == denoiser && s.reflections == reflections
                    && s.entityShadows == mobs && s.fastLeaves == fastLeaves;
        }

        public static QualityPreset of(PtSettings121 s) {
            for (QualityPreset q : values()) {
                if (q.matches(s)) return q;
            }
            return null;
        }
    }

    private Properties global = new Properties();
    private final Map<String, Properties> dims = new TreeMap<>();
    private String activeDimKey = null;
    private String activeDimLabel = null;

    private PtSettings121() {}

    public void resetDefaults() {
        denoise = true;
        denoiserMode = DENOISER_ADVANCED;
        realism = DEFAULT_REALISM;
        brightness = 1.0f;
        renderScale = 1.0f;
        sharpen = 0.35f;
        entityShadows = true;
        useNvidiaSer = true;
        cloudShadows = DEFAULT_CLOUD_SHADOWS;
        traceDistance = 0;
        bounces = 2;
        fastLeaves = false;
        heldLights = HELD_EVERYONE;
        reflections = REFLECT_WATER;
        dhBlend = true;
        restirGi = true;
        dlssRayReconstruction = true;
        thirdPersonStyle = F5_BEHIND;
        shoulderOffset = 0.55f;
        shoulderLiftY = 0.08f;
        wallClipPadding = 0.18f;
        aimConvergenceEnabled = true;
        defaultAimDistance = 5.5f;
        minAimDistance = 2.0f;
        maxAimDistance = 16.0f;
        aimConvergeSmoothing = 0.25f;
        fxWet = true;
        fxHaze = true;
        fxGodRays = true;
        fxSparkle = true;
        fxWaving = true;
        fxWaves = true;
        fxCinematic = true;
        darkNights = false;
        machineLights = true;
        autoExposure = true;
        bloom = true;
    }

    private static Path file() {
        try {
            return FMLPaths.CONFIGDIR.get().resolve("moderntekkitpt-settings.properties");
        } catch (Throwable ignored) {
            return Path.of("config", "moderntekkitpt-settings.properties");
        }
    }

    public synchronized void load() {
        Path f = file();
        if (!Files.exists(f)) {
            global = capture();
            return;
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(f)) {
            p.load(r);
        } catch (Exception e) {
            LOG.warn("Could not read {}: {}", f, e.toString());
            global = capture();
            return;
        }
        Properties g = new Properties();
        dims.clear();
        for (String k : p.stringPropertyNames()) {
            if (!k.startsWith("dim.")) {
                g.setProperty(k, p.getProperty(k));
                continue;
            }
            int dot = k.indexOf('.', 4);
            if (dot < 0) continue;
            dims.computeIfAbsent(k.substring(4, dot), x -> new Properties())
                    .setProperty(k.substring(dot + 1), p.getProperty(k));
        }
        apply(g);
        global = capture();
        LOG.info("Loaded Path Tracer settings from {} ({} per-dimension overrides)", f.getFileName(), dims.size());
    }

    public synchronized void save() {
        storeShowing();
        Properties out = new Properties();
        for (String k : global.stringPropertyNames()) {
            out.setProperty(k, global.getProperty(k));
        }
        for (var e : dims.entrySet()) {
            for (String k : e.getValue().stringPropertyNames()) {
                out.setProperty("dim." + e.getKey() + "." + k, e.getValue().getProperty(k));
            }
        }
        Path f = file();
        try {
            if (f.getParent() != null) Files.createDirectories(f.getParent());
            try (Writer w = Files.newBufferedWriter(f)) {
                out.store(w, "ATM10 Path Tracer in-game settings (Pause / Options / Video Settings > Path Tracer...). dim.<id>.* = per-dimension override");
            }
        } catch (Exception e) {
            LOG.warn("Could not save {}: {}", f, e.toString());
        }
    }

    public synchronized void onDimension(String dimLocation) {
        if (dimLocation == null || dimLocation.isBlank()) return;
        String key = sanitizeKey(dimLocation);
        if (key.equals(activeDimKey)) return;
        if (activeDimKey != null) {
            storeShowing();
        }
        activeDimKey = key;
        activeDimLabel = prettyDimensionName(dimLocation);
        Properties own = dims.get(key);
        if (own != null) {
            own.setProperty("name", activeDimLabel);
            apply(own);
        } else {
            apply(global);
        }
    }

    public synchronized boolean inDimension() {
        return activeDimKey != null;
    }

    public synchronized boolean ownSettings() {
        return activeDimKey != null && dims.containsKey(activeDimKey);
    }

    public synchronized String activeDimensionName() {
        return activeDimLabel != null ? activeDimLabel : "this dimension";
    }

    public synchronized void setOwnSettings(boolean own) {
        if (activeDimKey == null) return;
        if (own) {
            Properties p = capture();
            if (activeDimLabel != null) p.setProperty("name", activeDimLabel);
            dims.put(activeDimKey, p);
        } else {
            dims.remove(activeDimKey);
            apply(global);
        }
    }

    public synchronized List<String> otherDimensionsWithOwnSettings() {
        List<String> out = new ArrayList<>();
        for (var e : dims.entrySet()) {
            if (!e.getKey().equals(activeDimKey)) {
                out.add(e.getValue().getProperty("name", e.getKey()));
            }
        }
        return out;
    }

    private void storeShowing() {
        if (ownSettings()) {
            Properties p = capture();
            if (activeDimLabel != null) p.setProperty("name", activeDimLabel);
            dims.put(activeDimKey, p);
        } else {
            global = capture();
        }
    }

    private Properties capture() {
        Properties p = new Properties();
        p.setProperty("denoise", Boolean.toString(denoise));
        p.setProperty("denoiser", denoiserMode == DENOISER_STANDARD ? "standard" : "advanced");
        p.setProperty("look.realism", Float.toString(realism));
        p.setProperty("brightness", Float.toString(brightness));
        p.setProperty("renderScale", Float.toString(renderScale));
        p.setProperty("sharpen", Float.toString(sharpen));
        p.setProperty("mobShadows", Boolean.toString(entityShadows));
        p.setProperty("ser", Boolean.toString(useNvidiaSer));
        p.setProperty("cloudShadows", Float.toString(cloudShadows));
        p.setProperty("traceDistance", Integer.toString(traceDistance));
        p.setProperty("bounces", Integer.toString(bounces));
        p.setProperty("leaves", fastLeaves ? "fast" : "fancy");
        p.setProperty("heldLights", Integer.toString(heldLights));
        p.setProperty("reflections", Integer.toString(reflections));
        p.setProperty("dhBlend", Boolean.toString(dhBlend));
        p.setProperty("restirGi", Boolean.toString(restirGi));
        p.setProperty("dlssRayReconstruction", Boolean.toString(dlssRayReconstruction));
        p.setProperty("camera.f5Style", Integer.toString(thirdPersonStyle));
        p.setProperty("camera.shoulderOffset", Float.toString(shoulderOffset));
        p.setProperty("camera.shoulderLiftY", Float.toString(shoulderLiftY));
        p.setProperty("camera.wallClipPadding", Float.toString(wallClipPadding));
        p.setProperty("camera.aimConvergenceEnabled", Boolean.toString(aimConvergenceEnabled));
        p.setProperty("camera.defaultAimDistance", Float.toString(defaultAimDistance));
        p.setProperty("camera.minAimDistance", Float.toString(minAimDistance));
        p.setProperty("camera.maxAimDistance", Float.toString(maxAimDistance));
        p.setProperty("camera.aimConvergeSmoothing", Float.toString(aimConvergeSmoothing));
        p.setProperty("fx.wet", Boolean.toString(fxWet));
        p.setProperty("fx.rainHaze", Boolean.toString(fxHaze));
        p.setProperty("fx.godRays", Boolean.toString(fxGodRays));
        p.setProperty("fx.snowSparkle", Boolean.toString(fxSparkle));
        p.setProperty("fx.wavingPlants", Boolean.toString(fxWaving));
        p.setProperty("fx.waterWaves", Boolean.toString(fxWaves));
        p.setProperty("fx.cinematic", Boolean.toString(fxCinematic));
        p.setProperty("nights.dark", Boolean.toString(darkNights));
        p.setProperty("fx.machineLight", Boolean.toString(machineLights));
        p.setProperty("fx.autoExposure", Boolean.toString(autoExposure));
        p.setProperty("fx.bloom", Boolean.toString(bloom));
        return p;
    }

    private void apply(Properties p) {
        try {
            denoise = bool(p, "denoise", denoise);
            denoiserMode = "standard".equalsIgnoreCase(p.getProperty("denoiser", denoiserMode == DENOISER_STANDARD ? "standard" : "advanced").trim())
                    ? DENOISER_STANDARD : DENOISER_ADVANCED;
            realism = clamp(flt(p, "look.realism", realism), 0f, 1f);
            brightness = clamp(flt(p, "brightness", brightness), 0.5f, 2.0f);
            renderScale = clamp(flt(p, "renderScale", renderScale), 0.5f, 1.0f);
            sharpen = clamp(flt(p, "sharpen", sharpen), 0f, 1f);
            entityShadows = bool(p, "mobShadows", entityShadows);
            useNvidiaSer = bool(p, "ser", useNvidiaSer);
            cloudShadows = clamp(flt(p, "cloudShadows", cloudShadows), 0f, 1f);
            traceDistance = Math.max(0, Math.min(248, integer(p, "traceDistance", traceDistance)));
            bounces = Math.max(1, Math.min(3, integer(p, "bounces", bounces)));
            fastLeaves = "fast".equalsIgnoreCase(p.getProperty("leaves", fastLeaves ? "fast" : "fancy").trim());
            heldLights = Math.max(0, Math.min(2, integer(p, "heldLights", heldLights)));
            reflections = Math.max(0, Math.min(2, integer(p, "reflections", reflections)));
            dhBlend = bool(p, "dhBlend", dhBlend);
            restirGi = bool(p, "restirGi", restirGi);
            dlssRayReconstruction = bool(p, "dlssRayReconstruction", dlssRayReconstruction);
            thirdPersonStyle = Math.max(0, Math.min(2, integer(p, "camera.f5Style", thirdPersonStyle)));
            shoulderOffset = clamp(flt(p, "camera.shoulderOffset", shoulderOffset), 0.15f, 1.5f);
            shoulderLiftY = clamp(flt(p, "camera.shoulderLiftY", shoulderLiftY), -0.5f, 1.0f);
            wallClipPadding = clamp(flt(p, "camera.wallClipPadding", wallClipPadding), 0.05f, 0.5f);
            aimConvergenceEnabled = bool(p, "camera.aimConvergenceEnabled", aimConvergenceEnabled);
            defaultAimDistance = clamp(flt(p, "camera.defaultAimDistance", defaultAimDistance), 1.5f, 32.0f);
            minAimDistance = clamp(flt(p, "camera.minAimDistance", minAimDistance), 0.5f, 16.0f);
            maxAimDistance = clamp(flt(p, "camera.maxAimDistance", maxAimDistance), Math.max(2.0f, minAimDistance), 64.0f);
            aimConvergeSmoothing = clamp(flt(p, "camera.aimConvergeSmoothing", aimConvergeSmoothing), 0.05f, 1.0f);
            fxWet = bool(p, "fx.wet", fxWet);
            fxHaze = bool(p, "fx.rainHaze", fxHaze);
            fxGodRays = bool(p, "fx.godRays", fxGodRays);
            fxSparkle = bool(p, "fx.snowSparkle", fxSparkle);
            fxWaving = bool(p, "fx.wavingPlants", fxWaving);
            fxWaves = bool(p, "fx.waterWaves", fxWaves);
            fxCinematic = bool(p, "fx.cinematic", fxCinematic);
            darkNights = bool(p, "nights.dark", darkNights);
            machineLights = bool(p, "fx.machineLight", machineLights);
            autoExposure = bool(p, "fx.autoExposure", autoExposure);
            bloom = bool(p, "fx.bloom", bloom);
        } catch (Exception e) {
            LOG.warn("Bad value in Path Tracer settings: {}", e.toString());
        }
    }

    private static String sanitizeKey(String dimLoc) {
        return dimLoc.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
    }

    public static String prettyDimensionName(String dimLoc) {
        if (dimLoc == null) return "this dimension";
        if ("minecraft:overworld".equals(dimLoc)) return "Overworld";
        if ("minecraft:the_nether".equals(dimLoc)) return "Nether";
        if ("minecraft:the_end".equals(dimLoc)) return "The End";
        if (dimLoc.contains("twilight")) return "Twilight Forest";
        if (dimLoc.contains("aether")) return "The Aether";
        String path = dimLoc.contains(":") ? dimLoc.substring(dimLoc.indexOf(':') + 1) : dimLoc;
        String[] parts = path.split("[_/]+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.isEmpty() ? dimLoc : sb.toString();
    }

    private static boolean bool(Properties p, String k, boolean def) {
        String v = p.getProperty(k);
        return v == null ? def : Boolean.parseBoolean(v.trim());
    }

    private static float flt(Properties p, String k, float def) {
        String v = p.getProperty(k);
        if (v == null) return def;
        try { return Float.parseFloat(v.trim()); } catch (NumberFormatException ignored) { return def; }
    }

    private static int integer(Properties p, String k, int def) {
        String v = p.getProperty(k);
        if (v == null) return def;
        try { return Integer.parseInt(v.trim()); } catch (NumberFormatException ignored) { return def; }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
