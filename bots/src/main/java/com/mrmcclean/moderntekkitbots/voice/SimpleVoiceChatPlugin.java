package com.mrmcclean.moderntekkitbots.voice;

import com.mrmcclean.moderntekkitbots.ModernTekkitBots;
import de.maxhenkel.voicechat.api.ForgeVoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Live Simple Voice Chat (NeoForge 1.21.1) plugin entrypoint.
 * Decodes incoming 48kHz Opus microphone frames per player and streams them directly into
 * Rust `bot-voice` (VAD + 48kHz->16kHz FIR decimation) -> local `whisper-cli.exe` -> AI companion bots.
 * Soft dependency only: never loaded unless Simple Voice Chat (`voicechat`) is present at runtime.
 */
@ForgeVoicechatPlugin
public final class SimpleVoiceChatPlugin implements VoicechatPlugin {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitVoice");
    private final Map<UUID, OpusDecoder> decoders = new ConcurrentHashMap<>();

    @Override
    public String getPluginId() {
        return ModernTekkitBots.MOD_ID;
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(MicrophonePacketEvent.class, this::onMicrophonePacket);
        registration.registerEvent(PlayerDisconnectedEvent.class, this::onPlayerDisconnected);
        LOG.info("Registered live Simple Voice Chat -> Rust VAD -> Whisper bot voice plugin.");
    }

    private void onPlayerDisconnected(PlayerDisconnectedEvent event) {
        OpusDecoder dec = decoders.remove(event.getPlayerUuid());
        if (dec != null) {
            try { dec.close(); } catch (Throwable ignored) {}
        }
    }

    private void onMicrophonePacket(MicrophonePacketEvent event) {
        if (event.getSenderConnection() == null || event.getSenderConnection().getPlayer() == null) return;
        byte[] opus = event.getPacket().getOpusEncodedData();
        if (opus == null || opus.length == 0) return;

        UUID playerUuid = event.getSenderConnection().getPlayer().getUuid();
        VoicechatServerApi api = event.getVoicechat();
        OpusDecoder decoder = decoders.computeIfAbsent(playerUuid, id -> api.createDecoder());
        if (decoder == null) return;

        try {
            short[] pcm48k = decoder.decode(opus);
            if (pcm48k != null && pcm48k.length > 0) {
                ModernTekkitBots.onVoicePcm48k(playerUuid, pcm48k);
            }
        } catch (Throwable ignored) {}
    }
}
