package com.mrmcclean.moderntekkitbots.net;

import com.mrmcclean.moderntekkitbots.ModernTekkitBots;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * Server -> Client live sync of active AI companion bot positions and visibility/silence toggles.
 * Drives JourneyMap minimap/fullscreen bot markers and Pack Options GUI toggle labels cleanly.
 */
public record BotPositionsPayload(
        boolean silentUnlessSpokenTo,
        boolean showInTabList,
        boolean showOnMinimap,
        int learningFlags,
        List<BotMarker> bots
) implements CustomPacketPayload {

    public static final int FLAG_PURE_AI = 1;
    public static final int FLAG_AUTO_LEARN = 2;
    public static final int FLAG_OVERNIGHT = 4;
    public static final int FLAG_CLEAR_DEATH_MARKS = 8;

    public record BotMarker(String name, String dimension, int x, int y, int z, String goal) {
        public static final StreamCodec<ByteBuf, BotMarker> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, BotMarker::name,
                ByteBufCodecs.STRING_UTF8, BotMarker::dimension,
                ByteBufCodecs.VAR_INT, BotMarker::x,
                ByteBufCodecs.VAR_INT, BotMarker::y,
                ByteBufCodecs.VAR_INT, BotMarker::z,
                ByteBufCodecs.STRING_UTF8, BotMarker::goal,
                BotMarker::new
        );
    }

    public static final Type<BotPositionsPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(ModernTekkitBots.MOD_ID, "bot_positions"));

    public static final StreamCodec<ByteBuf, BotPositionsPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, BotPositionsPayload::silentUnlessSpokenTo,
            ByteBufCodecs.BOOL, BotPositionsPayload::showInTabList,
            ByteBufCodecs.BOOL, BotPositionsPayload::showOnMinimap,
            ByteBufCodecs.VAR_INT, BotPositionsPayload::learningFlags,
            BotMarker.CODEC.apply(ByteBufCodecs.list(32)), BotPositionsPayload::bots,
            BotPositionsPayload::new
    );

    // Client-side live cache (updated safely from network thread via enqueueWork)
    public static volatile boolean clientSilent = true;
    public static volatile boolean clientShowInTab = true;
    public static volatile boolean clientShowOnMinimap = true;
    public static volatile boolean clientPureAi = false;
    public static volatile boolean clientAutoLearn = true;
    public static volatile boolean clientOvernight = false;
    public static volatile List<BotMarker> clientBots = new ArrayList<>();
    private static volatile Runnable onClientUpdate = null;
    private static volatile Runnable onClearDeathMarks = null;

    public static void setClientUpdateHook(Runnable hook) {
        onClientUpdate = hook;
    }

    public static void setClearDeathMarksHook(Runnable hook) {
        onClearDeathMarks = hook;
    }

    public static void applyClient(BotPositionsPayload p) {
        clientSilent = p.silentUnlessSpokenTo();
        clientShowInTab = p.showInTabList();
        clientShowOnMinimap = p.showOnMinimap();
        int f = p.learningFlags();
        clientPureAi = (f & FLAG_PURE_AI) != 0;
        clientAutoLearn = (f & FLAG_AUTO_LEARN) != 0;
        clientOvernight = (f & FLAG_OVERNIGHT) != 0;
        clientBots = List.copyOf(p.bots());
        if ((f & FLAG_CLEAR_DEATH_MARKS) != 0) {
            Runnable clearHook = onClearDeathMarks;
            if (clearHook != null) {
                try { clearHook.run(); } catch (Throwable ignored) {}
            }
        }
        Runnable hook = onClientUpdate;
        if (hook != null) {
            try { hook.run(); } catch (Throwable ignored) {}
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
