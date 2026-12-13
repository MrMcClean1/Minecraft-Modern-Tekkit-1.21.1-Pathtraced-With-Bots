package com.mrmcclean.moderntekkitbots.voice;

import com.mrmcclean.moderntekkitbots.BotConfig;
import com.mrmcclean.moderntekkitbots.ffi.RustCore;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * Soft-dependency bridge for Simple Voice Chat (`voicechat` mod on NeoForge 1.21.1).
 * Streams decoded 48kHz mono PCM frames per player into Rust `bot-voice` (VAD + 48kHz->16kHz FIR decimation)
 * and invokes local `whisper-cli` asynchronously once an utterance completes.
 */
public final class VoiceChatBridge {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitVoice");
    private final Map<UUID, Long> rustBuffers = new ConcurrentHashMap<>();
    private final Path gameDir;
    private final BiConsumer<UUID, String> onTranscript;

    public VoiceChatBridge(Path gameDir, BiConsumer<UUID, String> onTranscript) {
        this.gameDir = gameDir;
        this.onTranscript = onTranscript;
    }

    public boolean isSimpleVoiceChatPresent() {
        return ModList.get().isLoaded("voicechat");
    }

    /**
     * Feed one decoded 48kHz mono PCM frame (typically 960 samples = 20 ms from Simple Voice Chat's OpusDecoder).
     * When Rust VAD detects end-of-utterance, drains 16kHz PCM and dispatches async STT.
     */
    public void onPlayerPcm48k(UUID playerId, short[] pcm48k) {
        if (!BotConfig.VOICE_BRIDGE_ENABLED.get() || !RustCore.isAvailable()) return;
        long handle = rustBuffers.computeIfAbsent(playerId, id -> RustCore.voiceCreate());
        if (handle == 0) return;

        if (RustCore.voicePushPcm48k(handle, pcm48k)) {
            short[] pcm16k = RustCore.voiceDrainPcm16k(handle);
            if (pcm16k.length >= 1600) {
                transcribeAsync(playerId, pcm16k);
            }
        }
    }

    private void transcribeAsync(UUID playerId, short[] pcm16k) {
        Path whisperExe = gameDir.resolve(BotConfig.WHISPER_CLI_PATH.get());
        Path model = gameDir.resolve(BotConfig.WHISPER_MODEL_PATH.get());
        if (!Files.isRegularFile(whisperExe) || !Files.isRegularFile(model)) {
            LOG.debug("Skipping Whisper STT (missing {} or {})", whisperExe, model);
            return;
        }
        CompletableFuture.runAsync(() -> {
            Path wav = null;
            try {
                wav = Files.createTempFile("mt-voice-", ".wav");
                Files.write(wav, encodeWav16kMono(pcm16k));
                Process p = new ProcessBuilder(
                        whisperExe.toString(),
                        "-m", model.toString(),
                        "-f", wav.toString(),
                        "-nt", "--no-prints"
                ).redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes()).trim();
                p.waitFor();
                if (!out.isEmpty() && !out.equalsIgnoreCase("[BLANK_AUDIO]")) {
                    onTranscript.accept(playerId, out);
                }
            } catch (Exception e) {
                LOG.debug("Whisper STT error: {}", e.getMessage());
            } finally {
                if (wav != null) {
                    try { Files.deleteIfExists(wav); } catch (IOException ignored) {}
                }
            }
        });
    }

    public void shutdown() {
        for (Long h : rustBuffers.values()) {
            RustCore.voiceDestroy(h);
        }
        rustBuffers.clear();
    }

    /** Encodes 16kHz 16-bit mono PCM into a standard RIFF WAV byte array for whisper.cpp. */
    public static byte[] encodeWav16kMono(short[] samples) throws IOException {
        int dataBytes = samples.length * 2;
        ByteArrayOutputStream baos = new ByteArrayOutputStream(44 + dataBytes);
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeBytes("RIFF");
        writeLeInt(dos, 36 + dataBytes);
        dos.writeBytes("WAVEfmt ");
        writeLeInt(dos, 16);
        writeLeShort(dos, 1); // PCM
        writeLeShort(dos, 1); // mono
        writeLeInt(dos, 16000);
        writeLeInt(dos, 32000);
        writeLeShort(dos, 2);
        writeLeShort(dos, 16);
        dos.writeBytes("data");
        writeLeInt(dos, dataBytes);
        for (short s : samples) {
            writeLeShort(dos, s);
        }
        return baos.toByteArray();
    }

    private static void writeLeInt(DataOutputStream d, int v) throws IOException {
        d.writeByte(v & 0xFF);
        d.writeByte((v >> 8) & 0xFF);
        d.writeByte((v >> 16) & 0xFF);
        d.writeByte((v >> 24) & 0xFF);
    }

    private static void writeLeShort(DataOutputStream d, int v) throws IOException {
        d.writeByte(v & 0xFF);
        d.writeByte((v >> 8) & 0xFF);
    }
}
