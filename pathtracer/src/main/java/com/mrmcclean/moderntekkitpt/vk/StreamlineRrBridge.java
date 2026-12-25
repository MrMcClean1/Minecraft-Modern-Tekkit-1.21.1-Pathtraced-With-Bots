package com.mrmcclean.moderntekkitpt.vk;

import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Clean, zero-bloat NVIDIA Streamline 2.14.16+ DLSS Ray Reconstruction runtime probe & status bridge.
 * Detects `sl.interposer.dll` + `sl.dlss_d.dll` + `nvngx_dlssd.dll` in `<gameDir>/nvidia/bin` (or `betapt-nvidia`),
 * automatically falling back to ReSTIR GI + SVGF when the optional Streamline DLSS-RR DLLs are not present.
 */
public final class StreamlineRrBridge {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitPT-StreamlineRR");

    private static volatile boolean probed = false;
    private static volatile boolean interposerFound = false;
    private static volatile boolean dlssRrDllsFound = false;
    private static volatile Path detectedBinDir = null;

    private StreamlineRrBridge() {}

    public static synchronized void probe() {
        if (probed) return;
        probed = true;
        Path gameDir = safeGameDir();
        Path[] candidates = new Path[]{
                gameDir.resolve("nvidia").resolve("bin"),
                gameDir.resolve("betapt-nvidia"),
                gameDir.resolve("..").resolve("nvidia").resolve("bin"),
        };
        for (Path dir : candidates) {
            if (dir != null && Files.isDirectory(dir)) {
                boolean hasInterposer = Files.isRegularFile(dir.resolve("sl.interposer.dll"));
                boolean hasDlssD = Files.isRegularFile(dir.resolve("sl.dlss_d.dll"))
                        && Files.isRegularFile(dir.resolve("nvngx_dlssd.dll"));
                if (hasInterposer) {
                    interposerFound = true;
                    detectedBinDir = dir;
                    dlssRrDllsFound = hasDlssD;
                    break;
                }
            }
        }
        LOG.info("Streamline DLSS-RR probe: interposer={}, dlssRrDlls={}, dir={} (auto-fallback=ReSTIR+SVGF)",
                interposerFound, dlssRrDllsFound, detectedBinDir);
    }

    private static Path safeGameDir() {
        try {
            return FMLPaths.GAMEDIR.get();
        } catch (Throwable ignored) {
            return Path.of(".");
        }
    }

    public static boolean isInterposerFound() {
        if (!probed) probe();
        return interposerFound;
    }

    public static boolean isDlssRrReady() {
        if (!probed) probe();
        return interposerFound && dlssRrDllsFound;
    }

    public static String statusLabel(boolean enabled) {
        if (!probed) probe();
        if (!enabled) return "OFF (SVGF)";
        if (dlssRrDllsFound) return "DLSS-RR Ready";
        if (interposerFound) return "Auto->SVGF (add sl.dlss_d.dll)";
        return "Auto->SVGF";
    }
}
