package com.mrmcclean.moderntekkitbots.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mrmcclean.moderntekkitbots.ModernTekkitBots;
import com.mrmcclean.moderntekkitbots.net.BotPositionsPayload;
import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.IClientPlugin;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.client.display.MarkerOverlay;
import journeymap.api.v2.client.model.MapImage;
import journeymap.api.v2.client.model.TextProperties;
import journeymap.api.v2.common.JourneyMapPlugin;
import journeymap.api.v2.common.event.ClientEventRegistry;
import journeymap.api.v2.common.option.BooleanOption;
import journeymap.api.v2.common.option.OptionCategory;
import journeymap.api.v2.common.waypoint.Waypoint;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Soft-dependency JourneyMap 6.0 (API v2.0.0) client plugin for Modern Tekkit Bots.
 * Adds toggleable options directly inside JourneyMap's Options -> Mod Options menu and displays
 * live moving cyan markers for Ada, Steve, and Brock on both the Minimap and Fullscreen Map.
 */
@JourneyMapPlugin(apiVersion = "2.0.0")
public final class JourneyMapBotPlugin implements IClientPlugin {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitMap");

    private static volatile IClientAPI activeApi;
    private IClientAPI api;
    private BooleanOption optShowBots;
    private BooleanOption optShowLabels;
    private MapImage botIcon;

    @Override
    public String getModId() {
        return ModernTekkitBots.MOD_ID;
    }

    @Override
    public void initialize(IClientAPI jmClientApi) {
        this.api = jmClientApi;
        activeApi = jmClientApi;
        this.botIcon = buildBotMarkerIcon();

        ClientEventRegistry.OPTIONS_REGISTRY_EVENT.subscribe(ModernTekkitBots.MOD_ID, event -> {
            OptionCategory cat = new OptionCategory(
                    ModernTekkitBots.MOD_ID,
                    "AI Companion Bots (Ada, Steve, Brock)",
                    "Configure how ATM10 AI companion bots appear on the minimap and fullscreen map."
            );
            this.optShowBots = new BooleanOption(cat, "showBotsOnMinimap", "Show AI Bots on Minimap", true, true);
            this.optShowLabels = new BooleanOption(cat, "showBotLabels", "Show Bot Names & Goals", true);
        });

        ClientEventRegistry.MAPPING_EVENT.subscribe(ModernTekkitBots.MOD_ID, event -> refreshMarkers());
        BotPositionsPayload.setClientUpdateHook(this::refreshMarkers);
        LOG.info("Registered JourneyMap v2 plugin for AI companion bot markers & minimap options.");
    }

    /** Removes all JourneyMap death markers (both local and server-managed) in one click. */
    public static int clearAllDeathMarkers() {
        IClientAPI jm = activeApi;
        if (jm == null) return 0;
        int removed = 0;
        try {
            List<? extends Waypoint> all = jm.getAllWaypoints();
            if (all != null) {
                for (Waypoint wp : new ArrayList<>(all)) {
                    if (wp == null) continue;
                    String name = wp.getName() != null ? wp.getName().toLowerCase(Locale.ROOT) : "";
                    String grp = wp.getGroupId() != null ? wp.getGroupId().toLowerCase(Locale.ROOT) : "";
                    if (name.startsWith("death") || grp.contains("death")) {
                        String mid = (wp.getModId() != null && !wp.getModId().isEmpty()) ? wp.getModId() : "journeymap";
                        jm.removeWaypoint(mid, wp);
                        removed++;
                    }
                }
            }
        } catch (Throwable t) {
            LOG.warn("Could not clear JourneyMap death waypoints: {}", t.toString());
        }
        return removed;
    }

    private void refreshMarkers() {
        if (api == null) return;
        try {
            api.removeAll(ModernTekkitBots.MOD_ID);
            boolean jmEnabled = (optShowBots == null) || Boolean.TRUE.equals(optShowBots.get());
            if (!jmEnabled || !BotPositionsPayload.clientShowOnMinimap) {
                return;
            }
            boolean showLabels = (optShowLabels == null) || Boolean.TRUE.equals(optShowLabels.get());
            List<BotPositionsPayload.BotMarker> bots = BotPositionsPayload.clientBots;
            if (bots == null || bots.isEmpty()) return;

            for (BotPositionsPayload.BotMarker b : bots) {
                ResourceKey<Level> dim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(b.dimension()));
                MarkerOverlay marker = new MarkerOverlay(
                        ModernTekkitBots.MOD_ID,
                        new BlockPos(b.x(), b.y(), b.z()),
                        botIcon
                );
                marker.setDimension(dim);
                marker.setOverlayGroupName("AI Companion Bots");
                marker.setActiveUIs(Context.UI.Minimap, Context.UI.Fullscreen);
                String goalSuffix = (b.goal() != null && !b.goal().isEmpty() && !"idle".equals(b.goal()))
                        ? " (" + b.goal() + ")" : "";
                marker.setTitle("[Bot] " + b.name() + goalSuffix + "\n" + b.x() + ", " + b.y() + ", " + b.z());
                if (showLabels) {
                    marker.setLabel("[Bot] " + b.name());
                    TextProperties tp = new TextProperties()
                            .setColor(0x55FFFF)
                            .setBackgroundColor(0x0B1524)
                            .setBackgroundOpacity(0.75f)
                            .setScale(1.0f);
                    marker.setTextProperties(tp);
                }
                api.show(marker);
            }
        } catch (Throwable t) {
            LOG.debug("JourneyMap bot marker refresh skipped: {}", t.toString());
        }
    }

    private static MapImage buildBotMarkerIcon() {
        NativeImage img = new NativeImage(16, 16, true);
        // Clean cyan diamond/player badge with dark border (ABGR format in NativeImage)
        int border = 0xFF1A1008;
        int fill = 0xFFFFFF55;   // bright cyan (#55FFFF in ABGR)
        int center = 0xFFFFFFFF; // crisp white core
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int dist = Math.abs(x - 7) + Math.abs(y - 7);
                if (dist <= 2) img.setPixelRGBA(x, y, center);
                else if (dist <= 5) img.setPixelRGBA(x, y, fill);
                else if (dist == 6) img.setPixelRGBA(x, y, border);
                else img.setPixelRGBA(x, y, 0x00000000);
            }
        }
        return new MapImage(img).setDisplayWidth(14).setDisplayHeight(14).centerAnchors();
    }
}
