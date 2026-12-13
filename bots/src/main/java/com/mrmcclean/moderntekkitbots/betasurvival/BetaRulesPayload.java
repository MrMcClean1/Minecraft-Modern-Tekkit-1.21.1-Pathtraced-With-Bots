package com.mrmcclean.moderntekkitbots.betasurvival;

import com.mrmcclean.moderntekkitbots.ModernTekkitBots;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C NeoForge 1.21.1 payload syncing the three independent Beta Survival toggles
 * (`betaNoHunger`, `betaNoSprint`, `betaCombat`) to clients for HUD and sprint-key behavior.
 */
public record BetaRulesPayload(boolean noHunger, boolean noSprint, boolean betaCombat) implements CustomPacketPayload {
    public static final Type<BetaRulesPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(ModernTekkitBots.MOD_ID, "beta_rules"));

    public static final StreamCodec<ByteBuf, BetaRulesPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, BetaRulesPayload::noHunger,
            ByteBufCodecs.BOOL, BetaRulesPayload::noSprint,
            ByteBufCodecs.BOOL, BetaRulesPayload::betaCombat,
            BetaRulesPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
