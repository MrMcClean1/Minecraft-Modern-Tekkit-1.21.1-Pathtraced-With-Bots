#!/usr/bin/env python3
"""
RTX-PC QLoRA Fine-Tuner & GGUF Exporter for `atm10-qwen:4b` (ATM10 v8.8 default).
Chains from `atm10-qwen4b-v2/adapter` on Qwen3.5-4B (4-bit NF4 + BF16 on RTX 5070 Ti),
evaluates on held-out ATM10 v8.8 test cases, merges to FP16, converts to GGUF Q4_K_M,
and writes Modelfile.gguf ready for Ollama registration on Gaming-PC & RTX PC.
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
from peft import LoraConfig, PeftModel, get_peft_model, prepare_model_for_kbit_training
from transformers import AutoModelForImageTextToText, AutoTokenizer, BitsAndBytesConfig
from trl import SFTConfig, SFTTrainer


TRAIN_ROOT = pathlib.Path(r"G:\Archives\MinecraftBetaRaytracing\training")
BASE_DIR = TRAIN_ROOT / "base" / "Qwen3.5-4B"
SEED_ADAPTER = TRAIN_ROOT / "runs" / "atm10-qwen4b-v2" / "adapter"
TRAIN_JSONL = TRAIN_ROOT / "data" / "atm10-train-v2.jsonl"
TEST_JSONL = TRAIN_ROOT / "data" / "atm10-test-v2.jsonl"
OUT_DIR = TRAIN_ROOT / "runs" / "atm10-qwen4b-v8.8"


def load_jsonl(p: pathlib.Path) -> list[dict]:
    rows = []
    for ln in p.read_text(encoding="utf-8", errors="ignore").splitlines():
        ln = ln.strip()
        if ln:
            rows.append(json.loads(ln))
    return rows


def main() -> int:
    t0 = time.time()
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    adapter_out = OUT_DIR / "adapter"

    print(f"[atm10-4b-8.8] GPU: {torch.cuda.get_device_name(0)} | VRAM: {torch.cuda.get_device_properties(0).total_memory / 1e9:.1f} GB")
    print(f"[atm10-4b-8.8] Base: {BASE_DIR}")
    print(f"[atm10-4b-8.8] Data: {TRAIN_JSONL}")

    tokenizer = AutoTokenizer.from_pretrained(str(BASE_DIR), trust_remote_code=True)
    if tokenizer.pad_token is None:
        tokenizer.pad_token = tokenizer.eos_token

    train_rows = load_jsonl(TRAIN_JSONL)
    test_rows = load_jsonl(TEST_JSONL)
    print(f"[atm10-4b-8.8] Loaded {len(train_rows)} train rows, {len(test_rows)} test rows")

    sft_texts = [
        {"text": tokenizer.apply_chat_template(r["messages"], tokenize=False, enable_thinking=False)}
        for r in train_rows
    ]
    ds = Dataset.from_list(sft_texts)

    bnb = BitsAndBytesConfig(
        load_in_4bit=True,
        bnb_4bit_quant_type="nf4",
        bnb_4bit_use_double_quant=True,
        bnb_4bit_compute_dtype=torch.bfloat16,
    )
    model = AutoModelForImageTextToText.from_pretrained(
        str(BASE_DIR),
        quantization_config=bnb,
        device_map={"": 0},
        dtype=torch.bfloat16,
        trust_remote_code=True,
    )
    model = prepare_model_for_kbit_training(model, use_gradient_checkpointing=True)

    if SEED_ADAPTER.is_dir():
        print(f"[atm10-4b-8.8] Chaining from previous adapter: {SEED_ADAPTER}")
        model = PeftModel.from_pretrained(model, str(SEED_ADAPTER), is_trainable=True)
    else:
        lora_cfg = LoraConfig(
            r=16,
            lora_alpha=16,
            lora_dropout=0.05,
            bias="none",
            task_type="CAUSAL_LM",
            target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
        )
        model = get_peft_model(model, lora_cfg)

    sft_args = SFTConfig(
        output_dir=str(OUT_DIR / "trainer"),
        num_train_epochs=1.0,
        per_device_train_batch_size=4,
        gradient_accumulation_steps=4,
        learning_rate=1.2e-4,
        warmup_ratio=0.05,
        lr_scheduler_type="cosine",
        bf16=True,
        logging_steps=25,
        save_strategy="no",
        dataset_text_field="text",
        max_length=768,
        report_to="none",
    )
    trainer = SFTTrainer(model=model, processing_class=tokenizer, train_dataset=ds, args=sft_args)
    train_res = trainer.train()
    train_loss = float(train_res.training_loss)
    train_sec = round(time.time() - t0, 1)
    print(f"[atm10-4b-8.8] Training finished in {train_sec}s | loss={train_loss:.4f}")

    model.save_pretrained(str(adapter_out))
    tokenizer.save_pretrained(str(adapter_out))

    # Quick held-out ATM10 8.8 eval (24 stratified test prompts)
    model.eval()
    rng = random.Random(88)
    eval_sample = rng.sample(test_rows, min(24, len(test_rows)))
    json_ok = 0
    json_tot = 0
    kw_ok = 0
    kw_tot = 0
    for r in eval_sample:
        msgs = r["messages"][:2]
        prompt = tokenizer.apply_chat_template(msgs, tokenize=False, add_generation_prompt=True, enable_thinking=False)
        inp = tokenizer(prompt, return_tensors="pt").to(model.device)
        with torch.no_grad():
            out_ids = model.generate(**inp, max_new_tokens=140, do_sample=False, temperature=None, top_p=None)
        gen = tokenizer.decode(out_ids[0][inp["input_ids"].shape[1]:], skip_special_tokens=True).strip()
        if r.get("kind") == "planner":
            json_tot += 1
            try:
                f, l = gen.find("{"), gen.rfind("}")
                obj = json.loads(gen[f:l+1] if f >= 0 and l > f else gen)
                if "tool" in obj and "target" in obj:
                    json_ok += 1
            except Exception:
                pass
        else:
            kws = r.get("keywords") or []
            if kws:
                kw_tot += 1
                low = gen.lower()
                if any(k.lower() in low for k in kws):
                    kw_ok += 1

    print(f"[atm10-4b-8.8] Held-out Eval: planner_json={json_ok}/{json_tot}, knowledge_kw={kw_ok}/{kw_tot}")

    del trainer, model
    torch.cuda.empty_cache()

    # Merge LoRA -> FP16 -> GGUF -> Q4_K_M
    merged_dir = OUT_DIR / "merged_fp16"
    f16_gguf = OUT_DIR / "model-f16.gguf"
    q4_gguf = OUT_DIR / "model-q4_k_m.gguf"
    modelfile = OUT_DIR / "Modelfile.gguf"

    print(f"[atm10-4b-8.8] Merging LoRA adapter into CPU FP16 ({merged_dir}) ...")
    base_cpu = AutoModelForImageTextToText.from_pretrained(str(BASE_DIR), dtype=torch.float16, device_map="cpu", trust_remote_code=True)
    merged = PeftModel.from_pretrained(base_cpu, str(adapter_out)).merge_and_unload()
    merged.save_pretrained(str(merged_dir), safe_serialization=True)
    tokenizer.save_pretrained(str(merged_dir))
    del merged, base_cpu

    convert_py = TRAIN_ROOT / "llama.cpp" / "convert_hf_to_gguf.py"
    quant_exe = TRAIN_ROOT / "llama-bin" / "llama-quantize.exe"
    print("[atm10-4b-8.8] Converting merged HF -> F16 GGUF ...")
    subprocess.run([sys.executable, str(convert_py), str(merged_dir), "--outfile", str(f16_gguf), "--outtype", "f16"], check=True)
    print("[atm10-4b-8.8] Quantizing F16 -> Q4_K_M ...")
    subprocess.run([str(quant_exe), str(f16_gguf), str(q4_gguf), "Q4_K_M"], check=True)
    f16_gguf.unlink(missing_ok=True)
    shutil.rmtree(merged_dir, ignore_errors=True)

    modelfile.write_text(
        "FROM ./model-q4_k_m.gguf\n"
        "RENDERER qwen3.5\n"
        "PARSER qwen3.5\n"
        "PARAMETER num_ctx 4096\n"
        "PARAMETER presence_penalty 1.2\n"
        "PARAMETER temperature 0.3\n"
        "PARAMETER top_k 20\n"
        "PARAMETER top_p 0.9\n",
        encoding="utf-8",
    )

    summary = {
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "pack_version": "8.8",
        "base": str(BASE_DIR),
        "examples": len(train_rows),
        "epochs": 1.0,
        "lr": 1.2e-4,
        "loss": round(train_loss, 4),
        "train_seconds": train_sec,
        "eval_planner_json": f"{json_ok}/{json_tot}",
        "eval_knowledge_kw": f"{kw_ok}/{kw_tot}",
        "gguf": str(q4_gguf),
        "gguf_mb": round(q4_gguf.stat().st_size / (1024 * 1024), 1),
    }
    (OUT_DIR / "run.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    print("[atm10-4b-8.8] COMPLETE:", json.dumps(summary))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
