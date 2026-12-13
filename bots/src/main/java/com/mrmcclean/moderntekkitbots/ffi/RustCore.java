package com.mrmcclean.moderntekkitbots.ffi;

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
 * Universal Java 21-25 Foreign Function & Memory (FFM) bridge to `rust_core.dll` / `librust_core.so`.
 * Compiled as standard Java 21 bytecode (no preview classfile lock-in) so it runs natively out of the box
 * on JDK 22/23/24/25 without flags, on JDK 21 with `--enable-preview`, and degrades gracefully otherwise.
 */
public final class RustCore {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitRustFFM");
    public static final int EXPECTED_ABI_VERSION = 1;

    private static volatile boolean initialized = false;
    private static volatile boolean available = false;
    private static volatile String statusMessage = "Not initialized";

    private static Class<?> clsArena, clsSegment, clsLayout, clsValueLayout, clsFuncDesc;
    private static Object layoutInt, layoutLong, layoutByte, layoutShort, layoutFloat, layoutAddress;
    private static Method mArenaConfined, mArenaClose, mAllocByteArray, mAllocShortArray, mAllocBytes, mAllocAligned, mSegToByteArray, mSegToIntArray, mSegToShortArray;
    private static Object libraryArena;

    private static MethodHandle mhAbiVersion;
    private static MethodHandle mhNavCreate, mhNavDestroy, mhNavUploadSection, mhNavFindPath;
    private static MethodHandle mhPlannerCreate, mhPlannerDestroy, mhPlannerLoadJson, mhPlannerSolve;
    private static MethodHandle mhMemCreate, mhMemDestroy, mhMemAdd, mhMemQuery, mhMemSaveSkill, mhMemFindSkill;
    private static MethodHandle mhVoiceCreate, mhVoiceDestroy, mhVoicePushPcm48k, mhVoiceDrainPcm16k;
    private static MethodHandle mhPtProbeVulkan;

    private RustCore() {}

    public static synchronized boolean init(Path gameDir) {
        if (initialized) return available;
        initialized = true;
        try {
            Path libPath = locateOrExtractLibrary(gameDir);
            if (libPath == null) {
                statusMessage = "rust_core native library not found; running in pure-Java fallback mode";
                LOG.warn(statusMessage);
                return false;
            }

            clsArena = Class.forName("java.lang.foreign.Arena");
            clsSegment = Class.forName("java.lang.foreign.MemorySegment");
            clsLayout = Class.forName("java.lang.foreign.MemoryLayout");
            clsValueLayout = Class.forName("java.lang.foreign.ValueLayout");
            clsFuncDesc = Class.forName("java.lang.foreign.FunctionDescriptor");
            Class<?> clsLookup = Class.forName("java.lang.foreign.SymbolLookup");
            Class<?> clsLinker = Class.forName("java.lang.foreign.Linker");

            layoutInt = clsValueLayout.getField("JAVA_INT").get(null);
            layoutLong = clsValueLayout.getField("JAVA_LONG").get(null);
            layoutByte = clsValueLayout.getField("JAVA_BYTE").get(null);
            layoutShort = clsValueLayout.getField("JAVA_SHORT").get(null);
            layoutFloat = clsValueLayout.getField("JAVA_FLOAT").get(null);
            layoutAddress = clsValueLayout.getField("ADDRESS").get(null);

            mArenaConfined = clsArena.getMethod("ofConfined");
            mArenaClose = clsArena.getMethod("close");

            Class<?> clsOfByte = Class.forName("java.lang.foreign.ValueLayout$OfByte");
            Class<?> clsOfShort = Class.forName("java.lang.foreign.ValueLayout$OfShort");
            Class<?> clsOfInt = Class.forName("java.lang.foreign.ValueLayout$OfInt");

            // Java 22+ uses allocateFrom; Java 21 preview used allocateArray
            mAllocByteArray = findMethod(clsArena, "allocateFrom", clsOfByte, byte[].class);
            if (mAllocByteArray == null) mAllocByteArray = clsArena.getMethod("allocateArray", clsOfByte, byte[].class);
            mAllocShortArray = findMethod(clsArena, "allocateFrom", clsOfShort, short[].class);
            if (mAllocShortArray == null) mAllocShortArray = clsArena.getMethod("allocateArray", clsOfShort, short[].class);
            mAllocBytes = clsArena.getMethod("allocate", long.class);
            mAllocAligned = clsArena.getMethod("allocate", long.class, long.class);

            mSegToByteArray = clsSegment.getMethod("toArray", clsOfByte);
            mSegToIntArray = clsSegment.getMethod("toArray", clsOfInt);
            mSegToShortArray = clsSegment.getMethod("toArray", clsOfShort);

            libraryArena = clsArena.getMethod("ofShared").invoke(null);
            Object lookup = clsLookup.getMethod("libraryLookup", Path.class, clsArena).invoke(null, libPath, libraryArena);
            Object linker = clsLinker.getMethod("nativeLinker").invoke(null);

            mhAbiVersion = downcall(clsLinker, linker, clsLookup, lookup, "mt_abi_version", descOf(layoutInt));
            int abi = (int) mhAbiVersion.invoke();
            if (abi != EXPECTED_ABI_VERSION) {
                statusMessage = "ABI version mismatch: expected " + EXPECTED_ABI_VERSION + ", got " + abi;
                LOG.error(statusMessage);
                return false;
            }

            mhNavCreate = downcall(clsLinker, linker, clsLookup, lookup, "mt_nav_create", descOf(layoutLong));
            mhNavDestroy = downcall(clsLinker, linker, clsLookup, lookup, "mt_nav_destroy", descVoid(layoutLong));
            mhNavUploadSection = downcall(clsLinker, linker, clsLookup, lookup, "mt_nav_upload_section",
                    descOf(layoutInt, layoutLong, layoutInt, layoutInt, layoutInt, layoutAddress, layoutLong));
            mhNavFindPath = downcall(clsLinker, linker, clsLookup, lookup, "mt_nav_find_path",
                    descOf(layoutInt, layoutLong, layoutInt, layoutInt, layoutInt, layoutInt, layoutInt, layoutInt,
                            layoutInt, layoutByte, layoutByte, layoutAddress, layoutLong));

            mhPlannerCreate = downcall(clsLinker, linker, clsLookup, lookup, "mt_planner_create", descOf(layoutLong));
            mhPlannerDestroy = downcall(clsLinker, linker, clsLookup, lookup, "mt_planner_destroy", descVoid(layoutLong));
            mhPlannerLoadJson = downcall(clsLinker, linker, clsLookup, lookup, "mt_planner_load_json",
                    descOf(layoutInt, layoutLong, layoutAddress, layoutLong));
            mhPlannerSolve = downcall(clsLinker, linker, clsLookup, lookup, "mt_planner_solve",
                    descOf(layoutInt, layoutLong, layoutAddress, layoutLong, layoutLong, layoutAddress, layoutLong, layoutInt, layoutAddress, layoutLong));

            mhMemCreate = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_create", descOf(layoutLong));
            mhMemDestroy = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_destroy", descVoid(layoutLong));
            mhMemAdd = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_add",
                    descOf(layoutLong, layoutLong, layoutAddress, layoutLong, layoutAddress, layoutLong,
                            layoutAddress, layoutLong, layoutInt, layoutInt, layoutInt, layoutFloat));
            mhMemQuery = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_query",
                    descOf(layoutInt, layoutLong, layoutAddress, layoutLong, layoutAddress, layoutLong,
                            layoutInt, layoutAddress, layoutLong));
            mhMemSaveSkill = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_save_skill",
                    descOf(layoutInt, layoutLong, layoutAddress, layoutLong, layoutAddress, layoutLong, layoutAddress, layoutLong));
            mhMemFindSkill = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_find_skill",
                    descOf(layoutInt, layoutLong, layoutAddress, layoutLong, layoutAddress, layoutLong));

            mhVoiceCreate = downcall(clsLinker, linker, clsLookup, lookup, "mt_voice_create", descOf(layoutLong));
            mhVoiceDestroy = downcall(clsLinker, linker, clsLookup, lookup, "mt_voice_destroy", descVoid(layoutLong));
            mhVoicePushPcm48k = downcall(clsLinker, linker, clsLookup, lookup, "mt_voice_push_pcm48k",
                    descOf(layoutInt, layoutLong, layoutAddress, layoutLong));
            mhVoiceDrainPcm16k = downcall(clsLinker, linker, clsLookup, lookup, "mt_voice_drain_pcm16k",
                    descOf(layoutInt, layoutLong, layoutAddress, layoutLong));

            mhPtProbeVulkan = downcall(clsLinker, linker, clsLookup, lookup, "mt_pt_probe_vulkan",
                    descOf(layoutInt, layoutAddress, layoutLong));

            available = true;
            statusMessage = "Loaded rust_core ABI v" + abi + " from " + libPath.getFileName();
            LOG.info(statusMessage);
            return true;
        } catch (Throwable t) {
            available = false;
            statusMessage = "Rust FFM fallback (" + t.getClass().getSimpleName() + ": " + t.getMessage() + ")";
            LOG.warn(statusMessage);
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

    private static Path locateOrExtractLibrary(Path gameDir) throws IOException {
        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
        String fileName = win ? "rust_core.dll" : "librust_core.so";
        String resPath = win ? "/natives/windows-x64/rust_core.dll" : "/natives/linux-x64/librust_core.so";

        Path nativeDir = gameDir.resolve("moderntekkit-natives");
        Path direct = nativeDir.resolve(fileName);
        if (Files.isRegularFile(direct)) return direct;

        try (InputStream in = RustCore.class.getResourceAsStream(resPath)) {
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

    private static String readUtf8(Object seg, int len) throws Exception {
        if (len <= 0) return "";
        Object sliced = clsSegment.getMethod("asSlice", long.class, long.class).invoke(seg, 0L, (long) len);
        byte[] bytes = (byte[]) mSegToByteArray.invoke(sliced, layoutByte);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public static boolean isAvailable() { return available; }
    public static String status() { return statusMessage; }

    public static long navCreate() {
        if (!available) return 0;
        try { return (long) mhNavCreate.invoke(); } catch (Throwable t) { return 0; }
    }

    public static void navDestroy(long handle) {
        if (!available || handle == 0) return;
        try { mhNavDestroy.invoke(handle); } catch (Throwable ignored) {}
    }

    public static boolean navUploadSection(long handle, int cx, int cy, int cz, byte[] flags4096) {
        if (!available || handle == 0 || flags4096 == null || flags4096.length != 4096) return false;
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object seg = mAllocByteArray.invoke(arena, layoutByte, flags4096);
            return ((int) mhNavUploadSection.invoke(handle, cx, cy, cz, seg, 4096L)) == 0;
        } catch (Throwable t) { return false; } finally { closeQuiet(arena); }
    }

    public static int[] navFindPath(long handle, int sx, int sy, int sz, int gx, int gy, int gz,
                                    int maxNodes, boolean allowDig, boolean allowBridge) {
        if (!available || handle == 0) return new int[0];
        final int maxPts = 1024;
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object out = mAllocAligned.invoke(arena, (long) maxPts * 3 * 4, 4L);
            int count = (int) mhNavFindPath.invoke(handle, sx, sy, sz, gx, gy, gz,
                    maxNodes, (byte) (allowDig ? 1 : 0), (byte) (allowBridge ? 1 : 0), out, (long) maxPts);
            if (count <= 0) return new int[0];
            Object sliced = clsSegment.getMethod("asSlice", long.class, long.class).invoke(out, 0L, (long) count * 3 * 4);
            return (int[]) mSegToIntArray.invoke(sliced, layoutInt);
        } catch (Throwable t) { return new int[0]; } finally { closeQuiet(arena); }
    }

    public static long plannerCreate() {
        if (!available) return 0;
        try { return (long) mhPlannerCreate.invoke(); } catch (Throwable t) { return 0; }
    }

    public static void plannerDestroy(long handle) {
        if (!available || handle == 0) return;
        try { mhPlannerDestroy.invoke(handle); } catch (Throwable ignored) {}
    }

    public static int plannerLoadJson(long handle, String json) {
        if (!available || handle == 0 || json == null) return -1;
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object seg = mAllocByteArray.invoke(arena, layoutByte, bytes);
            return (int) mhPlannerLoadJson.invoke(handle, seg, (long) bytes.length);
        } catch (Throwable t) { return -1; } finally { closeQuiet(arena); }
    }

    public static String plannerSolve(long handle, String invJson, long availableEmc, String targetItem, int count) {
        if (!available || handle == 0) return "";
        byte[] invBytes = invJson.getBytes(StandardCharsets.UTF_8);
        byte[] tgtBytes = targetItem.getBytes(StandardCharsets.UTF_8);
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object invSeg = mAllocByteArray.invoke(arena, layoutByte, invBytes);
            Object tgtSeg = mAllocByteArray.invoke(arena, layoutByte, tgtBytes);
            Object outSeg = mAllocBytes.invoke(arena, 65536L);
            int n = (int) mhPlannerSolve.invoke(handle, invSeg, (long) invBytes.length,
                    availableEmc, tgtSeg, (long) tgtBytes.length, count, outSeg, 65536L);
            return readUtf8(outSeg, n);
        } catch (Throwable t) { return ""; } finally { closeQuiet(arena); }
    }

    public static long memCreate() {
        if (!available) return 0;
        try { return (long) mhMemCreate.invoke(); } catch (Throwable t) { return 0; }
    }

    public static void memDestroy(long handle) {
        if (!available || handle == 0) return;
        try { mhMemDestroy.invoke(handle); } catch (Throwable ignored) {}
    }

    public static long memAdd(long handle, String bot, String kind, String text, int x, int y, int z, float importance) {
        if (!available || handle == 0) return -1;
        byte[] b = bot.getBytes(StandardCharsets.UTF_8);
        byte[] k = kind.getBytes(StandardCharsets.UTF_8);
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            return (long) mhMemAdd.invoke(handle,
                    mAllocByteArray.invoke(arena, layoutByte, b), (long) b.length,
                    mAllocByteArray.invoke(arena, layoutByte, k), (long) k.length,
                    mAllocByteArray.invoke(arena, layoutByte, t), (long) t.length,
                    x, y, z, importance);
        } catch (Throwable ex) { return -1; } finally { closeQuiet(arena); }
    }

    public static String memQuery(long handle, String bot, String query, int topK) {
        if (!available || handle == 0) return "[]";
        byte[] b = bot.getBytes(StandardCharsets.UTF_8);
        byte[] q = query.getBytes(StandardCharsets.UTF_8);
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object out = mAllocBytes.invoke(arena, 32768L);
            int n = (int) mhMemQuery.invoke(handle,
                    mAllocByteArray.invoke(arena, layoutByte, b), (long) b.length,
                    mAllocByteArray.invoke(arena, layoutByte, q), (long) q.length,
                    topK, out, 32768L);
            String s = readUtf8(out, n);
            return s.isEmpty() ? "[]" : s;
        } catch (Throwable t) { return "[]"; } finally { closeQuiet(arena); }
    }

    public static boolean memSaveSkill(long handle, String name, String desc, String stepsJson) {
        if (!available || handle == 0) return false;
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        byte[] d = desc.getBytes(StandardCharsets.UTF_8);
        byte[] s = stepsJson.getBytes(StandardCharsets.UTF_8);
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            return ((int) mhMemSaveSkill.invoke(handle,
                    mAllocByteArray.invoke(arena, layoutByte, n), (long) n.length,
                    mAllocByteArray.invoke(arena, layoutByte, d), (long) d.length,
                    mAllocByteArray.invoke(arena, layoutByte, s), (long) s.length)) == 0;
        } catch (Throwable t) { return false; } finally { closeQuiet(arena); }
    }

    public static String memFindSkill(long handle, String query) {
        if (!available || handle == 0) return "";
        byte[] q = query.getBytes(StandardCharsets.UTF_8);
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object out = mAllocBytes.invoke(arena, 16384L);
            int n = (int) mhMemFindSkill.invoke(handle,
                    mAllocByteArray.invoke(arena, layoutByte, q), (long) q.length, out, 16384L);
            return readUtf8(out, n);
        } catch (Throwable t) { return ""; } finally { closeQuiet(arena); }
    }

    public static long voiceCreate() {
        if (!available) return 0;
        try { return (long) mhVoiceCreate.invoke(); } catch (Throwable t) { return 0; }
    }

    public static void voiceDestroy(long handle) {
        if (!available || handle == 0) return;
        try { mhVoiceDestroy.invoke(handle); } catch (Throwable ignored) {}
    }

    public static boolean voicePushPcm48k(long handle, short[] pcm48k) {
        if (!available || handle == 0 || pcm48k == null || pcm48k.length == 0) return false;
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object seg = mAllocShortArray.invoke(arena, layoutShort, pcm48k);
            return ((int) mhVoicePushPcm48k.invoke(handle, seg, (long) pcm48k.length)) == 1;
        } catch (Throwable t) { return false; } finally { closeQuiet(arena); }
    }

    public static short[] voiceDrainPcm16k(long handle) {
        if (!available || handle == 0) return new short[0];
        final int maxSamples = 16000 * 16;
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object out = mAllocAligned.invoke(arena, (long) maxSamples * 2, 2L);
            int n = (int) mhVoiceDrainPcm16k.invoke(handle, out, (long) maxSamples);
            if (n <= 0) return new short[0];
            Object sliced = clsSegment.getMethod("asSlice", long.class, long.class).invoke(out, 0L, (long) n * 2);
            return (short[]) mSegToShortArray.invoke(sliced, layoutShort);
        } catch (Throwable t) { return new short[0]; } finally { closeQuiet(arena); }
    }

    public static String probeVulkanJson() {
        if (!available) return "{\"vulkan_available\":false,\"recommended_path\":\"A\"}";
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            Object out = mAllocBytes.invoke(arena, 4096L);
            int n = (int) mhPtProbeVulkan.invoke(out, 4096L);
            String s = readUtf8(out, n);
            return s.isEmpty() ? "{}" : s;
        } catch (Throwable t) { return "{}"; } finally { closeQuiet(arena); }
    }
}
