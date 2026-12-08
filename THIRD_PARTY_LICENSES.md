# Third-Party Licenses & Sources (`moderntekkit-pt` / Release 1.21.1)

All original code in this repository (`pathtracer`, `bots`, `rust_core`), including the clean-room 1.21.1 vanilla bugfix backports (`VanillaFixes121.java`, `121-01`..`121-08`), is released under the **MIT License** (see [LICENSE](LICENSE)).

## Third-Party Libraries, Loaders, SDKs, & Companion Mods (1.21.1)

| Component | License | Upstream Source |
| :--- | :--- | :--- |
| NeoForge (1.21.1) & ModDevGradle | LGPL-2.1 | https://github.com/neoforged/NeoForge |
| SpongePowered Mixin | MIT | https://github.com/SpongePowered/Mixin |
| LWJGL 3 (Vulkan / OpenGL / GLFW bindings) | BSD-3-Clause | https://github.com/LWJGL/lwjgl3 |
| Khronos Vulkan Headers & glslang / SPIR-V Tools | Apache-2.0 | https://github.com/KhronosGroup/Vulkan-Headers |
| NVIDIA Streamline SDK (optional runtime-detected DLSS-RR bridge; no proprietary DLLs redistributed) | NVIDIA Streamline SDK License (MIT-style headers; binary redistributables provided separately by user/driver) | https://github.com/NVIDIAGameWorks/Streamline |
| Rust Standard Library & Cargo Crates (`rust_core`) | MIT / Apache-2.0 | https://github.com/rust-lang/rust |
| SVGF / ReSTIR Research Algorithms (Schied et al. 2017; Bitterli et al. 2020; Ouyang et al. 2021) | Published academic algorithms (clean-room GLSL/SPIR-V implementation) | https://research.nvidia.com/publication/2020-07_spatiotemporal-reservoir-resampling |
| All the Mods 10 (ATM10 v8.8 modpack manifest & companion mods: ModernFix, FerriteCore, ImmediatelyFast, Sodium, AllTheLeaks, JourneyMap, FTB Quests, Distant Horizons) | Respective upstream mod licenses (MIT / LGPL-3.0 / Apache-2.0 / All Rights Reserved per CurseForge manifest) | https://github.com/AllTheMods/ATM-10 |
| Ollama & Qwen 3.5 Model Family (Local LLM & Pure-AI runtime) | MIT (Ollama) / Apache-2.0 (Qwen) | https://github.com/ollama/ollama & https://huggingface.co/Qwen |
| whisper.cpp (Optional local voice STT) | MIT | https://github.com/ggml-org/whisper.cpp |

## Vanilla 1.21.1 Bug References & Notice

- Minecraft `1.21.1` is copyright Mojang AB / Microsoft Corporation. No Mojang game assets or JARs are redistributed in this repository.
- Mojira bug references for clean-room backports in `VanillaFixes121.java`:
  - `MC-54532` (Slime block fall damage while sneaking): https://bugs.mojang.com/browse/MC-54532
  - `MC-276605` / `MC-276624` / `MC-276716` (Ender Pearl portal exit/cooldown): https://bugs.mojang.com/browse/MC-276605
  - `MC-1673` (`mobGriefing=false` hanging entities & armor stands): https://bugs.mojang.com/browse/MC-1673
  - `MC-110386` (Mob self-targeting): https://bugs.mojang.com/browse/MC-110386
  - `MC-3266` (XP level integer overflow): https://bugs.mojang.com/browse/MC-3266
  - `MC-276963` (Water+lava overlapping fire-state loop): https://bugs.mojang.com/browse/MC-276963
  - `MC-277977` (Long-distance teleport while Elytra gliding): https://bugs.mojang.com/browse/MC-277977
  - `MC-101376` / `MC-160810` (First-person Elytra/cape visual refresh): https://bugs.mojang.com/browse/MC-101376
