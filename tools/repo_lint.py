#!/usr/bin/env python3
"""Mechanical repo linter for moderntekkit-pt:
- L01: No em dashes or en dashes in tracked text files
- L02: No personal name/email/hardcoded user path leaks
- L03: pack/manifest.json schema integrity & unique mod ids
- L04: FFM symbol parity between rust-core/crates/ffi/src/lib.rs and Java FFM bindings
- L05: Bundled Vulkan SPIR-V magic header verification (0x07230203)
"""
import json
import pathlib
import re
import struct
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
TEXT_EXTS = {".md", ".java", ".rs", ".toml", ".json", ".gradle", ".properties", ".ps1", ".py", ".glsl", ".comp", ".rgen"}
SKIP_DIRS = {".git", "target", "build", ".gradle", "run", "__pycache__"}
FORBIDDEN_DASHES = ("\u2014", "\u2013")
FORBIDDEN_PATTERNS = [
    re.compile(r"[A-Za-z]:\\Users\\(?!%USERPROFILE%)[A-Za-z0-9._-]+\\", re.IGNORECASE),
    re.compile(r"[\w.+-]+@(gmail|outlook|hotmail|yahoo)\.com", re.IGNORECASE),
]


def iter_files():
    for p in ROOT.rglob("*"):
        if any(part in SKIP_DIRS for part in p.parts):
            continue
        if p.is_file():
            yield p


def main() -> int:
    violations = []

    # L01 & L02: Text hygiene
    for p in iter_files():
        if p.suffix.lower() not in TEXT_EXTS:
            continue
        rel = p.relative_to(ROOT).as_posix()
        try:
            text = p.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            continue
        for ch in FORBIDDEN_DASHES:
            if ch in text:
                violations.append(f"[L01] Forbidden dash U+{ord(ch):04X} in {rel}")
        if rel != "tools/repo_lint.py":
            for pat in FORBIDDEN_PATTERNS:
                if pat.search(text):
                    violations.append(f"[L02] Forbidden personal pattern {pat.pattern} in {rel}")

    # L03: Manifest integrity
    manifest = json.loads((ROOT / "pack" / "manifest.json").read_text(encoding="utf-8"))
    if manifest.get("minecraft_version") != "1.21.1" or manifest.get("loader") != "neoforge":
        violations.append("[L03] Manifest must target 1.21.1 neoforge")
    seen_ids = set()
    for m in manifest.get("mods", []):
        mid = m.get("id")
        if not mid or mid in seen_ids:
            violations.append(f"[L03] Missing or duplicate mod id: {mid}")
        seen_ids.add(mid)
        if m.get("side") not in ("both", "client", "server"):
            violations.append(f"[L03] Invalid side for {mid}: {m.get('side')}")

    # L04: Rust FFI symbol parity with Java FFM bridges
    ffi_rs = (ROOT / "rust-core" / "crates" / "ffi" / "src" / "lib.rs").read_text(encoding="utf-8")
    rust_exports = set(re.findall(r'pub extern "C" fn (mt_[a-z0-9_]+)', ffi_rs))
    java_refs = set()
    for jf in [
        ROOT / "bots/src/main/java/com/mrmcclean/moderntekkitbots/ffi/RustCore.java",
        ROOT / "pathtracer/src/main/java/com/mrmcclean/moderntekkitpt/ffi/PtRustBridge.java",
    ]:
        java_refs.update(re.findall(r'"(mt_[a-z0-9_]+)"', jf.read_text(encoding="utf-8")))
    missing_in_rust = sorted(java_refs - rust_exports)
    if missing_in_rust:
        violations.append(f"[L04] Java FFM references missing Rust exports: {missing_in_rust}")

    # L05: Vulkan SPIR-V magic headers
    for spv in ["vkpath.spv", "vkpath_ser.spv"]:
        sp = ROOT / "pathtracer/src/main/resources/assets/moderntekkitpt/shaders/vk" / spv
        if not sp.is_file():
            violations.append(f"[L05] Missing SPIR-V shader: {sp.name}")
        else:
            magic = struct.unpack("<I", sp.read_bytes()[:4])[0]
            if magic != 0x07230203:
                violations.append(f"[L05] Invalid SPIR-V magic in {sp.name}: 0x{magic:08X}")

    if violations:
        for v in violations:
            print("FAIL", v)
        return 1

    print(
        f"REPO LINT PASSED: 0 violations (L01-L05; {len(seen_ids)} manifest mods, "
        f"{len(rust_exports)} Rust FFI exports verified against {len(java_refs)} Java FFM bindings)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
