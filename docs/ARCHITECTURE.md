# Modern Tekkit PT (1.21.1 NeoForge) - Architecture & FFM ABI

## 1. Hybrid Java 21 FFM + Rust Design

Minecraft `1.21.1` NeoForge runs natively on **Java 21** and **LWJGL 3.3.3**. Instead of rewriting Minecraft from scratch (which breaks all 500 NeoForge mods), we keep Minecraft, NeoForge Capabilities, FakePlayer, and content mods in Java 21 and offload allocation-heavy, multi-threaded compute kernels to a single compiled Rust library (`rust_core.dll` / `librust_core.so`) accessed via `java.lang.foreign` (Project Panama FFM).

### Why FFM Over JNI
- No generated C headers or `javah` boilerplate.
- Zero-copy bulk transfers via off-heap `Arena` + `MemorySegment` (chunk sections, A* output paths, voxel/AABB buffers, 48kHz PCM audio frames).
- Automatic pure-Java graceful fallback if a platform lacks the compiled native library.

### Versioned C ABI (`rust-core/crates/ffi`)
Every exported function is `#[no_mangle] pub extern "C" fn mt_*`, wrapped in `std::panic::catch_unwind` so a Rust panic can never unwind across FFI into the JVM:

- `mt_abi_version() -> u32` (returns `1`)
- **Navigation (`bot-nav`):**
  - `mt_nav_create() -> u64` / `mt_nav_destroy(handle)`
  - `mt_nav_upload_section(handle, cx, cy, cz, flags_ptr, len)` (4096 bytes per 16x16x16 chunk section: solid, climbable, water, lava, hazard, break-cost)
  - `mt_nav_find_path(handle, sx, sy, sz, gx, gy, gz, max_nodes, allow_dig, allow_bridge, out_xyz_ptr, out_cap) -> i32`
- **Recipe-DAG & GOAP Planner (`bot-planner`):**
  - `mt_planner_create() -> u64` / `mt_planner_destroy(handle)`
  - `mt_planner_load_json(handle, json_ptr, json_len) -> i32` (loads full NeoForge `RecipeManager` + modded machine recipes + ProjectE EMC table)
  - `mt_planner_solve(handle, inv_json_ptr, inv_len, target_ptr, target_len, count, out_json_ptr, out_cap) -> i32`
- **Episodic Memory & Skills (`bot-memory`):**
  - `mt_mem_create() -> u64` / `mt_mem_destroy(handle)`
  - `mt_mem_add(handle, bot_ptr, bot_len, kind_ptr, kind_len, text_ptr, text_len, x, y, z, importance) -> i32`
  - `mt_mem_query(handle, bot_ptr, bot_len, query_ptr, query_len, top_k, out_json_ptr, out_cap) -> i32`
  - `mt_mem_save_skill(handle, name_ptr, name_len, steps_json_ptr, steps_len) -> i32`
  - `mt_mem_find_skill(handle, query_ptr, query_len, out_json_ptr, out_cap) -> i32`
- **Voice DSP (`bot-voice`):**
  - `mt_voice_create() -> u64` / `mt_voice_destroy(handle)`
  - `mt_voice_push_pcm48k(handle, pcm_ptr, sample_count) -> i32` (returns `1` when speech utterance ends via VAD)
  - `mt_voice_drain_pcm16k(handle, out_ptr, out_cap) -> i32` (returns resampled 16kHz mono PCM ready for `whisper.cpp`)
- **Path Tracer Engine (`pt-engine`):**
  - `mt_pt_create() -> u64` / `mt_pt_destroy(handle)`
  - `mt_pt_probe_vulkan(out_json_ptr, out_cap) -> i32` (checks Vulkan 1.2/1.3, `VK_KHR_ray_tracing_pipeline`, `VK_NV_ray_tracing_invocation_reorder` / SER)
  - `mt_pt_pack_section(handle, cx, cy, cz, block_ids_ptr, light_ptr, len, out_aabb_ptr, out_cap) -> i32` (parallel greedy AABB/voxel packer for BLAS updates + emissive list)

## 2. Path B (Vulkan Hardware-RT) vs Path A (Iris Fallback)

`moderntekkitpt` checks at startup whether Iris is active with a loaded shaderpack:
- If the user enables **Path B (`Hardware Vulkan RT + FSR3`)**, `moderntekkitpt` uses `pt-engine` (Rust FFM) + LWJGL 3.3.3 Vulkan + our `vkpath.spv` / `vkpath_ser.spv` hardware ray-tracing shaders directly.
- If the user runs a non-RT GPU or prefers **Path A**, `moderntekkitpt` yields cleanly to **Sodium + Iris 1.8+ + Iris & Oculus Flywheel Compat + Rethinking Voxels / Photon**.
