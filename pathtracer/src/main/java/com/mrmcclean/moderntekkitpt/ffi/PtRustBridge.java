package com.mrmcclean.moderntekkitpt.ffi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * Universal Java 21-25 FFM bridge into `rust_core.dll` `pt-engine` crate (zero preview bytecode lock-in):
 * - `mt_pt_probe_vulkan`: detects Vulkan 1.2+, VK_KHR_ray_tracing_pipeline, VK_NV_ray_tracing_invocation_reorder
 * - `mt_pt_pack_section`: off-heap greedy 3D AABB packer for Vulkan BLAS builds
 */
public final class PtRustBridge {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitPT-FFM");
    public static final long PACKED_AABB_BYTES = 16L;

    private static volatile boolean initialized = false;
    private static volatile boolean available = false;

    private static Class<?> clsArena, clsSegment, clsLayout, clsFuncDesc;
    private static Object layoutInt, layoutLong, layoutByte, layoutShort, layoutAddress;
    private static Method mArenaConfined, mArenaClose, mAllocIntArray, mAllocShortArray, mAllocBytes, mAllocAligned, mSegToByteArray;
    private static Object libraryArena;

    private static MethodHandle mhCreate, mhDestroy, mhProbeVulkan, mhPackSection;

    private PtRustBridge() {}

    public static synchronized boolean init(Path gameDir) {
        if (initialized) return available;
        initialized = true;
        try {
            Path libPath = locateOrExtract(gameDir);
            if (libPath == null) {
                LOG.warn("rust_core native library not found for ModernTekkitPT; Path B acceleration unavailable");
                return false;
            }
            clsArena = Class.forName("java.lang.foreign.Arena");
            clsSegment = Class.forName("java.lang.foreign.MemorySegment");
            clsLayout = Class.forName("java.lang.foreign.MemoryLayout");
            Class<?> clsValueLayout = Class.forName("java.lang.foreign.ValueLayout");
            clsFuncDesc = Class.forName("java.lang.foreign.FunctionDescriptor");
            Class<?> clsLookup = Class.forName("java.lang.foreign.SymbolLookup");
            Class<?> clsLinker = Class.forName("java.lang.foreign.Linker");

            layoutInt = clsValueLayout.getField("JAVA_INT").get(null);
            layoutLong = clsValueLayout.getField("JAVA_LONG").get(null);
            layoutByte = clsValueLayout.getField("JAVA_BYTE").get(null);
            layoutShort = clsValueLayout.getField("JAVA_SHORT").get(null);
            layoutAddress = clsValueLayout.getField("ADDRESS").get(null);

            mArenaConfined = clsArena.getMethod("ofConfined");
            mArenaClose = clsArena.getMethod("close");

            Class<?> clsOfByte = Class.forName("java.lang.foreign.ValueLayout$OfByte");
            Class<?> clsOfShort = Class.forName("java.lang.foreign.ValueLayout$OfShort");
            Class<?> clsOfInt = Class.forName("java.lang.foreign.ValueLayout$OfInt");

            mAllocIntArray = findMethod(clsArena, "allocateFrom", clsOfInt, int[].class);
            if (mAllocIntArray == null) mAllocIntArray = clsArena.getMethod("allocateArray", clsOfInt, int[].class);
            mAllocShortArray = findMethod(clsArena, "allocateFrom", clsOfShort, short[].class);
            if (mAllocShortArray == null) mAllocShortArray = clsArena.getMethod("allocateArray", clsOfShort, short[].class);
            mAllocBytes = clsArena.getMethod("allocate", long.class);
            mAllocAligned = clsArena.getMethod("allocate", long.class, long.class);
            mSegToByteArray = clsSegment.getMethod("toArray", clsOfByte);

            libraryArena = clsArena.getMethod("ofShared").invoke(null);
            Object lookup = clsLookup.getMethod("libraryLookup", Path.class, clsArena).invoke(null, libPath, libraryArena);
            Object linker = clsLinker.getMethod("nativeLinker").invoke(null);

            mhCreate = downcall(clsLinker, linker, clsLookup, lookup, "mt_pt_create", descOf(layoutLong));
            mhDestroy = downcall(clsLinker, linker, clsLookup, lookup, "mt_pt_destroy", descVoid(layoutLong));
            mhProbeVulkan = downcall(clsLinker, linker, clsLookup, lookup, "mt_pt_probe_vulkan",
                    descOf(layoutInt, layoutAddress, layoutLong));
            mhPackSection = downcall(clsLinker, linker, clsLookup, lookup, "mt_pt_pack_section",
                    descOf(layoutInt, layoutLong, layoutInt, layoutInt, layoutInt,
                            layoutAddress, layoutAddress, layoutLong, layoutAddress, layoutLong));
            available = true;
            LOG.info("ModernTekkitPT connected to rust_core pt-engine ({})", libPath.getFileName());
            return true;
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            LOG.info("pt-engine Rust FFM inactive on this JVM ({}); using native LWJGL Vulkan path", cause.toString());
            return false;
        }
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try { return cls.getMethod(name, params); } catch (NoSuchMethodException e) { return null; }
    }

    private static Object toLayoutArray(Object... layouts) {
        Object arr = Array.newInstance(clsLayout, layouts.length);
        for (int i = 0; i < layouts.length; i++) Array.set(arr, i, layouts[i]);
        return arr;
    }

    private static Object descOf(Object ret, Object... args) throws Exception {
        return clsFuncDesc.getMethod("of", clsLayout, Array.newInstance(clsLayout, 0).getClass())
                .invoke(null, ret, toLayoutArray(args));
    }

    private static Object descVoid(Object... args) throws Exception {
        return clsFuncDesc.getMethod("ofVoid", Array.newInstance(clsLayout, 0).getClass())
                .invoke(null, toLayoutArray(args));
    }

    private static MethodHandle downcall(Class<?> clsLinker, Object linker, Class<?> clsLookup, Object lookup,
                                         String name, Object desc) throws Exception {
        Optional<?> opt = (Optional<?>) clsLookup.getMethod("find", String.class).invoke(lookup, name);
        Object sym = opt.orElseThrow(() -> new UnsatisfiedLinkError("Missing Rust symbol: " + name));
        Class<?> clsOptArr = Array.newInstance(Class.forName("java.lang.foreign.Linker$Option"), 0).getClass();
        Object emptyOpts = Array.newInstance(Class.forName("java.lang.foreign.Linker$Option"), 0);
        return (MethodHandle) clsLinker.getMethod("downcallHandle", clsSegment, clsFuncDesc, clsOptArr)
                .invoke(linker, sym, desc, emptyOpts);
    }

    private static Path locateOrExtract(Path gameDir) throws IOException {
        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
        String fileName = win ? "rust_core.dll" : "librust_core.so";
        String resPath = win ? "/natives/windows-x64/rust_core.dll" : "/natives/linux-x64/librust_core.so";
        Path nativeDir = gameDir.resolve("moderntekkit-natives");
        Path direct = nativeDir.resolve(fileName);
        if (Files.isRegularFile(direct)) return direct;
        try (InputStream in = PtRustBridge.class.getResourceAsStream(resPath)) {
            if (in != null) {
                Files.createDirectories(nativeDir);
                Files.copy(in, direct, StandardCopyOption.REPLACE_EXISTING);
                return direct;
            }
        }
        return null;
    }

    private static void closeQuiet(Object arena) {
        if (arena != null) {
            try { mArenaClose.invoke(arena); } catch (Throwable ignored) {}
        }
    }

    public static boolean isAvailable() { return available; }

    public static long createMesher() {
        if (!available) return 0;
        try { return (long) mhCreate.invoke(); } catch (Throwable t) { return 0; }
    }

    public static void destroyMesher(long handle) {
        if (!available || handle == 0) return;
        try { mhDestroy.invoke(handle); } catch (Throwable ignored) {}
    }

    public static String probeVulkanJson() {
        if (!available) return "{\"vulkan_available\":false,\"supports_hw_rt\":false,\"recommended_path\":\"A\"}";
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object out = mAllocBytes.invoke(arena, 4096L);
            int n = (int) mhProbeVulkan.invoke(out, 4096L);
            if (n <= 0) return "{}";
            Object sliced = clsSegment.getMethod("asSlice", long.class, long.class).invoke(out, 0L, (long) n);
            byte[] bytes = (byte[]) mSegToByteArray.invoke(sliced, layoutByte);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Throwable t) { return "{}"; } finally { closeQuiet(arena); }
    }

    public static byte[] packSection(long handle, int cx, int cy, int cz, int[] blockIds4096, short[] metaEmission4096) {
        if (!available || handle == 0 || blockIds4096.length != 4096 || metaEmission4096.length != 4096) {
            return new byte[0];
        }
        final int maxBoxes = 4096;
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object idSeg = mAllocIntArray.invoke(arena, layoutInt, blockIds4096);
            Object metaSeg = mAllocShortArray.invoke(arena, layoutShort, metaEmission4096);
            Object outSeg = mAllocAligned.invoke(arena, PACKED_AABB_BYTES * maxBoxes, 4L);
            int count = (int) mhPackSection.invoke(handle, cx, cy, cz, idSeg, metaSeg, 4096L, outSeg, (long) maxBoxes);
            if (count <= 0) return new byte[0];
            long byteLen = count * PACKED_AABB_BYTES;
            Object sliced = clsSegment.getMethod("asSlice", long.class, long.class).invoke(outSeg, 0L, byteLen);
            return (byte[]) mSegToByteArray.invoke(sliced, layoutByte);
        } catch (Throwable t) { return new byte[0]; } finally { closeQuiet(arena); }
    }
}
