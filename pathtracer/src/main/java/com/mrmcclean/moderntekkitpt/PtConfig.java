package com.mrmcclean.moderntekkitpt;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Client configuration for Modern Tekkit Path Tracer (Path B Vulkan RT + Path A Iris guard). */
public final class PtConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue ENABLED;
    public static final ModConfigSpec.BooleanValue AUTO_YIELD_TO_IRIS;
    public static final ModConfigSpec.IntValue MAX_BOUNCES;
    public static final ModConfigSpec.IntValue SECTIONS_PER_FRAME_BUDGET;
    public static final ModConfigSpec.ConfigValue<String> FSR3_QUALITY;
    public static final ModConfigSpec.BooleanValue USE_NVIDIA_SER;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.push("vulkan_rt");
        ENABLED = b.comment("Enable Path B Vulkan Hardware-RT + FSR3 path tracer (toggle in-game with F6).")
                .define("enabled", true);
        AUTO_YIELD_TO_IRIS = b.comment("Automatically yield to Iris Shaders (Path A) if Iris is loaded and GPU lacks hardware RT.")
                .define("autoYieldToIris", true);
        MAX_BOUNCES = b.comment("Path tracing bounce count (1-6).")
                .defineInRange("maxBounces", 3, 1, 6);
        SECTIONS_PER_FRAME_BUDGET = b.comment("Maximum dirty 16x16x16 chunk sections packed via Rust FFM per frame.")
                .defineInRange("sectionsPerFrameBudget", 8, 1, 64);
        FSR3_QUALITY = b.comment("FSR3 upscaling mode: native, quality, balanced, performance.")
                .define("fsr3Quality", "quality");
        USE_NVIDIA_SER = b.comment("Use NVIDIA Shader Execution Reordering (vkpath_ser.spv) when supported.")
                .define("useNvidiaSer", true);
        b.pop();

        SPEC = b.build();
    }

    private PtConfig() {}
}
