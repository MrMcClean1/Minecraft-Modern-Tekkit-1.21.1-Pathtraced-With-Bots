#!/usr/bin/env python3
"""
Automated ATM10 v8.7 Dedicated Server Optimizer & Client-Offload Configurator.

Given an extracted ATM10 v8.7 server directory (`ServerFiles-8.7.zip`), this tool:
  1. Audits `mods/*.jar` and quarantines verified client-only visual/UI/audio/shader mods
     into `mods-client-offloaded/` (never deleting user files destructively).
  2. Ensures `moderntekkitpt` (Vulkan Hardware-RT) is never loaded on the dedicated server.
  3. Installs `moderntekkitbots-1.0.0.jar` and native `rust_core.dll` (or `.so`) if built.
  4. Applies low-RAM ModernFix flags, Generational ZGC (or G1GC) Java 21 JVM args,
     optimized `server.properties` (preserving any custom level-seed/port/motd),
     and `config/moderntekkitbots-common.toml` (with optional Client RTX LLM Offload).
"""
from __future__ import annotations

import argparse
import os
import re
import shutil
import sys
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent

# Verified 100% client-only mods accidentally shipped in ATM10 ServerFiles-8.7.zip
# (None of these register blocks, items, recipes, entities, or required server packets.)
SAFE_CLIENT_ONLY_PREFIXES = (
    "bridgingmod-",
    "controlling-",
    "immediatelyfast-",
    "irissearch-",
    "mousetweaks-",
    "searchables-",
    "toastcontrol-",
    "better-advanced-tooltips-",
    "melody_",
    "crash_assistant-",
    "moderntekkitpt-",
    "sodium-",
    "iris-",
    "euphoria",
    "oculus-",
    "embeddium-",
    "fancymenu",
    "drippyloading",
    "betterf3-",
)


def is_client_only_jar(jar_path: Path) -> tuple[bool, str]:
    low = jar_path.name.lower()
    for pfx in SAFE_CLIENT_ONLY_PREFIXES:
        if low.startswith(pfx):
            return True, f"known client-only prefix ({pfx})"
    try:
        with zipfile.ZipFile(jar_path) as z:
            for cand in ("META-INF/neoforge.mods.toml", "META-INF/mods.toml"):
                if cand in z.namelist():
                    txt = z.read(cand).decode("utf-8", errors="ignore")
                    if re.search(r'side\s*=\s*"CLIENT"', txt, re.I) and not re.search(
                        r'side\s*=\s*"(?:BOTH|SERVER)"', txt, re.I
                    ):
                        # Keep appleskin optional (sends saturation sync if present)
                        if "appleskin" in low:
                            return False, ""
                        return True, "neoforge.mods.toml declares side=CLIENT only"
    except Exception:
        pass
    return False, ""


def merge_server_properties(target: Path, template: Path) -> None:
    preserve_keys = {"level-seed", "level-name", "server-port", "server-ip", "white-list", "online-mode"}
    existing: dict[str, str] = {}
    if target.is_file():
        for line in target.read_text(encoding="utf-8", errors="ignore").splitlines():
            if "=" in line and not line.lstrip().startswith("#"):
                k, v = line.split("=", 1)
                existing[k.strip()] = v.strip()

    out_lines = []
    for line in template.read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            k, v = line.split("=", 1)
            ks = k.strip()
            if ks in preserve_keys and ks in existing and existing[ks] != "":
                out_lines.append(f"{ks}={existing[ks]}")
                continue
        out_lines.append(line)
    target.write_text("\n".join(out_lines) + "\n", encoding="utf-8")


def apply_modernfix_low_ram(cfg_path: Path) -> None:
    cfg_path.parent.mkdir(parents=True, exist_ok=True)
    desired = [
        "mixin.perf.dynamic_resources=true",
        "mixin.perf.compact_bit_storage=true",
        "mixin.perf.release_protochunks=true",
        "mixin.perf.worldgen_allocation=true",
        "mixin.perf.deduplicate_location=true",
        "mixin.perf.deduplicate_climate_parameters=true",
        "stability_level=BETA",
    ]
    txt = cfg_path.read_text(encoding="utf-8", errors="ignore") if cfg_path.is_file() else ""
    existing_lines = set(l.strip() for l in txt.splitlines())
    additions = [d for d in desired if d not in existing_lines]
    if additions:
        if txt and not txt.endswith("\n"):
            txt += "\n"
        txt += "\n# ATM10-PT Server Low-RAM Overrides\n" + "\n".join(additions) + "\n"
        cfg_path.write_text(txt, encoding="utf-8")


def main() -> int:
    ap = argparse.ArgumentParser(description="Optimize an ATM10 v8.7 dedicated server for 16 GB RAM + Client Offload.")
    ap.add_argument("--server-dir", required=True, help="Path to extracted ATM10 server directory")
    ap.add_argument("--gc", choices=("zgc", "g1gc"), default="zgc", help="JVM garbage collector profile (default: zgc)")
    ap.add_argument("--client-offload-url", default="", help="Optional client RTX PC Ollama URL (e.g. http://<CLIENT_IP>:11434)")
    ap.add_argument("--client-offload-model", default="atm10-qwen:4b", help="Model name on client PC Ollama")
    ap.add_argument("--dry-run", action="store_true", help="Report actions without modifying files")
    args = ap.parse_args()

    srv = Path(args.server_dir).resolve()
    mods_dir = srv / "mods"
    if not mods_dir.is_dir():
        print(f"ERROR: mods directory not found at {mods_dir}", file=sys.stderr)
        return 1

    offload_dir = srv / "mods-client-offloaded"
    pruned = []
    jars = sorted(mods_dir.glob("*.jar"))
    for jar in jars:
        is_cli, reason = is_client_only_jar(jar)
        if is_cli:
            pruned.append((jar.name, reason))
            if not args.dry_run:
                offload_dir.mkdir(parents=True, exist_ok=True)
                shutil.move(str(jar), str(offload_dir / jar.name))

    opt_dir = REPO_ROOT / "pack" / "server-optimized"
    jvm_src = opt_dir / ("user_jvm_args_zgc.txt" if args.gc == "zgc" else "user_jvm_args_g1gc.txt")
    prop_src = opt_dir / "server.properties"
    bot_cfg_src = opt_dir / "moderntekkitbots-common.toml"

    installed_custom = []
    if not args.dry_run:
        shutil.copy2(jvm_src, srv / "user_jvm_args.txt")
        merge_server_properties(srv / "server.properties", prop_src)
        apply_modernfix_low_ram(srv / "config" / "modernfix-mixins.properties")

        for launcher in ("start-atm10-optimized.bat", "start-atm10-optimized.sh"):
            src_l = opt_dir / launcher
            if src_l.is_file():
                shutil.copy2(src_l, srv / launcher)

        # Write moderntekkitbots-common.toml (with optional client offload configured)
        bot_toml = bot_cfg_src.read_text(encoding="utf-8")
        if args.client_offload_url:
            bot_toml = bot_toml.replace("clientOffloadEnabled = false", "clientOffloadEnabled = true")
            bot_toml = bot_toml.replace('clientOffloadUrl = ""', f'clientOffloadUrl = "{args.client_offload_url}"')
            bot_toml = bot_toml.replace('clientOffloadModel = "atm10-qwen:4b"', f'clientOffloadModel = "{args.client_offload_model}"')
        (srv / "config").mkdir(parents=True, exist_ok=True)
        (srv / "config" / "moderntekkitbots-common.toml").write_text(bot_toml, encoding="utf-8")

        # Install built moderntekkitbots jar + rust_core native library if present
        bots_jar = REPO_ROOT / "bots" / "build" / "libs" / "moderntekkitbots-1.0.0.jar"
        if bots_jar.is_file():
            shutil.copy2(bots_jar, mods_dir / bots_jar.name)
            installed_custom.append(bots_jar.name)
        for lib_name in ("rust_core.dll", "librust_core.so", "librust_core.dylib"):
            lib_src = REPO_ROOT / "rust-core" / "target" / "release" / lib_name
            if lib_src.is_file():
                shutil.copy2(lib_src, srv / lib_name)
                installed_custom.append(lib_name)

    remaining = len(list(mods_dir.glob("*.jar")))
    print(f"=== ATM10 v8.7 Server Optimization Summary ({'DRY-RUN' if args.dry_run else 'APPLIED'}) ===")
    print(f"  Server dir:           {srv}")
    print(f"  Client-only pruned:   {len(pruned)} jar(s) -> mods-client-offloaded/")
    for name, reason in pruned:
        print(f"    - {name} [{reason}]")
    print(f"  Active server jars:   {remaining}")
    print(f"  JVM GC Profile:       {args.gc.upper()} ({jvm_src.name})")
    print(f"  Client LLM Offload:   {'ON -> ' + args.client_offload_url if args.client_offload_url else 'OFF (server-local Ollama; toggle anytime via /bot offload <url>)'}")
    if installed_custom:
        print(f"  Custom artifacts:     {', '.join(installed_custom)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
