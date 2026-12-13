package com.mrmcclean.moderntekkitbots.net;

import com.mrmcclean.moderntekkitbots.ModernTekkitBots;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S NeoForge 1.21.1 packet triggered by the Pack Options Menu and Hold-; Radial Wheel
 * so players can toggle Beta Survival, Timber, World Amounts, Bots, Museum, and Essentials
 * without ever typing commands.
 */
public record PackActionPayload(String action, String arg) implements CustomPacketPayload {
    public static final Type<PackActionPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(ModernTekkitBots.MOD_ID, "pack_action"));

    public static final StreamCodec<ByteBuf, PackActionPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, PackActionPayload::action,
            ByteBufCodecs.STRING_UTF8, PackActionPayload::arg,
            PackActionPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
