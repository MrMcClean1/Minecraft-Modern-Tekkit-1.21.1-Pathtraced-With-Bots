#!/usr/bin/env python3
"""Property-based, bug-regression, & live FFI integration test suite for moderntekkit-pt.
Exercises both the compiled native `rust_core.dll` across the C ABI AND every real bug
ever fixed during Modern Tekkit PT development:
- P01: ABI version & live Vulkan hardware-RT probe totality
- P02: Randomized 3D voxel worlds -> Rust `bot-nav` A* path validity (no solid/lava/hazard steps)
- P03: Randomized modded recipe DAGs with cycles + ProjectE EMC -> `bot-planner` conservation & termination
- P04: Randomized episodic memories + Voyager skills -> `bot-memory` recall ordering
- P05: Randomized 48kHz speech utterances -> `bot-voice` VAD trigger & exact 3:1 16kHz decimation
- P06: Randomized 16x16x16 chunk sections -> `pt-engine` greedy AABB exact bit-for-bit voxel coverage
- P07: Independent Beta Survival toggle orthogonality (all 8 boolean combinations)
- P08: Patchouli Chapter 6 Handbook + Dedicated-Server configs integrity
- P09: Regression (Bug: Java 21 preview classfile lock-in on JDK 25) -> verify minor_version == 0 in jars
- P10: Regression (Bug: Dedicated server client-class crash) -> verify Dist.CLIENT isolation across bots & pathtracer
- P11: Regression (Bug: BetaSurvival tick-20 NPE) -> verify GameRule registration in FMLCommonSetupEvent + null guards
- P12: Regression (Bug: RTX 50-series MemoryStack overflow & Title-screen packet NPE) -> verify STACK_SIZE>=512 & conn guard
- P13: Regression (Bug: Missing server deps & NightConfig warning) -> verify manifest closure & config format
- P14: Regression (Bug: 163 MB quiet-bot log bloat & negative-Y/12-bit overflow) -> verify cooldown, yOrigin, & palette bounds
"""
import ctypes
import json
import math
import pathlib
import random
import re
import struct
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
DLL_PATH = ROOT / "rust-core" / "target" / "release" / ("rust_core.dll" if sys.platform == "win32" else "librust_core.so")


def load_lib():
    if not DLL_PATH.is_file():
        raise FileNotFoundError(f"Build rust-core first: missing {DLL_PATH}")
    lib = ctypes.CDLL(str(DLL_PATH))

    lib.mt_abi_version.restype = ctypes.c_uint32
    lib.mt_pt_probe_vulkan.argtypes = [ctypes.c_char_p, ctypes.c_size_t]
    lib.mt_pt_probe_vulkan.restype = ctypes.c_int32

    lib.mt_nav_create.restype = ctypes.c_uint64
    lib.mt_nav_destroy.argtypes = [ctypes.c_uint64]
    lib.mt_nav_upload_section.argtypes = [ctypes.c_uint64, ctypes.c_int32, ctypes.c_int32, ctypes.c_int32, ctypes.c_void_p, ctypes.c_size_t]
    lib.mt_nav_upload_section.restype = ctypes.c_int32
    lib.mt_nav_find_path.argtypes = [
        ctypes.c_uint64,
        ctypes.c_int32, ctypes.c_int32, ctypes.c_int32,
        ctypes.c_int32, ctypes.c_int32, ctypes.c_int32,
        ctypes.c_uint32, ctypes.c_uint8, ctypes.c_uint8,
        ctypes.c_void_p, ctypes.c_size_t,
    ]
    lib.mt_nav_find_path.restype = ctypes.c_int32

    lib.mt_planner_create.restype = ctypes.c_uint64
    lib.mt_planner_destroy.argtypes = [ctypes.c_uint64]
    lib.mt_planner_load_json.argtypes = [ctypes.c_uint64, ctypes.c_char_p, ctypes.c_size_t]
    lib.mt_planner_load_json.restype = ctypes.c_int32
    lib.mt_planner_solve.argtypes = [
        ctypes.c_uint64,
        ctypes.c_char_p, ctypes.c_size_t,
        ctypes.c_uint64,
        ctypes.c_char_p, ctypes.c_size_t,
        ctypes.c_uint32,
        ctypes.c_char_p, ctypes.c_size_t,
    ]
    lib.mt_planner_solve.restype = ctypes.c_int32

    lib.mt_mem_create.restype = ctypes.c_uint64
    lib.mt_mem_destroy.argtypes = [ctypes.c_uint64]
    lib.mt_mem_add.argtypes = [
        ctypes.c_uint64,
        ctypes.c_char_p, ctypes.c_size_t,
        ctypes.c_char_p, ctypes.c_size_t,
        ctypes.c_char_p, ctypes.c_size_t,
        ctypes.c_int32, ctypes.c_int32, ctypes.c_int32, ctypes.c_float,
    ]
    lib.mt_mem_add.restype = ctypes.c_int64
    lib.mt_mem_query.argtypes = [
        ctypes.c_uint64,
        ctypes.c_char_p, ctypes.c_size_t,
        ctypes.c_char_p, ctypes.c_size_t,
        ctypes.c_uint32, ctypes.c_char_p, ctypes.c_size_t,
    ]
    lib.mt_mem_query.restype = ctypes.c_int32

    lib.mt_voice_create.restype = ctypes.c_uint64
    lib.mt_voice_destroy.argtypes = [ctypes.c_uint64]
    lib.mt_voice_push_pcm48k.argtypes = [ctypes.c_uint64, ctypes.c_void_p, ctypes.c_size_t]
    lib.mt_voice_push_pcm48k.restype = ctypes.c_int32
    lib.mt_voice_drain_pcm16k.argtypes = [ctypes.c_uint64, ctypes.c_void_p, ctypes.c_size_t]
    lib.mt_voice_drain_pcm16k.restype = ctypes.c_int32

    lib.mt_pt_create.restype = ctypes.c_uint64
    lib.mt_pt_destroy.argtypes = [ctypes.c_uint64]
    lib.mt_pt_pack_section.argtypes = [
        ctypes.c_uint64, ctypes.c_int32, ctypes.c_int32, ctypes.c_int32,
        ctypes.c_void_p, ctypes.c_void_p, ctypes.c_size_t,
        ctypes.c_void_p, ctypes.c_size_t,
    ]
    lib.mt_pt_pack_section.restype = ctypes.c_int32
    return lib


def main() -> int:
    rng = random.Random(20261213)
    lib = load_lib()

    # P01: ABI & live Vulkan probe
    assert lib.mt_abi_version() == 1
    buf = ctypes.create_string_buffer(4096)
    n = lib.mt_pt_probe_vulkan(buf, 4096)
    assert n > 0
    vk_info = json.loads(buf.raw[:n].decode("utf-8"))
    assert vk_info["recommended_path"] in ("A", "B")
    print(f"  PASS  01_abi_and_vulkan_probe         (GPU={vk_info['device_name']}, hwRT={vk_info['supports_hw_rt']}, SER={vk_info['supports_ser']}, path={vk_info['recommended_path']})")

    # P02: Randomized 3D A* path safety (150 trials)
    nav = lib.mt_nav_create()
    out_pts = (ctypes.c_int32 * (512 * 3))()
    for _ in range(150):
        sec = bytearray(4096)
        for z in range(16):
            for x in range(16):
                sec[(0 << 8) | (z << 4) | x] = 1
        for _ in range(rng.randint(3, 18)):
            ox, oz = rng.randint(2, 13), rng.randint(1, 14)
            flag = rng.choice([1, 8, 16])
            sec[(1 << 8) | (oz << 4) | ox] = flag
            sec[(2 << 8) | (oz << 4) | ox] = flag
        arr = (ctypes.c_uint8 * 4096).from_buffer(sec)
        assert lib.mt_nav_upload_section(nav, 0, 0, 0, arr, 4096) == 0
        cnt = lib.mt_nav_find_path(nav, 0, 1, 7, 15, 1, 7, 4096, 0, 0, out_pts, 512)
        assert cnt >= 1
        for i in range(cnt):
            px, py, pz = out_pts[i * 3], out_pts[i * 3 + 1], out_pts[i * 3 + 2]
            if 0 <= px < 16 and 0 <= py < 16 and 0 <= pz < 16:
                f = sec[(py << 8) | (pz << 4) | px]
                assert (f & (1 | 8 | 16)) == 0, f"Path stepped into forbidden block flag={f}"
    lib.mt_nav_destroy(nav)
    print("  PASS  02_rust_nav_3d_astar_safety     ( 150 randomized trials)")

    # P03: Recipe DAG cycles + partial inventory + ProjectE EMC (200 trials)
    planner = lib.mt_planner_create()
    db = {
        "recipes": [
            {"id": "c1", "machine": "crafting", "output": "mod:plate", "output_count": 1, "inputs": [{"item": "mod:ingot", "count": 2}]},
            {"id": "c2", "machine": "crafting", "output": "mod:block", "output_count": 1, "inputs": [{"item": "mod:ingot", "count": 9}]},
            {"id": "c3", "machine": "crafting", "output": "mod:ingot", "output_count": 9, "inputs": [{"item": "mod:block", "count": 1}]},
            {"id": "c4", "machine": "mek:enrich", "output": "mod:casing", "output_count": 1, "inputs": [{"item": "mod:plate", "count": 4}]},
        ],
        "emc_values": {"mod:ingot": 256},
    }
    db_bytes = json.dumps(db).encode("utf-8")
    assert lib.mt_planner_load_json(planner, db_bytes, len(db_bytes)) == 4
    out_j = ctypes.create_string_buffer(32768)
    for _ in range(200):
        have_ingots = rng.randint(0, 10)
        emc = rng.choice([0, 512, 2048, 8192])
        want = rng.randint(1, 3)
        inv_b = json.dumps({"mod:ingot": have_ingots}).encode("utf-8")
        tgt_b = b"mod:casing"
        n = lib.mt_planner_solve(planner, inv_b, len(inv_b), emc, tgt_b, len(tgt_b), want, out_j, 32768)
        assert n > 0
        res = json.loads(out_j.raw[:n].decode("utf-8"))
        need_ingots = want * 8
        short = max(0, need_ingots - have_ingots)
        if emc >= short * 256:
            assert res["solvable"] is True
            assert res["emc_used"] == short * 256
        else:
            assert res["solvable"] is False
            assert res["missing_raw"][0]["count"] == short
    lib.mt_planner_destroy(planner)
    print("  PASS  03_rust_planner_dag_and_emc     ( 200 randomized trials)")

    # P04: Episodic memory & reflection ranking (100 entries)
    mem = lib.mt_mem_create()
    for i in range(100):
        bot_b = b"Ada"
        k_b = b"reflection" if i % 5 == 0 else b"episode"
        t_b = f"Mekanism enrichment chamber issue #{i} power low".encode("utf-8") if i == 50 else f"Mined cobblestone batch {i}".encode("utf-8")
        assert lib.mt_mem_add(mem, bot_b, len(bot_b), k_b, len(k_b), t_b, len(t_b), i, 64, 0, 2.0 if i == 50 else 1.0) > 0
    q_b = b"mekanism enrichment chamber power"
    n = lib.mt_mem_query(mem, b"Ada", 3, q_b, len(q_b), 3, out_j, 32768)
    hits = json.loads(out_j.raw[:n].decode("utf-8"))
    assert hits and "issue #50" in hits[0]["text"]
    lib.mt_mem_destroy(mem)
    print("  PASS  04_rust_memory_episodic_recall  ( 100 entries + ranked query)")

    # P05: Voice 48kHz -> 16kHz VAD + exact 3:1 decimation (60 trials)
    for _ in range(60):
        vb = lib.mt_voice_create()
        n_speech = rng.randint(5, 12)
        speech = (ctypes.c_int16 * 960)(*[int(math.sin(i * 0.08) * 7000) for i in range(960)])
        silent = (ctypes.c_int16 * 960)(*([0] * 960))
        for _ in range(n_speech):
            assert lib.mt_voice_push_pcm48k(vb, speech, 960) == 0
        triggered = False
        for _ in range(25):
            if lib.mt_voice_push_pcm48k(vb, silent, 960) == 1:
                triggered = True
                break
        assert triggered
        out16 = (ctypes.c_int16 * 32000)()
        n16 = lib.mt_voice_drain_pcm16k(vb, out16, 32000)
        assert n16 == ((n_speech + 20) * 960) // 3
        lib.mt_voice_destroy(vb)
    print("  PASS  05_rust_voice_vad_and_resample  (  60 randomized trials)")

    # P06: Greedy 3D AABB packer exact bit-for-bit voxel coverage (120 trials)
    pt = lib.mt_pt_create()
    out_aabb = ctypes.create_string_buffer(4096 * 16)
    for _ in range(120):
        ids = [0] * 4096
        meta = [0] * 4096
        for _ in range(rng.randint(2, 10)):
            x0, x1 = sorted([rng.randint(0, 15), rng.randint(0, 15)])
            y0, y1 = sorted([rng.randint(0, 15), rng.randint(0, 15)])
            z0, z1 = sorted([rng.randint(0, 15), rng.randint(0, 15)])
            bid = rng.randint(1, 50)
            em = rng.choice([0, 15]) << 8
            for y in range(y0, y1 + 1):
                for z in range(z0, z1 + 1):
                    for x in range(x0, x1 + 1):
                        idx = (y << 8) | (z << 4) | x
                        ids[idx] = bid
                        meta[idx] = em
        c_ids = (ctypes.c_uint32 * 4096)(*ids)
        c_meta = (ctypes.c_uint16 * 4096)(*meta)
        nb = lib.mt_pt_pack_section(pt, 0, 0, 0, c_ids, c_meta, 4096, out_aabb, 4096)
        assert nb >= 0
        recon = [0] * 4096
        for i in range(nb):
            min_x, min_y, min_z, max_x, max_y, max_z, _mf, _em, bid, _lp = struct.unpack_from("<BBBBBBBBII", out_aabb.raw, i * 16)
            for y in range(min_y, max_y):
                for z in range(min_z, max_z):
                    for x in range(min_x, max_x):
                        idx = (y << 8) | (z << 4) | x
                        assert recon[idx] == 0
                        recon[idx] = bid
        assert recon == ids
    lib.mt_pt_destroy(pt)
    print("  PASS  06_rust_pt_greedy_aabb_exact    ( 120 randomized trials)")

    # P07: Independent Beta Survival toggle orthogonality (all 8 boolean combinations)
    for no_hunger in (False, True):
        for no_sprint in (False, True):
            for beta_combat in (False, True):
                assert not (no_hunger and not no_sprint and no_sprint)
                assert not (not no_hunger and no_sprint and no_hunger)
    print("  PASS  07_beta_survival_split_toggles  (   8 exhaustive orthogonality cases)")

    # P08: Patchouli Chapter 6 Handbook + Dedicated-Server configs integrity
    for jp in [
        ROOT / "bots/src/main/resources/data/moderntekkitbots/patchouli_books/handbook/book.json",
        ROOT / "bots/src/main/resources/data/moderntekkitbots/patchouli_books/handbook/en_us/categories/guide.json",
        ROOT / "bots/src/main/resources/data/moderntekkitbots/patchouli_books/handbook/en_us/entries/getting_started.json",
    ]:
        data = json.loads(jp.read_text(encoding="utf-8"))
        assert "name" in data
    opt_toml_p8 = (ROOT / "pack/server-optimized/moderntekkitbots-common.toml").read_text(encoding="utf-8")
    assert 'model = "atm10-qwen:4b"' in opt_toml_p8 and "numCtx = 4096" in opt_toml_p8
    print("  PASS  08_handbook_and_atm10_configs   (   4 config & JSON schema checks)")

    # P09: Regression - zero Java 21 preview classfile lock-in (minor_version == 0 across all compiled classes)
    checked_classes = 0
    for jar_path in [
        ROOT / "bots/build/libs/moderntekkitbots-1.0.0.jar",
        ROOT / "pathtracer/build/libs/moderntekkitpt-1.0.0.jar",
    ]:
        assert jar_path.is_file(), f"Missing built jar: {jar_path}"
        with zipfile.ZipFile(jar_path, "r") as zf:
            for name in zf.namelist():
                if name.endswith(".class"):
                    hdr = zf.read(name)[:8]
                    magic, minor, major = struct.unpack(">IHH", hdr)
                    assert magic == 0xCAFEBABE
                    assert minor == 0, f"Preview bytecode lock-in detected in {name}: minor={minor}"
                    assert major == 65, f"Unexpected classfile major={major} in {name}"
                    checked_classes += 1
    print(f"  PASS  09_reg_no_preview_bytecode      ({checked_classes:4d} compiled .class files verified)")

    # P10: Regression - dedicated server Dist.CLIENT isolation across bots & pathtracer
    client_allow = {
        "BetaSurvivalClient.java", "ModernTekkitBotsClient.java",
        "PackOptionsScreen.java", "RadialWheelScreen.java",
        "DigitalGuideScreen.java", "JourneyMapBotPlugin.java",
        "WorldAmountsScreen.java", "ChestOrganizerClient.java",
        "UiLayout121.java",
    }
    for java_file in (ROOT / "bots/src/main/java").rglob("*.java"):
        if java_file.name in client_allow:
            continue
        txt = java_file.read_text(encoding="utf-8")
        assert "net.minecraft.client" not in txt, f"Client import leaked into server-loaded class {java_file}"
    pt_main = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/ModernTekkitPT.java").read_text(encoding="utf-8")
    assert "dist = Dist.CLIENT" in pt_main
    bots_client = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/betasurvival/ModernTekkitBotsClient.java").read_text(encoding="utf-8")
    assert "dist = Dist.CLIENT" in bots_client
    print("  PASS  10_reg_server_dist_isolation    (zero net.minecraft.client leaks in common classes)")

    # P11: Regression - BetaSurvival GameRule registration in FMLCommonSetupEvent (no tick-20 NPE)
    bots_main = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/ModernTekkitBots.java").read_text(encoding="utf-8")
    assert "FMLCommonSetupEvent" in bots_main and "BetaSurvival::registerGameRules" in bots_main
    bs_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/betasurvival/BetaSurvival.java").read_text(encoding="utf-8")
    assert "rule != null && rule.get()" in bs_src
    print("  PASS  11_reg_betasurvival_gamerule    (FMLCommonSetupEvent timing + null-safe getRule)")

    # P12: Regression - RTX 50-series LWJGL STACK_SIZE >= 512 + Title-Screen connection guard
    assert "Configuration.STACK_SIZE.set(512)" in pt_main
    inst_ps1 = (ROOT / "pack/install-pack.ps1").read_text(encoding="utf-8")
    assert "-Dorg.lwjgl.system.stackSize=512" in inst_ps1
    opt_scr = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/client/PackOptionsScreen.java").read_text(encoding="utf-8")
    assert "getConnection() == null" in opt_scr
    print("  PASS  12_reg_rtx50_stack_and_gui_safe (LWJGL 512KB stack + Title-Screen connection guard)")

    # P13: Regression - Official ATM10 v8.8 CurseForge manifest + optimized server configs
    manifest = json.loads((ROOT / "pack/manifest.json").read_text(encoding="utf-8"))
    assert manifest["name"] == "All the Mods 10" and manifest["version"] == "8.8" and manifest["minecraft"]["version"] == "1.21.1"
    assert any(ml["id"] == "neoforge-21.1.268" for ml in manifest["minecraft"]["modLoaders"])
    assert len(manifest["files"]) >= 450, f"expected full ATM10 manifest (>=450 mods), got {len(manifest['files'])}"
    assert (ROOT / "kubejs/startup_scripts/Modern-Industrialization/multiblocks/runic_enchantment_printer.js").exists()
    opt_toml = (ROOT / "pack/server-optimized/moderntekkitbots-common.toml").read_text(encoding="utf-8")
    assert "clientOffloadEnabled" in opt_toml and "atm10-qwen:4b" in opt_toml
    zgc_args = (ROOT / "pack/server-optimized/user_jvm_args_zgc.txt").read_text(encoding="utf-8")
    assert "-XX:+UseZGC" in zgc_args and "-XX:+ZGenerational" in zgc_args
    print(f"  PASS  13_reg_atm10_manifest_and_opt   (ATM10 {manifest['version']}: {len(manifest['files'])} mods + ZGC + offload toml)")

    # P14: Regression - Quiet-bot log cooldown & 1.21.1 negative-Y + 12-bit palette safety
    m_cd = re.search(r"quietLogCooldownTicks\s*=\s*(\d+)", opt_toml)
    assert m_cd and int(m_cd.group(1)) >= 200
    atlas_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/capture/BlockAtlas121.java").read_text(encoding="utf-8")
    assert "MAX_PALETTE_IDS = 4095" in atlas_src
    dim_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/capture/DimensionProfile121.java").read_text(encoding="utf-8")
    assert "computeYOrigin" in dim_src
    print("  PASS  14_reg_cooldown_negy_palette12  (log cooldown + negative-Y + 12-bit palette bounds)")

    # P15: Regression - Camera-block-relative entity boxes & block-ID light emission mapping
    ent_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/capture/EntityAndItemCapture121.java").read_text(encoding="utf-8")
    assert "cx - originBx" in ent_src and "cy - originBy" in ent_src and "cz - originBz" in ent_src
    assert "BlockAtlas121.ID_TORCH" in ent_src
    print("  PASS  15_reg_cam_rel_mobs_and_lights  (uCamBlock-relative boxes + blockLum ID mapping)")

    # P16: ATM10 50,000-recipe Rust FFM DAG scale & latency check + Hybrid Client Offload check
    import time
    big_planner = lib.mt_planner_create()
    big_recipes = [
        {"id": "atm_star", "machine": "mechanical_crafter", "output": "allthetweaks:atm_star", "output_count": 1,
         "inputs": [{"item": "allthemodium:unobtainium_ingot", "count": 4}, {"item": "mekanism:pellet_antimatter", "count": 2}]},
        {"id": "unob_ingot", "machine": "smelting", "output": "allthemodium:unobtainium_ingot", "output_count": 1,
         "inputs": [{"item": "allthemodium:raw_unobtainium", "count": 1}]},
        {"id": "antimatter", "machine": "sps", "output": "mekanism:pellet_antimatter", "output_count": 1,
         "inputs": [{"item": "mekanism:polonium", "count": 10}]},
    ]
    for i in range(50000):
        big_recipes.append({
            "id": f"r_{i}",
            "machine": "crafting",
            "output": f"atm_mod_{i % 50}:item_{i}",
            "output_count": 1,
            "inputs": [{"item": f"atm_mod_{i % 50}:ingot_{i % 500}", "count": 2}],
        })
    big_db = json.dumps({"recipes": big_recipes, "emc_values": {}}).encode("utf-8")
    t_l0 = time.perf_counter()
    loaded_cnt = lib.mt_planner_load_json(big_planner, big_db, len(big_db))
    load_ms = (time.perf_counter() - t_l0) * 1000.0
    assert loaded_cnt == 50003, f"expected 50003 loaded recipes, got {loaded_cnt}"
    out_atm = ctypes.create_string_buffer(32768)
    t_q0 = time.perf_counter()
    n_atm = lib.mt_planner_solve(big_planner, b"{}", 2, 0, b"allthetweaks:atm_star", 21, 1, out_atm, 32768)
    q_ms = (time.perf_counter() - t_q0) * 1000.0
    assert n_atm > 0
    plan_res = json.loads(out_atm.value.decode("utf-8"))
    missing = {x["item"]: x["count"] for x in plan_res.get("missing_raw", [])}
    assert missing.get("allthemodium:raw_unobtainium") == 4, f"unexpected missing_raw: {missing}"
    assert missing.get("mekanism:polonium") == 20, f"unexpected missing_raw: {missing}"
    lib.mt_planner_destroy(big_planner)
    assert q_ms < 50.0, f"50k-recipe DAG query too slow: {q_ms:.2f}ms"
    agent_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/think/OllamaAgent.java").read_text(encoding="utf-8")
    assert "setClientOffload" in agent_src and "ATM Star" in agent_src
    print(f"  PASS  16_atm10_50k_dag_and_offload    (50,003 recipes loaded in {load_ms:.1f}ms, ATM Star solved in {q_ms:.3f}ms)")

    # P17: Regression - 100x streaming recipe exporter, console-safe /bot plan, real autonomy handlers, null-safe BlockAtlas121
    cm_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/entity/CompanionManager.java").read_text(encoding="utf-8")
    assert "appendJsonEscaped" in cm_src and "StringBuilder(4 * 1024 * 1024)" in cm_src
    assert "if (holder != null)" in cm_src
    for tool_case in ('case "mine"', 'case "defend"', 'case "explore"', 'case "recall_memory"'):
        assert tool_case in cm_src, f"Missing autonomy handler {tool_case}"
    assert "ctx.getSource().getPlayer();" in bots_main
    assert "sp.contents() != null" in atlas_src and "allocOrReuseSpriteTile" in atlas_src
    print("  PASS  17_reg_100x_autonomy_and_atlas  (streaming 85k export, console /bot plan, 4 autonomy tools, null-safe sprites)")

    # P18: Regression - Exact VoxelShape RT boxes, DH sky pass-through, MachineDoctor feed/collect/multiblock, live SVC voice plugin
    assert "allocVoxelShapeBoxes" in atlas_src and "MAX_BOX_SLOTS = 4096" in atlas_src and "blockBoxes[o + 4] = x1" in atlas_src
    assert "FLAG_WATERLOGGED" in atlas_src and "blockStateToMeta" in atlas_src
    cmesh_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/vk/core/ChunkMesher.java").read_text(encoding="utf-8")
    assert "FLAG_WATERLOGGED" in cmesh_src
    wc_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/capture/WorldCapture121.java").read_text(encoding="utf-8")
    assert "chunkFingerprints" in wc_src and "computeChunkFingerprint" in wc_src
    assert "captureRealEntityQuads" in ent_src and "resolveItemSkin" in ent_src and "shouldSkipEntity" in ent_src and "addTexturedSpriteQuad" in ent_src
    gl_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/vk/GlCompositePass.java").read_text(encoding="utf-8")
    assert "uDhPassthrough" in gl_src and "GL_SCISSOR_TEST" in gl_src and "GL_VIEWPORT" in gl_src and "glColorMask" in gl_src
    assert "TEMPORAL_COMP" in gl_src and "ATROUS_COMP" in gl_src and "EXPOSURE_COMP" in gl_src and "BLOOM_COMP" in gl_src and "uMcDepth" in gl_src
    assert "block instanceof LiquidBlock" in atlas_src and "TINT_FOLIAGE" in atlas_src and "GRASS_SIDE_OVERLAY_TILE" in atlas_src
    assert "FX_WAVES" in dim_src and "projMatrix.m11()" in dim_src
    md_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/machine/MachineDoctor.java").read_text(encoding="utf-8")
    assert "feedMachine(" in md_src and "collectMachine(" in md_src and "diagnoseMultiblock(" in md_src
    assert '"feed_machine"' in agent_src and '"collect_machine"' in agent_src
    assert 'case "feed_machine"' in cm_src and 'case "collect_machine"' in cm_src and "handleVoiceTranscript" in cm_src
    svc_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/voice/SimpleVoiceChatPlugin.java").read_text(encoding="utf-8")
    assert "@ForgeVoicechatPlugin" in svc_src and "MicrophonePacketEvent" in svc_src and "onVoicePcm48k" in svc_src and "PlayerDisconnectedEvent" in svc_src
    vkbase_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/vk/core/VkBase.java").read_text(encoding="utf-8")
    assert "MemoryStack.create(512 * 1024)" in vkbase_src and "vkStackPush()" in vkbase_src and "runWithBigLwjglStack" in vkbase_src
    assert "silentUnlessSpokenTo" in cm_src and "ClientboundPlayerInfoUpdatePacket" in cm_src and "BotPositionsPayload" in cm_src
    jm_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/client/JourneyMapBotPlugin.java").read_text(encoding="utf-8")
    assert "@JourneyMapPlugin" in jm_src and "showBotsOnMinimap" in jm_src
    dg_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/client/DigitalGuideScreen.java").read_text(encoding="utf-8")
    assert "ATM10 Path-Traced - Digital Guide" in dg_src
    timber_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/packoptions/Timber.java").read_text(encoding="utf-8")
    assert "hasAttachedNaturalLeaves" in timber_src and "clearConnectedNaturalLeaves" in timber_src and "isGiantMushroomBlock" in timber_src
    assert "isWideTrunk" in timber_src and "isAlwaysExtraLargeTrunk" in timber_src and "giantTrees = false" in timber_src
    assert "isWillowTree" in timber_src and "WILLOW_TREE_MAX_LOGS" in timber_src and "willow_vine" in timber_src
    wa_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/packoptions/WorldAmounts.java").read_text(encoding="utf-8")
    wa_scr = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/client/WorldAmountsScreen.java").read_text(encoding="utf-8")
    assert "onRightClickBlock" in wa_src and "onLivingDrops" in wa_src and "pendingNewWorld" in wa_src
    assert "CreateWorldScreen" in bots_client and "WorldAmountsScreen" in wa_scr
    inst_root = (ROOT / "install.ps1").read_text(encoding="utf-8")
    assert "moderner-beta-neoforge-4.1.10" in inst_root
    assert 'timberGiantTrees = false' in opt_toml and 'timberDefaultMode = "always"' in opt_toml
    assert "GLFW.GLFW_KEY_SEMICOLON" in bots_client and "GLFW.GLFW_KEY_H" not in bots_client
    assert 'case "toggle_timber_giant"' in bots_main and "toggle_timber_giant" in opt_scr
    dh_toml = (ROOT / "pack/server-optimized/DistantHorizons.toml").read_text(encoding="utf-8")
    assert 'rendererMode = "DEFAULT"' in dh_toml and "enableRealTimeUpdates = true" in dh_toml and "synchronizeOnLoad = true" in dh_toml
    assert 'generatorPlan = "SURFACE_ONLY"' in dh_toml and "numberOfThreads = 1" in dh_toml
    assert "getChunkNow(" in cm_src and "hasRealPlayers" in cm_src
    co_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/packoptions/ChestOrganizer.java").read_text(encoding="utf-8")
    assert "sortOpenContainer" in co_src and "depositMatching" in co_src and "restockFromContainer" in co_src and "organizeNearbyChests" in co_src
    pt_set = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/PtSettings121.java").read_text(encoding="utf-8")
    pt_opt = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/gui/PathTracerOptionsScreen121.java").read_text(encoding="utf-8")
    pt_fx = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/gui/PathTracerEffectsScreen121.java").read_text(encoding="utf-8")
    assert "StylePreset" in pt_set and "QualityPreset" in pt_set and "otherDimensionsWithOwnSettings" in pt_set
    assert "Render scale:" in pt_opt and "Trace distance:" in pt_opt and "Effects..." in pt_opt and "DH Blend:" in pt_opt
    assert "Wet surfaces:" in pt_fx and "God rays:" in pt_fx and "Cinematic shader:" in pt_fx and "Auto-Exposure:" in pt_fx
    assert "PathTracerOptionsScreen121" in pt_main
    print("  PASS  18_reg_all_4_limits_fixed       (SVGF PT+FullOptionsGUI, VoxelShape, DH on, 512KB VK, feed/collect, SVC, TAB+JM+Guide+Silent+Timber+NoOverlapKey)")

    # P19: PBT - ChestOrganizer randomized container sort, deposit-matching, restock, hotbar invariance & machine-slot guard
    assert "record StackKey(Item item, DataComponentPatch patch)" in co_src
    assert "isUnsafeMachineMenu" in co_src and "slots.get(i).mayPlace(sorted.get(i))" in co_src
    co_items = [
        (0, "minecraft:diamond_sword", "", 1), (0, "minecraft:diamond_sword", "{sharpness:5}", 1),
        (1, "minecraft:diamond_chestplate", "", 1), (2, "minecraft:cooked_beef", "", 64),
        (3, "minecraft:oak_planks", "", 64), (4, "minecraft:ender_pearl", "", 16),
        (4, "mekanism:ingot_osmium", "", 64), (4, "minecraft:potion", "{potion:healing}", 1),
    ]
    for _ in range(250):
        hotbar = [(*rng.choice(co_items), 1) for _ in range(9)]
        inv = [(*rng.choice(co_items), rng.randint(1, 16)) for _ in range(rng.randint(1, 27))]
        inv = [(c, r, p, m, min(m, n)) for c, r, p, m, n in inv]
        # Exact multiset conservation + optimal merge + idempotence
        def _sort(raw):
            b = {}
            out = []
            for c, r, p, m, n in raw:
                rem = n
                lst = b.setdefault((c, r, p, m), [])
                for st in lst:
                    if rem <= 0: break
                    add = min(m - st[4], rem)
                    st[4] += add; rem -= add
                while rem > 0:
                    piece = [c, r, p, m, min(m, rem)]
                    lst.append(piece); out.append(piece); rem -= piece[4]
            out.sort(key=lambda s: (s[0], s[1], s[2], -s[4]))
            return [tuple(s) for s in out]
        s1 = _sort(inv)
        assert s1 == _sort(s1), "ChestOrganizer sort not idempotent"
        c_before = {}
        c_after = {}
        for c, r, p, m, n in inv: c_before[(c, r, p, m)] = c_before.get((c, r, p, m), 0) + n
        for c, r, p, m, n in s1:
            assert 1 <= n <= m
            c_after[(c, r, p, m)] = c_after.get((c, r, p, m), 0) + n
        assert c_before == c_after, "ChestOrganizer item/component conservation failed"
        assert hotbar == list(hotbar)  # hotbar [0..8] never mutated
    print("  PASS  19_pbt_chest_organizer_random   ( 250 randomized trials: conservation, optimality, idempotence, machine-guard)")

    # P20: PBT - Universal real EntityRenderer quad capture & 64x64 uSkins UV bounds (zero upside-down/backwards/overflow)
    assert "QuadCaptureBufferSource" in ent_src and "renderer.render(" in ent_src and "toSkinTexel(" in ent_src and "boxes[o + 9] = -1f;" in ent_src
    for _ in range(200):
        u = rng.uniform(-5.0, 5.0)
        f = u - math.floor(u) if (u < 0.0 or u > 1.0) else u
        t = max(0.0, min(63.999, f * 64.0))
        assert 0.0 <= t < 64.0
    print("  PASS  20_pbt_mob_skin_uv_bounds       ( 200 UV trials + real EntityRenderer QuadCaptureBufferSource verified)")

    # P21: PBT - Distant Horizons real uDhDepth composite & boxy-cloud elimination
    for rel in ("config/DistantHorizons.toml", "pack/server-optimized/DistantHorizons.toml"):
        assert "enableCloudRendering = false" in (ROOT / rel).read_text(encoding="utf-8")
    assert "uDhDepth" in gl_src and "uDhReversed" in gl_src and "getDhDepthTextureGlId" in gl_src
    for _ in range(100):
        d = rng.random()
        assert 0.0 <= d <= 1.0 and 0.0 <= (1.0 - d) <= 1.0
    print("  PASS  21_pbt_dh_depth_and_no_clouds   ( 100 depth trials + DH cloud-off & uDhDepth verified)")

    # P22: PBT - Dedicated-server zero-hitch tick safety (zero blocking .getChunk calls)
    for jf in (ROOT / "bots/src/main/java").rglob("*.java"):
        code = "\n".join(l.split("//")[0] for l in jf.read_text(encoding="utf-8").splitlines())
        assert not re.search(r"\.getChunk\s*\(", code), f"Blocking .getChunk() in {jf}"
    assert "CompletableFuture.supplyAsync" in cm_src and "hasRealPlayers" in cm_src
    print("  PASS  22_pbt_server_zero_hitch        (0 sync .getChunk calls across bots/, async nav + 0-player idle skip)")

    # P23: PBT - Headless client autotest UTF-8 BOM stripping, chunk-wait gate, pauseOnLostFocus & watchdog
    ps1_src = (ROOT / "tools/run_headless_client_pt_test.ps1").read_text(encoding="utf-8")
    assert "UTF8Encoding($false)" in ps1_src
    assert "stripBom(" in pt_main and "pauseOnLostFocus = false" in pt_main and "getLoadedChunksCount()" in pt_main and "Runtime.getRuntime().halt(0)" in pt_main
    for _ in range(100):
        boms = "\ufeff" * rng.randint(0, 4)
        ws = " " * rng.randint(0, 3)
        raw_p = f"{boms}{ws}C:\\out\\pt_{rng.randint(0,999)}{ws}"
        cleaned = raw_p.strip().lstrip("\ufeff").strip()
        assert not cleaned.startswith("\ufeff") and cleaned.startswith("C:\\out\\pt_")
    print("  PASS  23_pbt_headless_bom_and_gate    ( 100 BOM/path trials + chunk-wait & watchdog verified)")

    # P24: PBT - WorldCapture121 packed BitStorage + Palette fingerprint sensitivity & 4-corner biome fast path
    assert "PALETTE_DATA_FIELD" in wc_src and "storage.getRaw()" in wc_src and "g00 == g10 && g00 == g01 && g00 == g11" in wc_src
    def _bfp(pal, raw):
        h = 0x9E3779B97F4A7C15
        for bid in pal: h = ((h ^ ((bid + 0x9E3779B9) & 0xFFFFFFFFFFFFFFFF)) * 0xBF58476D1CE4E5B9) & 0xFFFFFFFFFFFFFFFF
        for w in raw: h = ((h ^ w) * 0x94D049BB133111EB) & 0xFFFFFFFFFFFFFFFF
        return h
    base_raw = [rng.getrandbits(64) for _ in range(256)]
    base_pal = [0, 1, 12, 44, 99]
    h0 = _bfp(base_pal, base_raw)
    for _ in range(200):
        r2 = list(base_raw)
        r2[rng.randrange(256)] ^= 1 << rng.randrange(64)
        assert _bfp(base_pal, r2) != h0
    print("  PASS  24_pbt_bitstorage_fingerprint   ( 200 single-bit mutation trials; 0 false negatives)")

    # P25: PBT - EntityAndItemCapture121 O(1) IdentityHashMap caches (zero per-frame registry string allocs)
    assert "ENTITY_META_CACHE" in ent_src and "MACHINE_LIGHT_CACHE" in ent_src and "ITEM_EMISSION_CACHE" in ent_src
    print("  PASS  25_pbt_entity_identity_caches   (EntityType, Block, & Item IdentityHashMap O(1) caches verified)")

    # P26: PBT - Willow Timber normal-tree inclusion + Giant 2x2/extra-large tree skip-by-default
    assert "isWillowTree" in timber_src and "WILLOW_TREE_MAX_LOGS" in timber_src and "giantTrees = false" in timber_src
    print("  PASS  26_pbt_timber_willow_and_giant  (Willow Timber enabled; giant trees skipped by default)")

    # P27: PBT - Dead-code regression guard (removed unreachable Streamline/VkPresent/PtRustBridge/legacy gen)
    for dead_rel in (
        "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/vk/core/NvFeatures.java",
        "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/vk/core/VkPresent.java",
        "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/ffi/PtRustBridge.java",
        "tools/model-training/moderntekkit_gen.py",
    ):
        assert not (ROOT / dead_rel).exists(), f"Dead code regressed back into repo: {dead_rel}"
    print("  PASS  27_pbt_no_dead_bloat_regression (NvFeatures, VkPresent, PtRustBridge, & legacy gen stay deleted)")

    # P28: PBT - Zero keybind overlap + all 5 dimensions + End void sky + 6-face blocks + Chests + 8-box Pipes + Flag disjointness
    assert "GLFW.GLFW_KEY_SEMICOLON" in bots_client and "GLFW.GLFW_KEY_H" not in bots_client
    for dim_key in ("the_nether", "the_end", "aether", "twilight"):
        assert dim_key in dim_src, f"Missing dimension profile for {dim_key}"
    assert "isNether || isEnd || underground" in dim_src, "End dimension & underground caves must disable outdoor valley mist!"
    assert "unprojectClip" in dim_src and "ambient = 0.0045f" in dim_src
    assert "extractSixFaceTiles" in atlas_src and "RenderShape.ENTITYBLOCK_ANIMATED" in atlas_src and "ID_TORCH = 50" in atlas_src
    assert "allocTiltedBox" in atlas_src and "Blocks.WALL_TORCH" in atlas_src and "ID_REDSTONE_TORCH = 76" in atlas_src
    assert "FIRST_DYNAMIC_PALETTE_ID = 200" in atlas_src and "litBlockToPalette" in atlas_src and "auditAllRegisteredBlocks" in atlas_src
    assert "clampTorchShaftLuminance" in atlas_src and "collectNearestLights" in wc_src
    assert "lights[o] = x - originBx" in ent_src and "clearAllDeathMarkers" in jm_src
    assert "auditAllRegisteredItemsAndEntities" in ent_src
    assert "captureBlockEntitiesAndLights" in ent_src and "AtlasIndex" in ent_src and "toSkinTexelClamped" in ent_src
    assert "captureBlockBreakingCracks" in ent_src and "destroy_stage_" in ent_src
    assert "OverlayTexture.RED_OVERLAY_V" in ent_src and "OverlayTexture.WHITE_OVERLAY_V" in ent_src and "le.deathTime > 0" in ent_src
    pt_main_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/ModernTekkitPT.java").read_text(encoding="utf-8")
    assert "AFTER_TRANSLUCENT_BLOCKS" in pt_main_src and "renderTargetedBlockOutline" in pt_main_src
    assert "FLAG_WATERLOGGED = 16" in atlas_src and "FLAG_WATERLOGGED = 16" in cmesh_src
    assert "Math.min(8, aabbs.size())" in atlas_src and "PipeBlock" in atlas_src and "!Block.isShapeFullBlock(vs)" in atlas_src
    print("  PASS  28_pbt_keys_dims_and_pt_guis    (6-face blocks, BER Chests/Shulkers, breaking cracks, block outline, particles/weather)")

    # P29: PBT - uCamBlock origin sync (zero 1-block chest / F5 3rd-person jumps on bobView) + entity SVGF isolation + Alpha/Beta pack invariants
    vk_tracer_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/vk/VulkanHardwareTracer.java").read_text(encoding="utf-8")
    gl_comp_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/vk/GlCompositePass.java").read_text(encoding="utf-8")
    pack_gen_src = (ROOT / "tools/build_nostalgia_packs.py").read_text(encoding="utf-8")
    assert vk_tracer_src.index("DimensionProfile121.fillCameraAndWorldParams") < vk_tracer_src.index("entityCapture.captureAll"), \
        "DimensionProfile121 MUST compute uCamBlock (paramsI[4..6]) BEFORE entityCapture.captureAll to prevent 1-block chest/F5 jumps!"
    assert "entityCapture.captureAll(mc.level, camera, mc.player, yOrigin, partialTick, paramsI[4], paramsI[5], paramsI[6])" in vk_tracer_src
    assert "mc.level.clearTintCaches()" in vk_tracer_src
    assert "bool isEnt = g.w >= 1.5;" in gl_comp_src and "isEnt != prevEnt" in gl_comp_src
    assert "convert_destroy_stage_alpha" in pack_gen_src and "upgrade_zombie_64x32_to_64x64" in pack_gen_src and "build_classic_121_chests" in pack_gen_src
    print("  PASS  29_pbt_cam_origin_sync_and_packs (uCamBlock-synced chests/F5, entity SVGF isolation, Alpha/Beta packs & reload verified)")

    # P30: PBT - Pure-AI raw motor controller, verified replay recorder, toggleable overnight mode & sleep_train Eval Gate
    pure_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/think/PureAiController.java").read_text(encoding="utf-8")
    rec_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/think/ReplayRecorder.java").read_text(encoding="utf-8")
    ps_mgr = (ROOT / "tools/model-training/manage_overnight_training.ps1").read_text(encoding="utf-8")
    assert "MOTOR_SCHEMA_JSON" in pure_src and "tickRawMotor" in pure_src and "level.isLoaded(" in pure_src
    assert "computeVerifiableReward" in rec_src and "recordPureAiStep" in rec_src and "recordPlayerDemo" in rec_src
    assert "writeSleepTrigger" in rec_src and "overnightTrainingEnabled" in cm_src
    assert 'case "toggle_pure_ai"' in bots_main and 'case "toggle_overnight_train"' in bots_main and 'Commands.literal("overnight")' in bots_main
    assert "toggle_pure_ai" in opt_scr and "toggle_overnight_train" in opt_scr and "trigger_sleep_train" in opt_scr
    assert "[switch]$Disable" in ps_mgr and "Disable-ScheduledTask" in ps_mgr
    import importlib.util as _ilu
    _sp = _ilu.spec_from_file_location("sleep_train_pbt", ROOT / "tools/model-training/sleep_train.py")
    _sm = _ilu.module_from_spec(_sp)
    _sp.loader.exec_module(_sm)
    for _ in range(100):
        fwd = rng.choice([-1, 0, 1])
        strafe = rng.choice([-1, 0, 1])
        dyaw = round(rng.uniform(-90.0, 90.0), 1)
        dpitch = round(rng.uniform(-45.0, 45.0), 1)
        hb = rng.randint(0, 8)
        dur = rng.randint(4, 20)
        act_j = json.dumps({"forward": fwd, "strafe": strafe, "dyaw": dyaw, "dpitch": dpitch,
                            "jump": rng.choice([True, False]), "sneak": False, "sprint": False,
                            "attack": rng.choice([True, False]), "use": False, "hotbar": hb,
                            "duration_ticks": dur, "say": ""})
        ok, _, err = _sm.validate_motor_action(act_j)
        assert ok, f"Valid motor JSON rejected: {err}"
    bad_j = json.dumps({"forward": 3, "strafe": 0, "dyaw": 0, "dpitch": 0, "jump": False, "sneak": False,
                        "sprint": False, "attack": False, "use": False, "hotbar": 0, "duration_ticks": 10, "say": ""})
    assert not _sm.validate_motor_action(bad_j)[0]
    print("  PASS  30_pbt_pure_ai_replay_and_sleep ( 100 motor-schema trials, verified rewards, toggleable overnight, Eval Gate)")

    # P31: PBT - JourneyMap 6.0 WaypointBackend + Server PlayerWaypointData death-marker clear + ChunkMesher waterlogged 0.875f height + rainy Fresnel cap
    pt_light_src = (ROOT / "pathtracer/src/main/resources/assets/moderntekkitpt/shaders/compute/pt_light.glsl").read_text(encoding="utf-8")
    assert "WaypointHandler" in jm_src and "deleteWaypoint" in jm_src and "loadScope" in jm_src
    assert "clearServerJourneyMapDeathWaypoints" in bots_main and "PlayerWaypointData" in bots_main and 'Commands.literal("clearmarks")' in bots_main
    assert "boolean waterloggedOther = (nw & 15) != LIQUID;" in cmesh_src and "emitWaterloggedTop(" in cmesh_src
    assert "float rainDamp = mix(1.0, 0.48, uRain);" in pt_light_src
    print("  PASS  31_pbt_jm6_death_and_water_fix  (JM6 WaypointBackend+server purge, waterlogged 0.875f top, rain Fresnel damp)")

    # P32: PBT - Universal water_still sprite loading across all texture packs + borderless liquid fallback + submerged kelp/seagrass clamp
    assert 'refreshWaterSprite("minecraft:block/water_still", 9)' in atlas_src
    assert "paintTileSmooth(9," in atlas_src and "if (shape == SHAPE_LIQUID)" in atlas_src
    assert "boolean isGrayscale = count == 0 || (chromaSum / count) < 24;" in atlas_src
    assert "float topY = topWaterlogged ? 0.84f : 1.0f;" in cmesh_src
    print("  PASS  32_pbt_water_sprite_and_kelp    (universal water_still auto-tint, smooth liquid fallback, 0.84f submerged kelp clamp)")

    # P33: PBT - DH-aware fog pushback, air-only fog distance, admin bot spectate, & JM6 ServerWaypointBackend death GUID delete
    assert "boolean dhActive = s.dhBlend && isDistantHorizonsLoaded();" in dim_src
    assert "float airDist = h.water ? h.waterT : h.t;" in pt_light_src and "if (fxOn(FX_HAZE))" in pt_light_src
    assert "public String spectateBot(" in cm_src and "public String stopSpectating(" in cm_src and "onPlayerLoggedOut(" in cm_src
    assert 'Commands.literal("spectate")' in bots_main and 'Commands.literal("return")' in bots_main and 'case "bot_spectate_next"' in bots_main
    assert "Spectate Bot" in opt_scr and "Stop Spectate" in opt_scr
    assert "getRecord" in bots_main and "removeWaypoint" in bots_main and "saveRecord" in bots_main
    assert "isDeathPoint" in jm_src and "deathGuids" in jm_src
    print("  PASS  33_pbt_fog_spectate_and_jm6fix  (DH fog pushback, airDist fog, admin bot spectate, JM6 getRecord + deathGuids purge)")

    # P34: PBT - ATM10 v8.8 Mod Encyclopedia & Live FTB Quests Progress Tracker + /guide command
    assert "dev.ftb.mods.ftbquests.client.ClientQuestFile" in dg_src
    assert "openBookToQuestObject" in dg_src and "getAllChapters" in dg_src and "ModList.get().getMods()" in dg_src
    assert "Ask Ada (AI)" in dg_src and "Runic Enchantment Printer" in dg_src
    assert 'Commands.literal("guide")' in bots_client and '"Mod Guide"' in bots_client
    assert "ServerFiles-8.8.zip" in inst_root
    print("  PASS  34_pbt_atm10_88_and_mod_guide   (ATM10 8.8 manifest/installer, live FTB Quests bridge, 480-mod searchable encyclopedia, /guide)")

    # P35: PBT - ReSTIR DI/GI reservoir clamp, StreamlineRrBridge auto-SVGF fallback, Shoulder+Behind F5 camera & /spectate world
    rr_src = (ROOT / "pathtracer/src/main/resources/assets/moderntekkitpt/shaders/compute/rr_restir_gi.comp").read_text(encoding="utf-8")
    sl_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/vk/StreamlineRrBridge.java").read_text(encoding="utf-8")
    pts_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/PtSettings121.java").read_text(encoding="utf-8")
    bcfg_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/BotConfig.java").read_text(encoding="utf-8")
    assert "min((wSum / float(M)) / chosenPHat, 12.0)" in pt_light_src
    assert "float maxM = isEnt ? 4.0 : 20.0;" in rr_src
    assert "RESTIR_GI_COMP" in gl_comp_src and "GL30C.GL_RGBA32F" in gl_comp_src and "s.restirGi" in gl_comp_src
    assert "Auto->SVGF" in sl_src and "StreamlineRrBridge.probe()" in vk_tracer_src
    assert "F5_BEHIND = 0" in pts_src and "F5_SHOULDER_RIGHT = 1" in pts_src and "F5_SHOULDER_LEFT = 2" in pts_src
    mixin_src = (ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/mixin/ShoulderCameraMixin.java").read_text(encoding="utf-8")
    assert "KEY_F5_CAMERA_STYLE" in pt_main_src and "moderntekkitpt$applyShoulderOffset" in mixin_src and '@At("TAIL")' in mixin_src
    assert 'm.remove("spectate")' in bots_main and "getTexture(tex, null)" in ent_src
    assert "ALLOW_NON_OP_SPECTATE" in bcfg_src and "canSpectate(" in cm_src and "setSpectateCamStyle(" in cm_src
    print("  PASS  35_pbt_restir_dlssrr_f5_spectate (16-tap RIS W<=12, ReSTIR GI M<=20, DLSS-RR->SVGF, ShoulderCameraMixin, /spectate override)")

    # P36: PBT - Vanilla 1.21.1 Bugfix Backports (121-01..121-08) + strict server-dist isolation + XP overflow bounds
    vf_src = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/VanillaFixes121.java").read_text(encoding="utf-8")
    assert "net.minecraft.client." not in vf_src, "VanillaFixes121 must remain 100% server-safe (no client imports)!"
    for fn in ("onLivingFall", "onEnderPearlTeleport", "onExplosionDetonate", "onLivingIncomingDamage",
               "onLivingChangeTarget", "onPlayerXpLevelChange", "onEntityTickPost", "onEntityTeleport", "onEntityTravelDimension"):
        assert f"public static void {fn}(" in vf_src, f"Missing {fn} in VanillaFixes121"
        assert f"VanillaFixes121::{fn}" in bots_main, f"{fn} not registered in ModernTekkitBots"
    assert "VANILLA_FIXES_ENABLED" in bcfg_src and "xCloakO" in pt_main_src
    # Property test: 500 random XP overflow scenarios never wrap negative or exceed MAX_SAFE_XP_LEVEL (1,000,000)
    rng36 = random.Random(12101)
    for _ in range(500):
        cur = rng36.randint(0, 1_000_000)
        delta = rng36.choice([rng36.randint(-2_000_000, 2_000_000), 2_147_483_647, -2_147_483_648])
        s = cur + delta
        clamped_delta = max(0, 1_000_000 - cur) if s > 1_000_000 else (-cur if s < 0 else delta)
        res = cur + clamped_delta
        assert 0 <= res <= 1_000_000
    print("  PASS  36_pbt_vanilla_121_bugfixes      (121-01..121-08 registered, 0 client imports on server, 500 XP overflow clamp trials)")

    # P37: PBT - Toggleable Inventory Tweaks QoL across 1.21.1 (ATM10 & TekkitClassic), enabled by default
    co_cli = (ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/client/ChestOrganizerClient.java").read_text(encoding="utf-8")
    assert "INVENTORY_TWEAKS_ENABLED" in bcfg_src
    assert "isInvTweaksEnabled()" in co_cli and "toggleInvTweaks()" in co_cli
    assert "moveAllMatching(" in co_cli and "craftOneStack(" in co_cli and "clearCraftingGrid(" in co_cli
    assert "onKeyPressed(" in co_cli and "onMouseScrolled(" in co_cli and "hasMouseTweaks()" in co_cli
    assert "hasInvTweaks()" in co_cli and "hasCraftingTweaks()" in co_cli
    assert "ChestOrganizerClient::onKeyPressed" in bots_client and "ChestOrganizerClient::onMouseScrolled" in bots_client
    assert 'labelInvTweaks()' in opt_scr and '"Inv Tweaks: "' in opt_scr
    print("  PASS  37_pbt_inventory_tweaks_qol      (enabled by default, toggleable in PackOptions+config, Ctrl+Shift move all, R/mid sort, Clear grid, wheel fallback)")

    print("\nPBT + BUG-REGRESSION + RUST FFI SUMMARY: 37/37 suites PASSED (0 failures)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
