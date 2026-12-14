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
 * Universal Java 21-25 FFM bridge to `rust_core.dll` / `librust_core.so` (standard Java 21 bytecode, zero preview lock-in).
 */
public final class RustCore {
    private static final Logger LOG = LoggerFactory.getLogger("ModernTekkitRustFFM");
    public static final int EXPECTED_ABI_VERSION = 1;

    private static volatile boolean initialized = false, available = false;
    private static volatile String statusMessage = "Not initialized";

    private static Class<?> clsArena, clsSegment, clsLayout, clsFuncDesc;
    private static Object layoutInt, layoutLong, layoutByte, layoutShort, layoutFloat, layoutAddress, libraryArena;
    private static Method mArenaConfined, mArenaClose, mAllocByteArray, mAllocShortArray, mAllocBytes, mAllocAligned;
    private static Method mSegAsSlice, mSegToByteArray, mSegToIntArray, mSegToShortArray;

    private static MethodHandle mhAbiVersion, mhPtProbeVulkan;
    private static MethodHandle mhNavCreate, mhNavDestroy, mhNavUploadSection, mhNavFindPath;
    private static MethodHandle mhPlannerCreate, mhPlannerDestroy, mhPlannerLoadJson, mhPlannerSolve;
    private static MethodHandle mhMemCreate, mhMemDestroy, mhMemAdd, mhMemQuery, mhMemSaveSkill, mhMemFindSkill;
    private static MethodHandle mhVoiceCreate, mhVoiceDestroy, mhVoicePushPcm48k, mhVoiceDrainPcm16k;

    @FunctionalInterface
    private interface ArenaCall<T> { T run(Object arena) throws Throwable; }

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
            Class<?> clsVal = Class.forName("java.lang.foreign.ValueLayout");
            clsFuncDesc = Class.forName("java.lang.foreign.FunctionDescriptor");
            Class<?> clsLookup = Class.forName("java.lang.foreign.SymbolLookup");
            Class<?> clsLinker = Class.forName("java.lang.foreign.Linker");

            layoutInt = clsVal.getField("JAVA_INT").get(null);
            layoutLong = clsVal.getField("JAVA_LONG").get(null);
            layoutByte = clsVal.getField("JAVA_BYTE").get(null);
            layoutShort = clsVal.getField("JAVA_SHORT").get(null);
            layoutFloat = clsVal.getField("JAVA_FLOAT").get(null);
            layoutAddress = clsVal.getField("ADDRESS").get(null);

            mArenaConfined = clsArena.getMethod("ofConfined");
            mArenaClose = clsArena.getMethod("close");
            Class<?> cByte = Class.forName("java.lang.foreign.ValueLayout$OfByte");
            Class<?> cShort = Class.forName("java.lang.foreign.ValueLayout$OfShort");
            Class<?> cInt = Class.forName("java.lang.foreign.ValueLayout$OfInt");

            mAllocByteArray = findMethod(clsArena, "allocateFrom", cByte, byte[].class);
            if (mAllocByteArray == null) mAllocByteArray = clsArena.getMethod("allocateArray", cByte, byte[].class);
            mAllocShortArray = findMethod(clsArena, "allocateFrom", cShort, short[].class);
            if (mAllocShortArray == null) mAllocShortArray = clsArena.getMethod("allocateArray", cShort, short[].class);
            mAllocBytes = clsArena.getMethod("allocate", long.class);
            mAllocAligned = clsArena.getMethod("allocate", long.class, long.class);
            mSegAsSlice = clsSegment.getMethod("asSlice", long.class, long.class);
            mSegToByteArray = clsSegment.getMethod("toArray", cByte);
            mSegToIntArray = clsSegment.getMethod("toArray", cInt);
            mSegToShortArray = clsSegment.getMethod("toArray", cShort);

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

            Object L = layoutLong, I = layoutInt, B = layoutByte, F = layoutFloat, A = layoutAddress;
            mhNavCreate = downcall(clsLinker, linker, clsLookup, lookup, "mt_nav_create", descOf(L));
            mhNavDestroy = downcall(clsLinker, linker, clsLookup, lookup, "mt_nav_destroy", descVoid(L));
            mhNavUploadSection = downcall(clsLinker, linker, clsLookup, lookup, "mt_nav_upload_section", descOf(I, L, I, I, I, A, L));
            mhNavFindPath = downcall(clsLinker, linker, clsLookup, lookup, "mt_nav_find_path", descOf(I, L, I, I, I, I, I, I, I, B, B, A, L));
            mhPlannerCreate = downcall(clsLinker, linker, clsLookup, lookup, "mt_planner_create", descOf(L));
            mhPlannerDestroy = downcall(clsLinker, linker, clsLookup, lookup, "mt_planner_destroy", descVoid(L));
            mhPlannerLoadJson = downcall(clsLinker, linker, clsLookup, lookup, "mt_planner_load_json", descOf(I, L, A, L));
            mhPlannerSolve = downcall(clsLinker, linker, clsLookup, lookup, "mt_planner_solve", descOf(I, L, A, L, L, A, L, I, A, L));
            mhMemCreate = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_create", descOf(L));
            mhMemDestroy = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_destroy", descVoid(L));
            mhMemAdd = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_add", descOf(L, L, A, L, A, L, A, L, I, I, I, F));
            mhMemQuery = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_query", descOf(I, L, A, L, A, L, I, A, L));
            mhMemSaveSkill = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_save_skill", descOf(I, L, A, L, A, L, A, L));
            mhMemFindSkill = downcall(clsLinker, linker, clsLookup, lookup, "mt_mem_find_skill", descOf(I, L, A, L, A, L));
            mhVoiceCreate = downcall(clsLinker, linker, clsLookup, lookup, "mt_voice_create", descOf(L));
            mhVoiceDestroy = downcall(clsLinker, linker, clsLookup, lookup, "mt_voice_destroy", descVoid(L));
            mhVoicePushPcm48k = downcall(clsLinker, linker, clsLookup, lookup, "mt_voice_push_pcm48k", descOf(I, L, A, L));
            mhVoiceDrainPcm16k = downcall(clsLinker, linker, clsLookup, lookup, "mt_voice_drain_pcm16k", descOf(I, L, A, L));
            mhPtProbeVulkan = downcall(clsLinker, linker, clsLookup, lookup, "mt_pt_probe_vulkan", descOf(I, A, L));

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
        return clsFuncDesc.getMethod("of", clsLayout, Array.newInstance(clsLayout, 0).getClass()).invoke(null, ret, toLayoutArray(args));
    }

    private static Object descVoid(Object... args) throws Exception {
        return clsFuncDesc.getMethod("ofVoid", Array.newInstance(clsLayout, 0).getClass()).invoke(null, toLayoutArray(args));
    }

    private static MethodHandle downcall(Class<?> clsLinker, Object linker, Class<?> clsLookup, Object lookup, String name, Object desc) throws Exception {
        Optional<?> opt = (Optional<?>) clsLookup.getMethod("find", String.class).invoke(lookup, name);
        Object sym = opt.orElseThrow(() -> new UnsatisfiedLinkError("Missing Rust symbol: " + name));
        Class<?> optCls = Class.forName("java.lang.foreign.Linker$Option");
        return (MethodHandle) clsLinker.getMethod("downcallHandle", clsSegment, clsFuncDesc, Array.newInstance(optCls, 0).getClass())
                .invoke(linker, sym, desc, Array.newInstance(optCls, 0));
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

    private static <T> T withArena(T fallback, ArenaCall<T> call) {
        Object arena = null;
        try {
            arena = mArenaConfined.invoke(null);
            return call.run(arena);
        } catch (Throwable t) {
            return fallback;
        } finally {
            if (arena != null) try { mArenaClose.invoke(arena); } catch (Throwable ignored) {}
        }
    }

    private static Object allocUtf8(Object arena, byte[] bytes) throws Exception {
        return mAllocByteArray.invoke(arena, layoutByte, bytes);
    }

    private static String readUtf8(Object seg, int len) throws Exception {
        if (len <= 0) return "";
        byte[] bytes = (byte[]) mSegToByteArray.invoke(mSegAsSlice.invoke(seg, 0L, (long) len), layoutByte);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static long createHandle(MethodHandle mh) {
        if (!available) return 0;
        try { return (long) mh.invoke(); } catch (Throwable t) { return 0; }
    }

    private static void destroyHandle(MethodHandle mh, long handle) {
        if (!available || handle == 0) return;
        try { mh.invoke(handle); } catch (Throwable ignored) {}
    }

    public static boolean isAvailable() { return available; }
    public static String status() { return statusMessage; }

    public static long navCreate() { return createHandle(mhNavCreate); }
    public static void navDestroy(long h) { destroyHandle(mhNavDestroy, h); }
    public static boolean navUploadSection(long h, int cx, int cy, int cz, byte[] flags4096) {
        if (!available || h == 0 || flags4096 == null || flags4096.length != 4096) return false;
        return withArena(false, a -> ((int) mhNavUploadSection.invoke(h, cx, cy, cz, allocUtf8(a, flags4096), 4096L)) == 0);
    }
    public static int[] navFindPath(long h, int sx, int sy, int sz, int gx, int gy, int gz, int maxNodes, boolean dig, boolean bridge) {
        if (!available || h == 0) return new int[0];
        return withArena(new int[0], a -> {
            Object out = mAllocAligned.invoke(a, 1024L * 12, 4L);
            int n = (int) mhNavFindPath.invoke(h, sx, sy, sz, gx, gy, gz, maxNodes, (byte) (dig ? 1 : 0), (byte) (bridge ? 1 : 0), out, 1024L);
            return n <= 0 ? new int[0] : (int[]) mSegToIntArray.invoke(mSegAsSlice.invoke(out, 0L, (long) n * 12), layoutInt);
        });
    }

    public static long plannerCreate() { return createHandle(mhPlannerCreate); }
    public static void plannerDestroy(long h) { destroyHandle(mhPlannerDestroy, h); }
    public static int plannerLoadJson(long h, String json) {
        if (!available || h == 0 || json == null) return -1;
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        return withArena(-1, a -> (int) mhPlannerLoadJson.invoke(h, allocUtf8(a, b), (long) b.length));
    }
    public static String plannerSolve(long h, String invJson, long emc, String target, int count) {
        if (!available || h == 0) return "";
        byte[] ib = invJson.getBytes(StandardCharsets.UTF_8), tb = target.getBytes(StandardCharsets.UTF_8);
        return withArena("", a -> {
            Object out = mAllocBytes.invoke(a, 65536L);
            int n = (int) mhPlannerSolve.invoke(h, allocUtf8(a, ib), (long) ib.length, emc, allocUtf8(a, tb), (long) tb.length, count, out, 65536L);
            return readUtf8(out, n);
        });
    }

    public static long memCreate() { return createHandle(mhMemCreate); }
    public static void memDestroy(long h) { destroyHandle(mhMemDestroy, h); }
    public static long memAdd(long h, String bot, String kind, String text, int x, int y, int z, float imp) {
        if (!available || h == 0) return -1;
        byte[] b = bot.getBytes(StandardCharsets.UTF_8), k = kind.getBytes(StandardCharsets.UTF_8), t = text.getBytes(StandardCharsets.UTF_8);
        return withArena(-1L, a -> (long) mhMemAdd.invoke(h, allocUtf8(a, b), (long) b.length, allocUtf8(a, k), (long) k.length, allocUtf8(a, t), (long) t.length, x, y, z, imp));
    }
    public static String memQuery(long h, String bot, String query, int topK) {
        if (!available || h == 0) return "[]";
        byte[] b = bot.getBytes(StandardCharsets.UTF_8), q = query.getBytes(StandardCharsets.UTF_8);
        return withArena("[]", a -> {
            Object out = mAllocBytes.invoke(a, 32768L);
            int n = (int) mhMemQuery.invoke(h, allocUtf8(a, b), (long) b.length, allocUtf8(a, q), (long) q.length, topK, out, 32768L);
            String s = readUtf8(out, n);
            return s.isEmpty() ? "[]" : s;
        });
    }
    public static boolean memSaveSkill(long h, String name, String desc, String steps) {
        if (!available || h == 0) return false;
        byte[] n = name.getBytes(StandardCharsets.UTF_8), d = desc.getBytes(StandardCharsets.UTF_8), s = steps.getBytes(StandardCharsets.UTF_8);
        return withArena(false, a -> ((int) mhMemSaveSkill.invoke(h, allocUtf8(a, n), (long) n.length, allocUtf8(a, d), (long) d.length, allocUtf8(a, s), (long) s.length)) == 0);
    }
    public static String memFindSkill(long h, String query) {
        if (!available || h == 0) return "";
        byte[] q = query.getBytes(StandardCharsets.UTF_8);
        return withArena("", a -> {
            Object out = mAllocBytes.invoke(a, 16384L);
            int n = (int) mhMemFindSkill.invoke(h, allocUtf8(a, q), (long) q.length, out, 16384L);
            return readUtf8(out, n);
        });
    }

    public static long voiceCreate() { return createHandle(mhVoiceCreate); }
    public static void voiceDestroy(long h) { destroyHandle(mhVoiceDestroy, h); }
    public static boolean voicePushPcm48k(long h, short[] pcm48k) {
        if (!available || h == 0 || pcm48k == null || pcm48k.length == 0) return false;
        return withArena(false, a -> ((int) mhVoicePushPcm48k.invoke(h, mAllocShortArray.invoke(a, layoutShort, pcm48k), (long) pcm48k.length)) == 1);
    }
    public static short[] voiceDrainPcm16k(long h) {
        if (!available || h == 0) return new short[0];
        return withArena(new short[0], a -> {
            Object out = mAllocAligned.invoke(a, 16000L * 16 * 2, 2L);
            int n = (int) mhVoiceDrainPcm16k.invoke(h, out, 16000L * 16);
            return n <= 0 ? new short[0] : (short[]) mSegToShortArray.invoke(mSegAsSlice.invoke(out, 0L, (long) n * 2), layoutShort);
        });
    }

    public static String probeVulkanJson() {
        if (!available) return "{\"vulkan_available\":false,\"recommended_path\":\"A\"}";
        return withArena("{}", a -> {
            Object out = mAllocBytes.invoke(a, 4096L);
            String s = readUtf8(out, (int) mhPtProbeVulkan.invoke(out, 4096L));
            return s.isEmpty() ? "{}" : s;
        });
    }
}
