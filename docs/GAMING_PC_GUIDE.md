# Gaming-PC Tuning Guide (i7-3820, 16 GB DDR3, GTX 1060 6GB)

This hardware profile runs the **Modern Tekkit PT (`1.21.1` NeoForge)** dedicated server + local **Ollama `moderntekkit-qwen:4b`** side-by-side cleanly within 16 GB DDR3 RAM and 6 GB VRAM.

## 1. Memory Budget (16 GB DDR3)
- **Dedicated Server JVM:** `-Xms3G -Xmx5G` with G1GC (`-XX:MaxGCPauseMillis=25 -XX:+ParallelRefProcEnabled -XX:+AlwaysPreTouch --enable-native-access=ALL-UNNAMED`).
- **FerriteCore + ModernFix:** Cuts 1.21.1 NeoForge blockstate/model RAM by ~40-50%, fitting the full Modern Tekkit pack comfortably inside 5 GB heap.
- **Rust FFM Core (`rust_core.dll`):** Offloads bot 3D A* pathfinding, 40k-recipe DAG solving, and episodic memory off-heap so JVM GC never spikes during bot planning.
- **Remaining ~10 GB DDR3:** Clean headroom for Windows OS, Ollama host buffers, and OS file cache.

## 2. GPU VRAM Budget (GTX 1060 6GB = 6,144 MiB)
- **`moderntekkit-qwen:4b` (`Q4_K_M` + `mmproj-f16`):** ~3.4 GB weights + ~0.8 GB KV cache at **`num_ctx = 4096`** = **~4.2-4.6 GB VRAM** (100% GPU-resident, zero slow PCIe/DDR3 CPU offloading!).
- **Critical setting:** Keep `PARAMETER num_ctx 4096` in `Modelfile.gguf` and `numCtx = 4096` in `moderntekkitbots-common.toml`. Never raise `num_ctx` to 32k on a 6 GB card.

## 3. CPU Thread Budget (Intel i7-3820, 4 cores / 8 threads)
- `c2me.toml`: `parallelism = 3` (keeps 5 hardware threads free for the main server tick loop, G1GC, Netty I/O, and Rust Rayon pathfinding).
- `server.properties`: `view-distance=8`, `simulation-distance=6`, `sync-chunk-writes=false`.

## 4. Client Graphics Recommendation by GPU
- **RTX 2060 / 3060 / 4070 / 5070 Ti (RT cores):** **Path B** (`ModernTekkitPT` Vulkan Hardware-RT + NVIDIA SER + FSR3, press `F6`).
- **GTX 1060 6GB (no RT cores):** **Path A** (`Sodium` + `Iris 1.8+` + `Colorwheel` + **Rethinking Voxels** at medium shadow/voxel distance, or `Photon` shader); `ModernTekkitPT` automatically detects `supports_hw_rt=false` via Rust `ash` and yields cleanly to Iris.
