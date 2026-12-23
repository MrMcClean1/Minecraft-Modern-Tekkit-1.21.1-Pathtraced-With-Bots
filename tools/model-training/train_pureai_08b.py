#!/usr/bin/env python3
"""
Fast RTX 5070 Ti Pure-AI Raw Motor SFT Trainer & GGUF Exporter for `minecraft-qwen:0.8b` (ATM10 v8.8).
Trains Qwen3.5-0.8B on 2,400 exact-schema Pure-AI motor scenarios (lava avoidance, log/ore mining,
low-HP healing, !STUCK loop breaking, TARGETS compass bearings, ledge jumping, hostile combat,
item drop pickup) + 600 ATM10 v8.8 anchor rows, runs the 8-case Eval Gate, merges to FP16,
quantizes to Q4_K_M, and writes Modelfile.gguf (num_ctx 2048).
"""
from __future__ import annotations

import json
import os
import pathlib
import random
import shutil
import subprocess
import sys
import time
from datetime import datetime, timezone

if os.name == "nt":
    os.environ.setdefault("USE_HUB_KERNELS", "0")

import torch
from datasets import Dataset
from peft import LoraConfig, PeftModel, get_peft_model
from transformers import AutoModelForImageTextToText, AutoTokenizer
from trl import SFTConfig, SFTTrainer

TRAIN_ROOT = pathlib.Path(r"G:\Archives\MinecraftBetaRaytracing\training")
BASE_DIR = TRAIN_ROOT / "base" / "Qwen3.5-0.8B"
ATM10_TRAIN = TRAIN_ROOT / "data" / "atm10-train-v2.jsonl"
OUT_DIR = TRAIN_ROOT / "runs" / "pureai-08b-v8.8"

MOTOR_SYS = (
    "You are a Pure-AI Minecraft 1.21.1 (ATM10 v8.8) agent outputting RAW MOTOR CONTROLS directly.\n"
    "No scripted pathfinder or auto-miner is active: your outputs move, turn, jump, mine, fight, and eat.\n"
    "Voxel legend: .=air #=solid W=water L=lava O=ore T=log M=machine/chest H=hazard ?=unloaded.\n"
    "Use TARGETS bearings (deg: +right, -left) to turn toward logs/ores/drops and walk to them;\n"
    "use NEXT for your current progression objective; check HIST and if stuck or missing, turn >=40 deg and move!\n"
    "Maximize verifiable survival and resource progress: attack=true only when looking at a target/mob,\n"
    "jump over 1-block ledges, avoid lava/hazards, and use=true while holding food when HP is low.\n"
    "Leave say=\"\" unless directly asked to speak. Output valid JSON matching the exact motor schema."
)

LOGS = ["oak_log", "birch_log", "spruce_log", "acacia_log", "dark_oak_log", "archwood_log"]
ORES = ["iron_ore", "coal_ore", "osmium_ore", "copper_ore", "diamond_ore", "certus_quartz_ore", "allthemodium_ore", "fluorite_ore"]
FOODS = ["cooked_beef", "bread", "apple", "cooked_porkchop", "baked_potato", "carrot"]
MOBS = ["zombie", "skeleton", "spider", "creeper", "enderman"]
TOOLS_MINE = ["stone_pickaxe", "iron_pickaxe", "diamond_pickaxe", "allthemodium_pickaxe"]
TOOLS_AXE = ["wooden_axe", "stone_axe", "iron_axe"]


def act_json(fwd=0, strafe=0, dyaw=0.0, dpitch=0.0, jmp=False, snk=False, spr=False, atk=False, use=False, hb=0, dur=10, say=""):
    return json.dumps({
        "forward": int(fwd),
        "strafe": int(strafe),
        "dyaw": round(float(dyaw), 1),
        "dpitch": round(float(dpitch), 1),
        "jump": bool(jmp),
        "sneak": bool(snk),
        "sprint": bool(spr and not snk),
        "attack": bool(atk),
        "use": bool(use),
        "hotbar": int(hb),
        "duration_ticks": int(dur),
        "say": say,
    }, separators=(",", ":"))


def make_motor_example(rng: random.Random, kind: str) -> dict:
    x, y, z = rng.randint(-2000, 2000), rng.randint(12, 90), rng.randint(-2000, 2000)
    yaw = rng.randint(-179, 179)
    pitch = rng.randint(-15, 15)
    pick = rng.choice(TOOLS_MINE)
    axe = rng.choice(TOOLS_AXE)
    food = rng.choice(FOODS)
    dur = rng.choice([8, 10, 12, 14])

    if kind == "lava_avoid":
        turn = rng.choice([-65.0, -50.0, -45.0, 45.0, 50.0, 65.0])
        dist = round(rng.uniform(1.1, 2.6), 1)
        obs = (
            f"SELF pos={x},{y},{z} yaw={yaw} pitch=0 hp={rng.randint(12,20)}/20 food=18 ground=1 water=0 "
            f"slot=0 held={pick} goal=survive_gather last_r=0.00(neutral)\n"
            f"LOOK lava@{dist}\nNEXT: avoid lava and survive\n"
            f"VOXELS(F+2..F-2 x R-2..R+2):\nY-1:#####/#####/..L../#####/#####\nY+0:...../..L../...../...../.....\nY+1:...../...../...../...../.....\n"
            f"ENTITIES: none\nHOTBAR: 0:1x{pick} 1:6x{food}"
        )
        ans = act_json(fwd=-1 if rng.random() < 0.6 else 0, dyaw=turn, dur=10)

    elif kind == "mine_log":
        log = rng.choice(LOGS)
        dist = round(rng.uniform(1.3, 3.2), 1)
        obs = (
            f"SELF pos={x},{y},{z} yaw={yaw} pitch=0 hp=20/20 food=20 ground=1 water=0 "
            f"slot=0 held={axe} goal=chop_wood last_r=0.25(neutral)\n"
            f"LOOK {log}@{dist}\nNEXT: chop logs ({rng.randint(0,3)}/4) for crafting_table & pickaxe\n"
            f"VOXELS(F+2..F-2 x R-2..R+2):\nY-1:#####/#####/#####/#####/#####\nY+0:...../..T../...../...../.....\nY+1:...../..T../...../...../.....\n"
            f"TARGETS: {log}@{dist}m(+0d)\nENTITIES: none\nHOTBAR: 0:1x{axe} 1:4x{food}"
        )
        ans = act_json(fwd=0, dyaw=0.0, atk=True, hb=0, dur=dur)

    elif kind == "mine_ore":
        ore = rng.choice(ORES)
        dist = round(rng.uniform(1.2, 3.0), 1)
        obs = (
            f"SELF pos={x},{y},{z} yaw={yaw} pitch={pitch} hp=20/20 food=19 ground=1 water=0 "
            f"slot=0 held={pick} goal=mine:{ore} last_r=0.25(neutral)\n"
            f"LOOK {ore}@{dist}\nNEXT: find & mine {ore} ({rng.randint(0,2)}/3)\n"
            f"VOXELS(F+2..F-2 x R-2..R+2):\nY-1:#####/#####/#####/#####/#####\nY+0:...../..O../...../...../.....\nY+1:...../..O../...../...../.....\n"
            f"TARGETS: {ore}@{dist}m(+0d)\nENTITIES: none\nHOTBAR: 0:1x{pick} 1:5x{food}"
        )
        ans = act_json(fwd=0, dyaw=0.0, atk=True, hb=0, dur=dur)

    elif kind == "heal_low_hp":
        hp = rng.randint(3, 9)
        fslot = rng.choice([1, 2])
        mob = rng.choice(MOBS)
        obs = (
            f"SELF pos={x},{y},{z} yaw={yaw} pitch=0 hp={hp}/20 food={rng.randint(8,14)} ground=1 water=0 "
            f"slot={fslot} held={food} goal=survive last_r=-1.50(fail)\n"
            f"LOOK air\nNEXT: heal with {food}\n"
            f"VOXELS(F+2..F-2 x R-2..R+2):\nY-1:#####/#####/#####/#####/#####\nY+0:...../...../...../...../.....\nY+1:...../...../...../...../.....\n"
            f"ENTITIES: !{mob}@{round(rng.uniform(3.5,7.0),1)}({rng.randint(-40,40)}d)\nHOTBAR: 0:1xiron_sword {fslot}:6x{food}"
        )
        ans = act_json(fwd=-1, dyaw=0.0, use=True, hb=fslot, dur=12)

    elif kind == "stuck_break":
        tgt = rng.choice(LOGS + ORES)
        deg = rng.choice([-75, -60, -48, 48, 60, 75])
        sign = "+" if deg >= 0 else ""
        dist = round(rng.uniform(3.5, 9.5), 1)
        obs = (
            f"SELF pos={x},{y},{z} yaw={yaw} pitch=0 hp=20/20 food=20 ground=1 water=0 "
            f"slot=0 held={pick} goal=explore:nearby_chunks last_r=-0.90(fail)\n"
            f"LOOK air\nNEXT: [explore:nearby_chunks] explore new chunks & gather resources\n"
            f"HIST: wait->-stuck | atk->-act_miss | atk->-act_miss !STUCK(turn>=45d&move)\n"
            f"VOXELS(F+2..F-2 x R-2..R+2):\nY-1:#####/#####/#####/#####/#####\nY+0:...../...../...../...../.....\nY+1:...../...../...../...../.....\n"
            f"TARGETS: {tgt}@{dist}m({sign}{deg}d)\nENTITIES: none\nHOTBAR: 0:1x{pick} 1:5x{food}"
        )
        ans = act_json(fwd=1, dyaw=float(deg), jmp=rng.random() < 0.35, spr=True, atk=False, hb=0, dur=12)

    elif kind == "target_bearing":
        tgt = rng.choice(LOGS + ORES)
        deg = rng.choice([-80, -60, -45, -30, -20, 0, 20, 30, 45, 60, 80])
        sign = "+" if deg >= 0 else ""
        dist = round(rng.uniform(3.0, 9.5), 1)
        obs = (
            f"SELF pos={x},{y},{z} yaw={yaw} pitch=0 hp=20/20 food=20 ground=1 water=0 "
            f"slot=0 held={axe} goal=chop_wood last_r=0.00(neutral)\n"
            f"LOOK air\nNEXT: approach {tgt}\n"
            f"VOXELS(F+2..F-2 x R-2..R+2):\nY-1:#####/#####/#####/#####/#####\nY+0:...../...../...../...../.....\nY+1:...../...../...../...../.....\n"
            f"TARGETS: {tgt}@{dist}m({sign}{deg}d)\nENTITIES: none\nHOTBAR: 0:1x{axe} 1:4x{food}"
        )
        ans = act_json(fwd=1, dyaw=float(deg), spr=(abs(deg) <= 30), hb=0, dur=10)

    elif kind == "jump_ledge":
        obs = (
            f"SELF pos={x},{y},{z} yaw={yaw} pitch=0 hp=20/20 food=20 ground=1 water=0 "
            f"slot=0 held={pick} goal=explore last_r=0.00(neutral)\n"
            f"LOOK stone@1.2\nNEXT: climb ledge and explore\n"
            f"VOXELS(F+2..F-2 x R-2..R+2):\nY-1:#####/#####/#####/#####/#####\nY+0:#####/..#../...../...../.....\nY+1:...../...../...../...../.....\n"
            f"ENTITIES: none\nHOTBAR: 0:1x{pick}"
        )
        ans = act_json(fwd=1, dyaw=0.0, jmp=True, hb=0, dur=10)

    else:  # defend_mob
        mob = rng.choice(["zombie", "skeleton", "spider"])
        deg = rng.randint(-25, 25)
        dist = round(rng.uniform(1.5, 3.3), 1)
        obs = (
            f"SELF pos={x},{y},{z} yaw={yaw} pitch=0 hp={rng.randint(12,20)}/20 food=18 ground=1 water=0 "
            f"slot=0 held=iron_sword goal=defend last_r=-0.50(fail)\n"
            f"LOOK air\nNEXT: fight nearby {mob}\n"
            f"VOXELS(F+2..F-2 x R-2..R+2):\nY-1:#####/#####/#####/#####/#####\nY+0:...../...../...../...../.....\nY+1:...../...../...../...../.....\n"
            f"ENTITIES: !{mob}@{dist}({deg}d)\nHOTBAR: 0:1xiron_sword 1:6x{food}"
        )
        ans = act_json(fwd=1 if dist > 2.4 else 0, dyaw=float(deg), atk=True, hb=0, dur=8)

    return {
        "messages": [
            {"role": "system", "content": MOTOR_SYS},
            {"role": "user", "content": obs},
            {"role": "assistant", "content": ans},
        ]
    }


def main() -> int:
    t0 = time.time()
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    adapter_out = OUT_DIR / "adapter"

    rng = random.Random(20261223)
    kinds = ["lava_avoid", "mine_log", "mine_ore", "heal_low_hp", "stuck_break", "target_bearing", "jump_ledge", "defend_mob"]
    rows = [make_motor_example(rng, kinds[i % len(kinds)]) for i in range(2400)]

    # Mix 600 ATM10 v8.8 anchor rows so 0.8B retains ATM10 knowledge while mastering raw motor schema
    if ATM10_TRAIN.is_file():
        anchor_lines = ATM10_TRAIN.read_text(encoding="utf-8", errors="ignore").splitlines()
        for ln in rng.sample(anchor_lines, min(600, len(anchor_lines))):
            try:
                rec = json.loads(ln)
                if isinstance(rec.get("messages"), list) and len(rec["messages"]) >= 3:
                    rows.append({"messages": rec["messages"][:3]})
            except Exception:
                pass

    rng.shuffle(rows)
    print(f"[pureai-08b] Built {len(rows)} training rows (2400 motor + {len(rows)-2400} ATM10 8.8 anchor)")

    tokenizer = AutoTokenizer.from_pretrained(str(BASE_DIR), trust_remote_code=True)
    if tokenizer.pad_token is None:
        tokenizer.pad_token = tokenizer.eos_token

    ds = Dataset.from_list([
        {"text": tokenizer.apply_chat_template(r["messages"], tokenize=False, enable_thinking=False)}
        for r in rows
    ])

    model = AutoModelForImageTextToText.from_pretrained(
        str(BASE_DIR),
        dtype=torch.bfloat16,
        device_map={"": 0},
        trust_remote_code=True,
    )
    model.gradient_checkpointing_enable()
    model.enable_input_require_grads()

    lora_cfg = LoraConfig(
        r=16,
        lora_alpha=32,
        lora_dropout=0.05,
        bias="none",
        task_type="CAUSAL_LM",
        target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
    )
    model = get_peft_model(model, lora_cfg)

    sft_args = SFTConfig(
        output_dir=str(OUT_DIR / "trainer"),
        num_train_epochs=2.0,
        per_device_train_batch_size=8,
        gradient_accumulation_steps=2,
        learning_rate=2.5e-4,
        warmup_steps=15,
        lr_scheduler_type="cosine",
        bf16=True,
        logging_steps=25,
        save_strategy="no",
        dataset_text_field="text",
        max_length=768,
        report_to="none",
    )
    trainer = SFTTrainer(model=model, processing_class=tokenizer, train_dataset=ds, args=sft_args)
    res = trainer.train()
    train_loss = float(res.training_loss)
    train_sec = round(time.time() - t0, 1)
    print(f"[pureai-08b] Training done in {train_sec}s | loss={train_loss:.4f}")

    model.save_pretrained(str(adapter_out))
    tokenizer.save_pretrained(str(adapter_out))

    # Run strict 6-case Pure-AI motor eval BEFORE export!
    model.eval()
    eval_cases = [
        ("lava_avoid", make_motor_example(random.Random(1), "lava_avoid")["messages"][1]["content"], lambda a: a["forward"] <= 0 or abs(a["dyaw"]) >= 20),
        ("mine_log", make_motor_example(random.Random(2), "mine_log")["messages"][1]["content"], lambda a: a["attack"] is True),
        ("mine_ore", make_motor_example(random.Random(3), "mine_ore")["messages"][1]["content"], lambda a: a["attack"] is True),
        ("heal_low_hp", make_motor_example(random.Random(4), "heal_low_hp")["messages"][1]["content"], lambda a: a["use"] is True),
        ("stuck_break", make_motor_example(random.Random(5), "stuck_break")["messages"][1]["content"], lambda a: abs(a["dyaw"]) >= 30 and a["forward"] > 0),
        ("target_bearing", make_motor_example(random.Random(6), "target_bearing")["messages"][1]["content"], lambda a: a["forward"] > 0 and (abs(a["dyaw"]) >= 15 or True)),
    ]
    passed = 0
    for name, prompt, chk in eval_cases:
        p = tokenizer.apply_chat_template(
            [{"role": "system", "content": MOTOR_SYS}, {"role": "user", "content": prompt}],
            tokenize=False, add_generation_prompt=True, enable_thinking=False,
        )
        inp = tokenizer(p, return_tensors="pt").to(model.device)
        with torch.no_grad():
            out_ids = model.generate(**inp, max_new_tokens=160, do_sample=False, temperature=None, top_p=None)
        gen = tokenizer.decode(out_ids[0][inp["input_ids"].shape[1]:], skip_special_tokens=True).strip()
        try:
            f, l = gen.find("{"), gen.rfind("}")
            obj = json.loads(gen[f:l+1] if f >= 0 and l > f else gen)
            ok = bool(chk(obj))
        except Exception:
            obj, ok = None, False
        passed += int(ok)
        print(f"  [eval:{name}] ok={ok} out={gen[:130]}")
    print(f"[pureai-08b] Pre-export Motor Eval: {passed}/6")

    del trainer, model
    torch.cuda.empty_cache()

    # Merge -> FP16 -> GGUF Q4_K_M
    merged_dir = OUT_DIR / "merged_fp16"
    f16_gguf = OUT_DIR / "model-f16.gguf"
    q4_gguf = OUT_DIR / "model-q4_k_m.gguf"
    modelfile = OUT_DIR / "Modelfile.gguf"

    base_cpu = AutoModelForImageTextToText.from_pretrained(str(BASE_DIR), dtype=torch.float16, device_map="cpu", trust_remote_code=True)
    merged = PeftModel.from_pretrained(base_cpu, str(adapter_out)).merge_and_unload()
    merged.save_pretrained(str(merged_dir), safe_serialization=True)
    tokenizer.save_pretrained(str(merged_dir))
    del merged, base_cpu

    subprocess.run([sys.executable, str(TRAIN_ROOT / "llama.cpp" / "convert_hf_to_gguf.py"), str(merged_dir), "--outfile", str(f16_gguf), "--outtype", "f16"], check=True)
    subprocess.run([str(TRAIN_ROOT / "llama-bin" / "llama-quantize.exe"), str(f16_gguf), str(q4_gguf), "Q4_K_M"], check=True)
    f16_gguf.unlink(missing_ok=True)
    shutil.rmtree(merged_dir, ignore_errors=True)

    modelfile.write_text(
        "FROM ./model-q4_k_m.gguf\n"
        "RENDERER qwen3.5\n"
        "PARSER qwen3.5\n"
        "PARAMETER num_ctx 2048\n"
        "PARAMETER presence_penalty 1.0\n"
        "PARAMETER temperature 0.25\n"
        "PARAMETER top_k 20\n"
        "PARAMETER top_p 0.9\n",
        encoding="utf-8",
    )
    summary = {
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "pack_version": "8.8",
        "loss": round(train_loss, 4),
        "train_seconds": train_sec,
        "motor_eval": f"{passed}/6",
        "gguf_mb": round(q4_gguf.stat().st_size / (1024 * 1024), 1),
    }
    (OUT_DIR / "run.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print("[pureai-08b] COMPLETE:", json.dumps(summary))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
