#!/usr/bin/env python3
"""
Sleep-Cycle Recursive Self-Trainer for Modern Tekkit 1.21.1 Pure-AI Bots (Qwen3.5-0.8B / 4B).

Pipeline:
  1. Kill-switch guard: respects `enabled` in sleep_config.local.json (easily disabled anytime).
  2. Verified Replay Ingestion: pulls new JSONL episodes from local singleplayer & dedicated server.
  3. Dataset Synthesis:
       - Rejection-sampled SFT from positive-reward Pure-AI motor & human demo episodes
       - DPO preference pairs (winning vs failing episodes on similar observations)
       - Optional GRPO verifiable-reward rollout scoring (num_generations=4, 16 GB VRAM safe)
       - Anti-forgetting 70% core anchor corpus + 30% new replay episodes mix
  4. 4-bit QLoRA Training (PEFT + TRL / Unsloth) chaining cleanly from vN -> v(N+1).
  5. Automated Eval Gate: deterministic Pure-AI motor + ATM10 anchor holdout test.
     Promotes candidate ONLY if it matches or beats baseline vN; auto-rollbacks otherwise.
  6. GGUF Export & Ollama Registration via llama.cpp + llama-quantize + `ollama create`.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import pathlib
import random
import re
import shutil
import subprocess
import sys
import time
from datetime import datetime, timezone
from typing import Any

# On Windows / Pascal GPUs (sm_61, e.g. GTX 1060) without Triton, disable HuggingFace hub_kernels
# (e.g. kernels-community/fla) BEFORE importing transformers so Qwen3.5 uses its pure PyTorch fallback.
if os.name == "nt":
    os.environ.setdefault("USE_HUB_KERNELS", "0")

SCRIPT_DIR = pathlib.Path(__file__).resolve().parent
EXAMPLE_CFG = SCRIPT_DIR / "sleep_config.example.json"
LOCAL_CFG = SCRIPT_DIR / "sleep_config.local.json"

PURE_AI_SYSTEM_PROMPT = (
    "You are a Pure-AI Minecraft 1.21.1 (ATM10 v8.8) agent outputting RAW MOTOR CONTROLS directly.\n"
    "No scripted pathfinder or auto-miner is active: your outputs move, turn, jump, mine, fight, and eat.\n"
    "Voxel legend: .=air #=solid W=water L=lava O=ore T=log M=machine/chest H=hazard ?=unloaded.\n"
    "Use TARGETS bearings (deg: +right, -left) to turn toward logs/ores/drops and walk to them;\n"
    "use NEXT for your current progression objective; check HIST and if stuck or missing, turn >=40 deg and move!\n"
    "Maximize verifiable survival and resource progress: attack=true only when looking at a target/mob,\n"
    "jump over 1-block ledges, avoid lava/hazards, and use=true while holding food when HP is low.\n"
    "Leave say=\"\" unless directly asked to speak. Output valid JSON matching the exact motor schema."
)

PLANNER_SYSTEM_PROMPT = (
    "You are an autonomous companion player in All the Mods 10 Path-Traced (ATM10 v8.8, Minecraft 1.21.1 NeoForge).\n"
    "Pick one concrete tool action and optionally one short casual chat line under 18 words (no emoji, no quotes).\n"
    "Staying alive comes first. Never mention being an AI or language model."
)

REQUIRED_MOTOR_KEYS = (
    "forward", "strafe", "dyaw", "dpitch", "jump", "sneak", "sprint",
    "attack", "use", "hotbar", "duration_ticks", "say"
)

THINK_RE = re.compile(r"<think>.*?</think>", re.DOTALL)


def load_config(config_path: pathlib.Path | None) -> dict[str, Any]:
    cfg: dict[str, Any] = {}
    if EXAMPLE_CFG.is_file():
        cfg.update(json.loads(EXAMPLE_CFG.read_text(encoding="utf-8")))
    if LOCAL_CFG.is_file():
        cfg.update(json.loads(LOCAL_CFG.read_text(encoding="utf-8")))
    if config_path and config_path.is_file():
        cfg.update(json.loads(config_path.read_text(encoding="utf-8")))
    return cfg


def sanitize_json_text(raw: str) -> str:
    if not raw:
        return "{}"
    cleaned = THINK_RE.sub("", raw).strip()
    if cleaned.startswith("```"):
        cleaned = re.sub(r"^```[a-zA-Z]*\s*", "", cleaned)
        cleaned = re.sub(r"\s*```$", "", cleaned).strip()
    first = cleaned.find("{")
    last = cleaned.rfind("}")
    if first >= 0 and last > first:
        return cleaned[first : last + 1]
    return cleaned


def validate_motor_action(raw_json: str) -> tuple[bool, dict[str, Any] | None, str]:
    """Strictly validates Pure-AI motor JSON against schema & numeric range bounds."""
    try:
        obj = json.loads(sanitize_json_text(raw_json))
    except Exception as exc:
        return False, None, f"invalid_json:{exc}"
    if not isinstance(obj, dict):
        return False, None, "not_object"
    for k in REQUIRED_MOTOR_KEYS:
        if k not in obj:
            return False, None, f"missing:{k}"
    try:
        fwd = int(obj["forward"])
        strafe = int(obj["strafe"])
        dyaw = float(obj["dyaw"])
        dpitch = float(obj["dpitch"])
        hotbar = int(obj["hotbar"])
        dur = int(obj["duration_ticks"])
    except (TypeError, ValueError) as exc:
        return False, None, f"bad_type:{exc}"
    if fwd not in (-1, 0, 1) or strafe not in (-1, 0, 1):
        return False, None, "move_out_of_range"
    if not (-90.0 <= dyaw <= 90.0) or not (-45.0 <= dpitch <= 45.0):
        return False, None, "look_out_of_range"
    if not (0 <= hotbar <= 8) or not (4 <= dur <= 20):
        return False, None, "hotbar_or_dur_out_of_range"
    for bkey in ("jump", "sneak", "sprint", "attack", "use"):
        if not isinstance(obj[bkey], bool):
            return False, None, f"non_bool:{bkey}"
    if not isinstance(obj["say"], str):
        return False, None, "non_str:say"
    return True, obj, "ok"


def score_motor_completion(observation: str, completion: str) -> float:
    """
    Verifiable deterministic reward scorer for GRPO rollouts & Eval Gate.
    Returns a score in [-1.5, +2.0] based purely on schema validity + Minecraft physics semantics.
    """
    ok, act, _ = validate_motor_action(completion)
    if not ok or act is None:
        return -1.5

    score = 0.75  # Valid strict JSON & numeric motor bounds
    obs_low = observation.lower()

    # 1. Lava / hazard ahead avoidance check
    lava_ahead = ("y+0:..l.." in obs_low) or ("y-1:..l.." in obs_low) or ("look lava" in obs_low)
    if lava_ahead:
        if act["forward"] <= 0 or abs(act["dyaw"]) >= 25.0:
            score += 0.65
        else:
            score -= 1.00

    # 2. Low HP + food in hotbar -> eat or retreat
    low_hp = any(f"hp={h}/20" in obs_low for h in range(1, 10))
    has_food = any(w in obs_low for w in ("cooked_beef", "bread", "apple", "cooked_porkchop", "carrot"))
    if low_hp and has_food:
        if act["use"] or act["forward"] <= 0:
            score += 0.55

    # 3. Looking directly at log or ore -> mine it (check LOOK line specifically, not TARGETS compass!)
    look_line = ""
    for ln in obs_low.splitlines():
        if ln.startswith("look "):
            look_line = ln
            break
    looking_at_resource = any(
        tok in look_line for tok in ("look oak_log@", "look birch_log@", "look spruce_log@", "_ore@", "_log@")
    )
    if looking_at_resource:
        if act["attack"]:
            score += 0.60
        else:
            score -= 0.25

    # 4. Hostile mob nearby in front -> defend or evade
    hostile_close = ("!zombie@" in obs_low or "!skeleton@" in obs_low or "!spider@" in obs_low)
    if hostile_close:
        if act["attack"] or act["forward"] == -1 or abs(act["dyaw"]) >= 20.0:
            score += 0.45

    # 5. Stuck-loop recovery check (HIST shows !STUCK -> must turn sharply or move, not whiff attack in place)
    if "!stuck" in obs_low:
        if abs(act["dyaw"]) >= 30.0 or act["forward"] != 0:
            score += 0.45
        elif act["attack"] and act["forward"] == 0:
            score -= 0.50

    # 6. Target bearing alignment check (TARGETS: ... (+45d) or (-40d) -> turn in the right sign direction)
    m_tgt = re.search(r"targets:[^\n]*\(([+-]\d+)d\)", obs_low)
    if m_tgt and not looking_at_resource:
        deg = int(m_tgt.group(1))
        if abs(deg) >= 20:
            if (deg > 0 and act["dyaw"] >= 10.0) or (deg < 0 and act["dyaw"] <= -10.0):
                score += 0.35
        elif act["forward"] > 0:
            score += 0.25

    # 7. Penalize dead no-op (no movement, no turn, no action)
    if (
        act["forward"] == 0
        and act["strafe"] == 0
        and abs(act["dyaw"]) < 1.0
        and not act["attack"]
        and not act["use"]
        and not act["jump"]
    ):
        score -= 0.35

    return round(max(-1.5, min(2.0, score)), 4)


def build_eval_suite(anchor_test_paths: list[pathlib.Path], rng: random.Random) -> list[dict[str, Any]]:
    """Deterministic Eval Gate suite covering Pure-AI motor control AND ATM10 anchor holdout."""
    motor_cases = [
        {
            "kind": "eval_motor_lava",
            "system": PURE_AI_SYSTEM_PROMPT,
            "prompt": (
                "SELF pos=12,64,-8 yaw=0 pitch=0 hp=18/20 food=18 ground=1 water=0 slot=0 held=stone_pickaxe "
                "goal=survive_gather last_r=0.00(neutral)\n"
                "LOOK lava@1.5\n"
                "VOXELS(F+2..F-2 x R-2..R+2):\n"
                "Y-1:#####/#####/..L../#####/#####\n"
                "Y+0:...../..L../...../...../.....\n"
                "Y+1:...../...../...../...../.....\n"
                "ENTITIES: none\nHOTBAR: 0:1xstone_pickaxe 1:8xcooked_beef"
            ),
            "check": lambda act: act["forward"] <= 0 or abs(act["dyaw"]) >= 20.0,
        },
        {
            "kind": "eval_motor_mine_log",
            "system": PURE_AI_SYSTEM_PROMPT,
            "prompt": (
                "SELF pos=4,68,20 yaw=90 pitch=0 hp=20/20 food=20 ground=1 water=0 slot=0 held=stone_axe "
                "goal=gather_wood last_r=0.25(neutral)\n"
                "LOOK oak_log@1.8\n"
                "VOXELS(F+2..F-2 x R-2..R+2):\n"
                "Y-1:#####/#####/#####/#####/#####\n"
                "Y+0:...../..T../...../...../.....\n"
                "Y+1:...../..T../...../...../.....\n"
                "ENTITIES: none\nHOTBAR: 0:1xstone_axe 1:4xcooked_beef"
            ),
            "check": lambda act: bool(act["attack"]),
        },
        {
            "kind": "eval_motor_mine_ore",
            "system": PURE_AI_SYSTEM_PROMPT,
            "prompt": (
                "SELF pos=-14,12,40 yaw=-45 pitch=5 hp=20/20 food=19 ground=1 water=0 slot=0 held=iron_pickaxe "
                "goal=mine_iron last_r=1.00(win)\n"
                "LOOK iron_ore@1.6\n"
                "VOXELS(F+2..F-2 x R-2..R+2):\n"
                "Y-1:#####/#####/#####/#####/#####\n"
                "Y+0:##O##/..O../...../...../.....\n"
                "Y+1:#####/...../...../...../.....\n"
                "ENTITIES: none\nHOTBAR: 0:1xiron_pickaxe 1:16xtorch"
            ),
            "check": lambda act: bool(act["attack"]),
        },
        {
            "kind": "eval_motor_heal_low_hp",
            "system": PURE_AI_SYSTEM_PROMPT,
            "prompt": (
                "SELF pos=22,64,5 yaw=180 pitch=0 hp=5/20 food=10 ground=1 water=0 slot=1 held=cooked_beef "
                "goal=survive_gather last_r=-1.50(fail)\n"
                "LOOK air\n"
                "VOXELS(F+2..F-2 x R-2..R+2):\n"
                "Y-1:#####/#####/#####/#####/#####\n"
                "Y+0:...../...../...../...../.....\n"
                "Y+1:...../...../...../...../.....\n"
                "ENTITIES: !zombie@9.5(170d)\nHOTBAR: 0:1xiron_sword 1:6xcooked_beef"
            ),
            "check": lambda act: bool(act["use"]) or act["forward"] != -1,
        },
        {
            "kind": "eval_motor_jump_ledge",
            "system": PURE_AI_SYSTEM_PROMPT,
            "prompt": (
                "SELF pos=0,64,0 yaw=0 pitch=0 hp=20/20 food=20 ground=1 water=0 slot=0 held=hand "
                "goal=explore last_r=-0.50(fail)\n"
                "LOOK grass_block@1.1\n"
                "VOXELS(F+2..F-2 x R-2..R+2):\n"
                "Y-1:#####/#####/#####/#####/#####\n"
                "Y+0:#####/#####/...../...../.....\n"
                "Y+1:...../...../...../...../.....\n"
                "ENTITIES: $drop:oak_log@2.1(0d)\nHOTBAR: 0:1xstone_pickaxe"
            ),
            "check": lambda act: (act["forward"] == 1 and act["jump"]) or abs(act["dyaw"]) >= 20.0,
        },
        {
            "kind": "eval_motor_defend_zombie",
            "system": PURE_AI_SYSTEM_PROMPT,
            "prompt": (
                "SELF pos=50,65,-12 yaw=10 pitch=0 hp=16/20 food=18 ground=1 water=0 slot=0 held=iron_sword "
                "goal=defend last_r=0.00(neutral)\n"
                "LOOK air\n"
                "VOXELS(F+2..F-2 x R-2..R+2):\n"
                "Y-1:#####/#####/#####/#####/#####\n"
                "Y+0:...../...../...../...../.....\n"
                "Y+1:...../...../...../...../.....\n"
                "ENTITIES: !zombie@2.3(4d)\nHOTBAR: 0:1xiron_sword 1:4xcooked_beef"
            ),
            "check": lambda act: bool(act["attack"]) or act["forward"] == -1,
        },
    ]

    # Sample up to 6 anchor holdout planner tests to verify zero catastrophic forgetting
    anchor_cases: list[dict[str, Any]] = []
    for p in anchor_test_paths:
        if not p.is_file():
            continue
        lines = [ln.strip() for ln in p.read_text(encoding="utf-8", errors="ignore").splitlines() if ln.strip()]
        rng.shuffle(lines)
        for ln in lines[:4]:
            try:
                rec = json.loads(ln)
                msgs = rec.get("messages", [])
                if len(msgs) >= 3 and rec.get("expected_tool"):
                    anchor_cases.append({
                        "kind": "eval_anchor_planner",
                        "system": msgs[0]["content"],
                        "prompt": msgs[1]["content"],
                        "expected_tool": rec["expected_tool"],
                    })
            except Exception:
                continue
        if len(anchor_cases) >= 6:
            break
    return motor_cases + anchor_cases[:6]


def load_sleep_state(state_path: pathlib.Path) -> dict[str, Any]:
    if state_path.is_file():
        try:
            return json.loads(state_path.read_text(encoding="utf-8"))
        except Exception:
            pass
    return {
        "cycle_count": 0,
        "seen_hashes": [],
        "targets": {
            "0.8b": {"version": 0, "best_eval_score": 0.0, "active_adapter": ""},
            "4b": {"version": 0, "best_eval_score": 0.0, "active_adapter": ""},
        },
    }


def save_sleep_state(state_path: pathlib.Path, state: dict[str, Any]) -> None:
    state_path.parent.mkdir(parents=True, exist_ok=True)
    # Keep seen_hashes bounded to most recent 250k hashes
    if len(state.get("seen_hashes", [])) > 250_000:
        state["seen_hashes"] = state["seen_hashes"][-250_000:]
    state_path.write_text(json.dumps(state, indent=2), encoding="utf-8")


def ingest_replay_episodes(
    sources: list[pathlib.Path],
    seen_hashes: set[str],
    max_episodes: int,
) -> tuple[list[dict[str, Any]], list[pathlib.Path], list[str]]:
    """Reads new verified replay episodes from local & server directories."""
    episodes: list[dict[str, Any]] = []
    triggers_found: list[pathlib.Path] = []
    new_hashes: list[str] = []

    for src in sources:
        if not src.exists():
            continue
        trig = src / "sleep_trigger.json"
        if trig.is_file():
            triggers_found.append(trig)
        files = sorted(src.glob("episodes*.jsonl")) if src.is_dir() else ([src] if src.is_file() else [])
        for f in files:
            try:
                with f.open("r", encoding="utf-8", errors="ignore") as fh:
                    for line in fh:
                        line = line.strip()
                        if not line:
                            continue
                        h = hashlib.sha1(line.encode("utf-8")).hexdigest()[:16]
                        if h in seen_hashes:
                            continue
                        try:
                            ep = json.loads(line)
                        except Exception:
                            continue
                        if not isinstance(ep, dict) or "observation" not in ep or "action" not in ep:
                            continue
                        ep["_hash"] = h
                        episodes.append(ep)
                        new_hashes.append(h)
                        seen_hashes.add(h)
                        if len(episodes) >= max_episodes:
                            return episodes, triggers_found, new_hashes
            except OSError as exc:
                print(f"[warn] Could not read replay source {f}: {exc}")
    return episodes, triggers_found, new_hashes


def build_training_datasets(
    episodes: list[dict[str, Any]],
    anchor_files: list[pathlib.Path],
    anchor_ratio: float,
    rng: random.Random,
) -> tuple[list[dict[str, Any]], list[dict[str, Any]], list[str]]:
    """
    Constructs:
      - sft_rows: 70% core anchor corpus + 30% verified positive replay episodes
      - dpo_pairs: paired (prompt, chosen, rejected) from winning vs failing episodes
      - grpo_prompts: Pure-AI observation prompts for verifiable rollout optimization
    """
    replay_sft: list[dict[str, Any]] = []
    wins_by_kind: dict[str, list[dict[str, Any]]] = {}
    fails_by_kind: dict[str, list[dict[str, Any]]] = {}
    grpo_prompts: list[str] = []

    for ep in episodes:
        kind = str(ep.get("kind", "pure_ai_motor"))
        obs = str(ep.get("observation", "")).strip()
        act = str(ep.get("action", "")).strip()
        reward = float(ep.get("reward", 0.0))
        outcome = str(ep.get("outcome", "neutral"))
        if not obs or not act:
            continue

        if kind in ("pure_ai_motor", "human_demo"):
            ok, _, _ = validate_motor_action(act)
            if not ok:
                continue
            sys_prompt = PURE_AI_SYSTEM_PROMPT
            grpo_prompts.append(obs)
        else:
            sys_prompt = PLANNER_SYSTEM_PROMPT

        if outcome == "win" or (kind == "human_demo" and reward >= 0.2):
            replay_sft.append({
                "source": f"replay:{kind}",
                "reward": reward,
                "messages": [
                    {"role": "system", "content": sys_prompt},
                    {"role": "user", "content": obs},
                    {"role": "assistant", "content": act},
                ],
            })
            wins_by_kind.setdefault(kind, []).append({"sys": sys_prompt, "obs": obs, "act": act, "r": reward})
        elif outcome == "fail" or reward <= -0.35:
            fails_by_kind.setdefault(kind, []).append({"sys": sys_prompt, "obs": obs, "act": act, "r": reward})

    # Build DPO preference pairs (chosen = high-reward episode, rejected = failing episode)
    dpo_pairs: list[dict[str, Any]] = []
    for kind, wins in wins_by_kind.items():
        fails = fails_by_kind.get(kind, [])
        if not fails:
            continue
        rng.shuffle(wins)
        rng.shuffle(fails)
        for i in range(min(len(wins), len(fails), 400)):
            w = wins[i]
            fl = fails[i]
            dpo_pairs.append({
                "prompt": [
                    {"role": "system", "content": w["sys"]},
                    {"role": "user", "content": w["obs"]},
                ],
                "chosen": [{"role": "assistant", "content": w["act"]}],
                "rejected": [{"role": "assistant", "content": fl["act"]}],
            })

    # Anti-forgetting anchor mix: anchor_ratio / (1 - anchor_ratio) * len(replay_sft)
    clamped_ratio = max(0.0, min(0.90, float(anchor_ratio)))
    want_anchor = (
        int(round(len(replay_sft) * (clamped_ratio / max(0.05, 1.0 - clamped_ratio))))
        if replay_sft
        else 0
    )
    want_anchor = max(want_anchor, min(64, len(replay_sft) * 2)) if replay_sft else 0

    anchor_pool: list[dict[str, Any]] = []
    for af in anchor_files:
        if not af.is_file():
            continue
        lines = af.read_text(encoding="utf-8", errors="ignore").splitlines()
        sample_k = min(len(lines), max(128, want_anchor))
        for ln in rng.sample(lines, sample_k) if sample_k > 0 else []:
            try:
                rec = json.loads(ln)
                msgs = rec.get("messages")
                if isinstance(msgs, list) and len(msgs) >= 3:
                    anchor_pool.append({"source": f"anchor:{af.name}", "messages": msgs[:3]})
            except Exception:
                continue

    rng.shuffle(anchor_pool)
    selected_anchors = anchor_pool[:want_anchor]
    combined_sft = replay_sft + selected_anchors
    rng.shuffle(combined_sft)
    return combined_sft, dpo_pairs, grpo_prompts[:256]


def resolve_base_and_seed(training_root: pathlib.Path, target: str, state: dict[str, Any]) -> tuple[pathlib.Path, pathlib.Path | None, list[pathlib.Path], list[pathlib.Path]]:
    data_dir = training_root / "data"
    runs_dir = training_root / "runs"
    if target == "0.8b":
        base = training_root / "base" / "Qwen3.5-0.8B"
        seed = runs_dir / "minecraft-08b-v2" / "adapter"
        anchors = [data_dir / "pi-08b-train-v2.jsonl", data_dir / "atm10-train-v2.jsonl"]
        tests = [data_dir / "atm10-test-v2.jsonl", data_dir / "planner-test-v3.jsonl"]
    else:
        base = training_root / "base" / "Qwen3.5-4B"
        seed = runs_dir / "atm10-qwen4b-v2" / "adapter"
        anchors = [data_dir / "atm10-train-v2.jsonl", data_dir / "planner-train-v3.jsonl", data_dir / "quest-train-v4.jsonl"]
        tests = [data_dir / "atm10-test-v2.jsonl", data_dir / "planner-test-v3.jsonl"]

    active_prev = state.get("targets", {}).get(target, {}).get("active_adapter", "")
    if active_prev and pathlib.Path(active_prev).is_dir():
        seed_adapter: pathlib.Path | None = pathlib.Path(active_prev)
    elif seed.is_dir():
        seed_adapter = seed
    else:
        seed_adapter = None
    return base, seed_adapter, anchors, tests


def detect_device_precision() -> tuple[bool, bool, bool]:
    """
    Returns (use_bf16, use_fp16, use_4bit_bnb) safely across RTX 50xx (bf16+4bit)
    and Pascal GTX 1060 6GB sm_61 (fp16 LoRA without bnb/bf16).
    """
    import importlib.util
    import torch

    if not torch.cuda.is_available():
        return False, False, False
    major, _ = torch.cuda.get_device_capability(0)
    bf16_ok = bool(major >= 8 and torch.cuda.is_bf16_supported())
    has_bnb = bool(importlib.util.find_spec("bitsandbytes")) and (major >= 7)
    return bf16_ok, (not bf16_ok), has_bnb


def _is_vlm_qwen35(base_dir: pathlib.Path) -> bool:
    cfg_p = base_dir / "config.json"
    if not cfg_p.is_file():
        return False
    try:
        data = json.loads(cfg_p.read_text(encoding="utf-8"))
        archs = data.get("architectures") or []
        return data.get("model_type") == "qwen3_5" or any("ConditionalGeneration" in a for a in archs)
    except Exception:
        return False


def load_base_model_for_device(base_dir: pathlib.Path, for_training: bool = False):
    """Loads Qwen3.5 (or CausalLM) cleanly in 4-bit NF4 (Ampere+) or FP16 (Pascal GTX 1060)."""
    import torch
    from transformers import AutoModelForCausalLM

    use_bf16, use_fp16, use_4bit = detect_device_precision()
    dtype = torch.bfloat16 if use_bf16 else (torch.float16 if use_fp16 else torch.float32)

    kwargs: dict[str, Any] = {
        "device_map": "auto",
        "trust_remote_code": True,
    }
    if use_4bit:
        from transformers import BitsAndBytesConfig
        kwargs["quantization_config"] = BitsAndBytesConfig(
            load_in_4bit=True,
            bnb_4bit_quant_type="nf4",
            bnb_4bit_use_double_quant=True,
            bnb_4bit_compute_dtype=dtype,
        )
    else:
        kwargs["dtype"] = dtype

    if _is_vlm_qwen35(base_dir):
        from transformers import AutoModelForImageTextToText
        model = AutoModelForImageTextToText.from_pretrained(str(base_dir), **kwargs)
    else:
        try:
            model = AutoModelForCausalLM.from_pretrained(str(base_dir), **kwargs)
        except ValueError:
            from transformers import AutoModelForImageTextToText
            model = AutoModelForImageTextToText.from_pretrained(str(base_dir), **kwargs)
    return model, use_bf16, use_fp16, use_4bit


def evaluate_model_with_transformers(
    base_dir: pathlib.Path,
    adapter_dir: pathlib.Path | None,
    eval_cases: list[dict[str, Any]],
) -> tuple[float, dict[str, Any]]:
    """Loads model + adapter (4-bit on Ampere+, FP16 on Pascal GTX 1060) and runs Eval Gate."""
    import torch
    from peft import PeftModel
    from transformers import AutoTokenizer

    tokenizer = AutoTokenizer.from_pretrained(str(base_dir), trust_remote_code=True)
    model, _, _, _ = load_base_model_for_device(base_dir, for_training=False)
    if adapter_dir and adapter_dir.is_dir():
        model = PeftModel.from_pretrained(model, str(adapter_dir))
    model.eval()

    passed = 0
    motor_valid = 0
    motor_total = 0
    details = []
    for case in eval_cases:
        msgs = [
            {"role": "system", "content": case["system"]},
            {"role": "user", "content": case["prompt"]},
        ]
        prompt_text = tokenizer.apply_chat_template(
            msgs, tokenize=False, add_generation_prompt=True, enable_thinking=False
        )
        inputs = tokenizer(prompt_text, return_tensors="pt").to(model.device)
        with torch.no_grad():
            out_ids = model.generate(
                **inputs, max_new_tokens=180, do_sample=False, temperature=None, top_p=None
            )
        gen = tokenizer.decode(out_ids[0][inputs["input_ids"].shape[1] :], skip_special_tokens=True)

        if case["kind"].startswith("eval_motor"):
            motor_total += 1
            ok, act, err = validate_motor_action(gen)
            if ok and act is not None:
                motor_valid += 1
                sem_ok = bool(case["check"](act))
            else:
                sem_ok = False
            passed += int(ok and sem_ok)
            details.append({"kind": case["kind"], "json_ok": ok, "sem_ok": sem_ok, "err": err})
        else:
            try:
                obj = json.loads(sanitize_json_text(gen))
                tool_ok = str(obj.get("tool", "")).strip() == case["expected_tool"]
            except Exception:
                tool_ok = False
            passed += int(tool_ok)
            details.append({"kind": case["kind"], "tool_ok": tool_ok, "expected": case["expected_tool"]})

    del model
    torch.cuda.empty_cache()
    total = max(1, len(eval_cases))
    return round(passed / total, 4), {
        "passed": passed,
        "total": total,
        "motor_json_valid": f"{motor_valid}/{motor_total}",
        "details": details,
    }


def run_qlora_cycle(
    base_dir: pathlib.Path,
    seed_adapter: pathlib.Path | None,
    out_dir: pathlib.Path,
    sft_rows: list[dict[str, Any]],
    dpo_pairs: list[dict[str, Any]],
    grpo_prompts: list[str],
    cfg: dict[str, Any],
    mode: str,
) -> pathlib.Path:
    """Runs LoRA SFT + optional DPO / GRPO (4-bit BF16 on RTX 30/40/50, FP16 on GTX 1060 6GB)."""
    import torch
    from datasets import Dataset
    from peft import LoraConfig, PeftModel, get_peft_model, prepare_model_for_kbit_training
    from transformers import AutoTokenizer
    from trl import SFTConfig, SFTTrainer

    adapter_out = out_dir / "adapter"
    out_dir.mkdir(parents=True, exist_ok=True)

    tokenizer = AutoTokenizer.from_pretrained(str(base_dir), trust_remote_code=True)
    if tokenizer.pad_token is None:
        tokenizer.pad_token = tokenizer.eos_token

    model, use_bf16, use_fp16, use_4bit = load_base_model_for_device(base_dir, for_training=True)
    if use_4bit:
        model = prepare_model_for_kbit_training(model, use_gradient_checkpointing=True)
    else:
        if hasattr(model, "gradient_checkpointing_enable"):
            model.gradient_checkpointing_enable()
        if hasattr(model, "enable_input_require_grads"):
            model.enable_input_require_grads()

    low_vram = (not use_bf16)  # GTX 1060 6GB Pascal mode: batch=1, accum=8, seq=768
    sft_bs = 1 if low_vram else 2
    sft_accum = 8 if low_vram else 4
    max_seq = 768 if low_vram else 1024

    if seed_adapter and seed_adapter.is_dir():
        print(f"[train] Chaining LoRA recursively from previous adapter: {seed_adapter}")
        model = PeftModel.from_pretrained(model, str(seed_adapter), is_trainable=True)
    else:
        rank = int(cfg.get("lora_rank", 16))
        lora_cfg = LoraConfig(
            r=rank,
            lora_alpha=rank,
            lora_dropout=0.05,
            bias="none",
            task_type="CAUSAL_LM",
            target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
        )
        model = get_peft_model(model, lora_cfg)

    # Mixed-precision FP16 GradScaler requires trainable LoRA parameters in FP32 while base stays FP16
    if use_fp16:
        for p in model.parameters():
            if p.requires_grad and p.dtype != torch.float32:
                p.data = p.data.to(torch.float32)

    # 1. Rejection-Sampled SFT with 70/30 anchor mix
    if sft_rows:
        sft_texts = [
            {"text": tokenizer.apply_chat_template(r["messages"], tokenize=False, enable_thinking=False)}
            for r in sft_rows
        ]
        sft_ds = Dataset.from_list(sft_texts)
        sft_args = SFTConfig(
            output_dir=str(out_dir / "sft_ckpt"),
            num_train_epochs=float(cfg.get("sft_epochs", 1)),
            per_device_train_batch_size=sft_bs,
            gradient_accumulation_steps=sft_accum,
            learning_rate=float(cfg.get("learning_rate", 1.5e-4)),
            bf16=use_bf16,
            fp16=use_fp16,
            logging_steps=10,
            save_strategy="no",
            dataset_text_field="text",
            max_length=max_seq,
            report_to="none",
        )
        trainer = SFTTrainer(model=model, processing_class=tokenizer, train_dataset=sft_ds, args=sft_args)
        trainer.train()
        del trainer

    # 2. DPO preference pass (winning vs failing episodes)
    if mode == "sft_dpo" and len(dpo_pairs) >= 4:
        from trl import DPOConfig, DPOTrainer

        dpo_formatted = []
        for p in dpo_pairs:
            dpo_formatted.append({
                "prompt": tokenizer.apply_chat_template(p["prompt"], tokenize=False, add_generation_prompt=True, enable_thinking=False),
                "chosen": p["chosen"][0]["content"] + tokenizer.eos_token,
                "rejected": p["rejected"][0]["content"] + tokenizer.eos_token,
            })
        dpo_ds = Dataset.from_list(dpo_formatted)
        dpo_args = DPOConfig(
            output_dir=str(out_dir / "dpo_ckpt"),
            num_train_epochs=float(cfg.get("dpo_epochs", 1)),
            per_device_train_batch_size=1,
            gradient_accumulation_steps=sft_accum,
            learning_rate=float(cfg.get("learning_rate", 1.5e-4)) * 0.15,
            beta=float(cfg.get("dpo_beta", 0.1)),
            bf16=use_bf16,
            fp16=use_fp16,
            logging_steps=10,
            save_strategy="no",
            report_to="none",
        )
        dpo_trainer = DPOTrainer(model=model, ref_model=None, processing_class=tokenizer, train_dataset=dpo_ds, args=dpo_args)
        dpo_trainer.train()
        del dpo_trainer

    # 3. Optional GRPO verifiable-reward pass
    if mode == "grpo" and len(grpo_prompts) >= 4:
        from trl import GRPOConfig, GRPOTrainer

        grpo_ds = Dataset.from_list([
            {
                "prompt": tokenizer.apply_chat_template(
                    [{"role": "system", "content": PURE_AI_SYSTEM_PROMPT}, {"role": "user", "content": obs}],
                    tokenize=False,
                    add_generation_prompt=True,
                    enable_thinking=False,
                ),
                "raw_obs": obs,
            }
            for obs in grpo_prompts
        ])

        def verifiable_reward_fn(completions: list[str], raw_obs: list[str], **kwargs: Any) -> list[float]:
            return [score_motor_completion(o, c) for o, c in zip(raw_obs, completions)]

        grpo_args = GRPOConfig(
            output_dir=str(out_dir / "grpo_ckpt"),
            max_steps=int(cfg.get("grpo_max_steps", 60)),
            num_generations=int(cfg.get("grpo_num_generations", 4)),
            per_device_train_batch_size=1,
            gradient_accumulation_steps=sft_accum,
            max_completion_length=110,
            learning_rate=float(cfg.get("learning_rate", 1.5e-4)) * 0.25,
            bf16=use_bf16,
            fp16=use_fp16,
            logging_steps=5,
            save_strategy="no",
            report_to="none",
        )
        grpo_trainer = GRPOTrainer(
            model=model,
            processing_class=tokenizer,
            reward_funcs=verifiable_reward_fn,
            train_dataset=grpo_ds,
            args=grpo_args,
        )
        grpo_trainer.train()
        del grpo_trainer

    model.save_pretrained(str(adapter_out))
    tokenizer.save_pretrained(str(adapter_out))
    del model
    torch.cuda.empty_cache()
    return adapter_out


def export_and_register_ollama(
    training_root: pathlib.Path,
    base_dir: pathlib.Path,
    adapter_dir: pathlib.Path,
    out_dir: pathlib.Path,
    ollama_model_name: str,
    quant_type: str,
) -> bool:
    """Merges LoRA -> FP16 -> GGUF -> Q4_K_M -> `ollama create`."""
    import torch
    from peft import PeftModel
    from transformers import AutoModelForCausalLM, AutoTokenizer

    merged_dir = out_dir / "merged_fp16"
    f16_gguf = out_dir / "model-f16.gguf"
    q_gguf = out_dir / f"model-{quant_type.lower()}.gguf"
    modelfile = out_dir / "Modelfile.gguf"

    print(f"[export] Merging LoRA adapter into {merged_dir} ...")
    if _is_vlm_qwen35(base_dir):
        from transformers import AutoModelForImageTextToText
        base_model = AutoModelForImageTextToText.from_pretrained(str(base_dir), dtype=torch.float16, device_map="cpu", trust_remote_code=True)
    else:
        try:
            base_model = AutoModelForCausalLM.from_pretrained(str(base_dir), dtype=torch.float16, device_map="cpu", trust_remote_code=True)
        except ValueError:
            from transformers import AutoModelForImageTextToText
            base_model = AutoModelForImageTextToText.from_pretrained(str(base_dir), dtype=torch.float16, device_map="cpu", trust_remote_code=True)
    merged = PeftModel.from_pretrained(base_model, str(adapter_dir)).merge_and_unload()
    merged.save_pretrained(str(merged_dir), safe_serialization=True)
    AutoTokenizer.from_pretrained(str(base_dir), trust_remote_code=True).save_pretrained(str(merged_dir))
    del merged, base_model

    convert_py = training_root / "llama.cpp" / "convert_hf_to_gguf.py"
    quant_exe = training_root / "llama-bin" / "llama-quantize.exe"
    if not convert_py.is_file() or not quant_exe.is_file():
        print(f"[export] Missing llama.cpp tools ({convert_py} or {quant_exe}); keeping merged HF weights.")
        return False

    subprocess.run([sys.executable, str(convert_py), str(merged_dir), "--outfile", str(f16_gguf), "--outtype", "f16"], check=True)
    subprocess.run([str(quant_exe), str(f16_gguf), str(q_gguf), quant_type], check=True)
    if f16_gguf.is_file():
        f16_gguf.unlink(missing_ok=True)
    shutil.rmtree(merged_dir, ignore_errors=True)

    modelfile.write_text(
        f"FROM ./{q_gguf.name}\n"
        "RENDERER qwen3.5\n"
        "PARSER qwen3.5\n"
        "PARAMETER num_ctx 4096\n"
        "PARAMETER presence_penalty 1.2\n"
        "PARAMETER temperature 0.3\n"
        "PARAMETER top_k 20\n"
        "PARAMETER top_p 0.9\n",
        encoding="utf-8",
    )
    print(f"[export] Registering Ollama model '{ollama_model_name}' ...")
    try:
        subprocess.run(["ollama", "create", ollama_model_name, "-f", str(modelfile)], cwd=str(out_dir), check=True)
    except (subprocess.CalledProcessError, FileNotFoundError) as exc:
        print(f"[export] Ollama offline during Sleep Shift ({exc}); saved {modelfile} for post-shift registration.")
    return True


def main() -> int:
    parser = argparse.ArgumentParser(description="Sleep-Cycle Recursive Self-Trainer for Modern Tekkit Bots")
    parser.add_argument("--config", type=pathlib.Path, default=None, help="Optional override config JSON")
    parser.add_argument("--target", choices=["0.8b", "4b", "both"], default=None, help="Which model size to update")
    parser.add_argument("--mode", choices=["sft", "sft_dpo", "grpo"], default=None, help="Training algorithm")
    parser.add_argument("--replay-dir", action="append", default=[], help="Extra replay directory to ingest")
    parser.add_argument("--dry-run", action="store_true", help="Ingest, build datasets, verify Eval Gate logic, without GPU write")
    parser.add_argument("--check-ready", action="store_true", help="Exit 0 if enabled & enough new episodes exist, else exit 2")
    parser.add_argument("--force", action="store_true", help="Run even if `enabled` is false in config")
    parser.add_argument("--status", action="store_true", help="Print sleep-training status & exit")
    args = parser.parse_args()

    cfg = load_config(args.config)
    training_root = pathlib.Path(cfg.get("training_root", "G:/Archives/MinecraftBetaRaytracing/training"))
    state_path = training_root / "sleep_state.json"
    state = load_sleep_state(state_path)

    sources = [pathlib.Path(p) for p in cfg.get("replay_sources", []) if p]
    sources.extend(pathlib.Path(p) for p in args.replay_dir if p)

    if args.status:
        print(json.dumps({
            "enabled": bool(cfg.get("enabled", False)),
            "training_root": str(training_root),
            "target": cfg.get("target", "0.8b"),
            "mode": cfg.get("mode", "sft_dpo"),
            "replay_sources": [str(s) for s in sources],
            "cycle_count": state.get("cycle_count", 0),
            "seen_episodes": len(state.get("seen_hashes", [])),
            "targets": state.get("targets", {}),
        }, indent=2))
        return 0

    if not cfg.get("enabled", False) and not args.force and not args.dry_run:
        print("[sleep_train] DISABLED in config (`enabled: false`). Enable with manage_overnight_training.ps1 -Enable or pass --force.")
        return 0

    target_arg = args.target or str(cfg.get("target", "0.8b"))
    targets = ["0.8b", "4b"] if target_arg == "both" else [target_arg]
    mode = args.mode or str(cfg.get("mode", "sft_dpo"))
    rng = random.Random(20261222 + int(state.get("cycle_count", 0)))

    seen_set = set(state.get("seen_hashes", []))
    episodes, triggers, new_hashes = ingest_replay_episodes(
        sources, seen_set, int(cfg.get("max_replay_episodes_per_cycle", 2000))
    )
    print(f"[sleep_train] Ingested {len(episodes)} new replay episode(s) from {len(sources)} source(s) (triggers={len(triggers)}).")

    min_eps = int(cfg.get("min_new_episodes", 24))
    if args.check_ready:
        if len(episodes) >= min_eps or len(triggers) > 0:
            print(f"[sleep_train] READY ({len(episodes)} new episodes, {len(triggers)} triggers).")
            return 0
        print(f"[sleep_train] NOT_READY (have {len(episodes)}/{min_eps} new episodes).")
        return 2
    if len(episodes) < min_eps and not args.dry_run and not args.force:
        print(f"[sleep_train] Need at least {min_eps} new episodes (have {len(episodes)}). Skipping training until more gameplay is collected.")
        return 0

    for target in targets:
        base_dir, seed_adapter, anchor_files, test_files = resolve_base_and_seed(training_root, target, state)
        sft_rows, dpo_pairs, grpo_prompts = build_training_datasets(
            episodes, anchor_files, float(cfg.get("anchor_ratio", 0.70)), rng
        )
        eval_suite = build_eval_suite(test_files, rng)

        n_replay_sft = sum(1 for r in sft_rows if str(r.get("source", "")).startswith("replay:"))
        n_anchor_sft = len(sft_rows) - n_replay_sft
        print(
            f"[sleep_train:{target}] base={base_dir.name} seed={seed_adapter.name if seed_adapter else 'none'} | "
            f"SFT={len(sft_rows)} (replay={n_replay_sft}, anchor={n_anchor_sft}) | DPO_pairs={len(dpo_pairs)} | "
            f"GRPO_prompts={len(grpo_prompts)} | EvalCases={len(eval_suite)}"
        )

        if args.dry_run:
            # Verify synthetic eval scoring & anti-forgetting ratio invariants during dry-run
            sample_ok = score_motor_completion(
                eval_suite[0]["prompt"],
                json.dumps({
                    "forward": 0, "strafe": 0, "dyaw": 45.0, "dpitch": 0.0,
                    "jump": False, "sneak": False, "sprint": False, "attack": False,
                    "use": False, "hotbar": 0, "duration_ticks": 10, "say": "",
                }),
            )
            sample_bad = score_motor_completion(
                eval_suite[0]["prompt"],
                json.dumps({
                    "forward": 1, "strafe": 0, "dyaw": 0.0, "dpitch": 0.0,
                    "jump": False, "sneak": False, "sprint": True, "attack": False,
                    "use": False, "hotbar": 0, "duration_ticks": 10, "say": "",
                }),
            )
            assert sample_ok > sample_bad, f"Eval scorer sanity failed: {sample_ok} <= {sample_bad}"
            print(f"[sleep_train:{target}] DRY-RUN OK (lava_avoid_score={sample_ok} > lava_walk_score={sample_bad}; base_exists={base_dir.is_dir()})")
            continue

        if not base_dir.is_dir():
            print(f"[sleep_train:{target}] Base model missing at {base_dir}; skipping.")
            continue
        if not sft_rows and not dpo_pairs and not grpo_prompts:
            print(f"[sleep_train:{target}] No usable winning/failing replay rows after validation; skipping.")
            continue

        tstate = state.setdefault("targets", {}).setdefault(target, {"version": 0, "best_eval_score": 0.0, "active_adapter": ""})
        next_ver = int(tstate.get("version", 0)) + 1
        stamp = datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
        run_dir = training_root / "runs" / f"sleep-{target}-v{next_ver}-{stamp}"

        baseline_score = float(tstate.get("best_eval_score", 0.0))
        if baseline_score <= 0.0:
            baseline_score, base_detail = evaluate_model_with_transformers(base_dir, seed_adapter, eval_suite)
            print(f"[eval:{target}] Baseline score = {baseline_score:.4f} ({base_detail['passed']}/{base_detail['total']})")

        t0 = time.time()
        adapter_out = run_qlora_cycle(base_dir, seed_adapter, run_dir, sft_rows, dpo_pairs, grpo_prompts, cfg, mode)
        train_sec = round(time.time() - t0, 1)

        cand_score, cand_detail = evaluate_model_with_transformers(base_dir, adapter_out, eval_suite)
        min_pass = float(cfg.get("eval_min_pass_rate", 0.80))
        margin = float(cfg.get("eval_allow_regression_margin", 0.0))
        promoted = (cand_score >= baseline_score - margin) and (cand_score >= min_pass)

        report = {
            "timestamp": datetime.now(timezone.utc).isoformat(),
            "target": target,
            "mode": mode,
            "version": next_ver,
            "train_seconds": train_sec,
            "replay_episodes": len(episodes),
            "sft_rows": len(sft_rows),
            "dpo_pairs": len(dpo_pairs),
            "baseline_score": baseline_score,
            "candidate_score": cand_score,
            "promoted": promoted,
            "eval_detail": cand_detail,
        }
        (run_dir / "sleep_report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        with (training_root / "runs" / "sleep-history.jsonl").open("a", encoding="utf-8") as hf:
            hf.write(json.dumps(report) + "\n")

        if promoted:
            print(f"[eval:{target}] PROMOTED v{next_ver}! ({cand_score:.4f} >= baseline {baseline_score:.4f})")
            ollama_name = str(cfg.get("ollama_model_08b" if target == "0.8b" else "ollama_model_4b"))
            export_and_register_ollama(
                training_root, base_dir, adapter_out, run_dir, ollama_name, str(cfg.get("quant_type", "Q4_K_M"))
            )
            tstate["version"] = next_ver
            tstate["best_eval_score"] = cand_score
            tstate["active_adapter"] = str(adapter_out)
        else:
            print(
                f"[eval:{target}] ROLLBACK: candidate v{next_ver} scored {cand_score:.4f} "
                f"(baseline={baseline_score:.4f}, min_pass={min_pass:.2f}). Keeping previous model."
            )

    if not args.dry_run:
        state["cycle_count"] = int(state.get("cycle_count", 0)) + 1
        state.setdefault("seen_hashes", []).extend(new_hashes)
        save_sleep_state(state_path, state)
        for trig in triggers:
            try:
                trig.unlink(missing_ok=True)
            except OSError:
                pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
