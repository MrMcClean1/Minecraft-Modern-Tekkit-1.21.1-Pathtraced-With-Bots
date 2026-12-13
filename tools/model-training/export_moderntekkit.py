#!/usr/bin/env python3
"""Exports a trained Qwen3.5-4B LoRA adapter into a GTX 1060 6GB-friendly Ollama GGUF model
(Q4_K_M language weights + f16 mmproj vision projector + num_ctx 4096 cap so KV cache never spills
out of 6 GB VRAM into system DDR3 RAM).
"""
import argparse
import os
import shutil
import subprocess
import sys

TRAINING = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", "..", "training"))

# Tuned specifically for GTX 1060 6GB (Q4_K_M ~2.8 GB + mmproj ~0.6 GB + 4096 KV cache ~0.8 GB = ~4.2 GB / 6 GB VRAM)
MODELFILE = """FROM ./model-q4_k_m.gguf
FROM ./mmproj-f16.gguf
RENDERER qwen3.5
PARSER qwen3.5
PARAMETER num_ctx 4096
PARAMETER presence_penalty 1.2
PARAMETER temperature 0.3
PARAMETER top_k 20
PARAMETER top_p 0.9
"""


def merge(base, adapter, out):
    import torch
    from transformers import AutoModelForImageTextToText, AutoProcessor
    from peft import PeftModel
    model = AutoModelForImageTextToText.from_pretrained(base, dtype=torch.bfloat16, device_map="cpu")
    model = PeftModel.from_pretrained(model, adapter).merge_and_unload()
    model.save_pretrained(out, safe_serialization=True)
    AutoProcessor.from_pretrained(base).save_pretrained(out)
    for f in os.listdir(base):
        src = os.path.join(base, f)
        if os.path.isfile(src) and not os.path.exists(os.path.join(out, f)) and not f.endswith((".safetensors", ".index.json")):
            shutil.copy(src, out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--run", required=True)
    ap.add_argument("--name", default="moderntekkit-qwen:4b")
    ap.add_argument("--base", default=os.path.join(TRAINING, "base", "Qwen3.5-4B"))
    ap.add_argument("--keep", action="store_true")
    a = ap.parse_args()

    run = os.path.abspath(a.run)
    lcpp = os.path.join(TRAINING, "llama.cpp")
    env = dict(os.environ, PYTHONPATH=os.path.join(lcpp, "gguf-py"), PYTHONIOENCODING="utf-8")
    merged = os.path.join(run, "merged")
    f16, q4, mm = (os.path.join(run, n) for n in ("model-f16.gguf", "model-q4_k_m.gguf", "mmproj-f16.gguf"))

    if not os.path.isfile(q4):
        if not os.path.isfile(os.path.join(merged, "config.json")):
            merge(a.base, os.path.join(run, "adapter"), merged)
        conv = os.path.join(lcpp, "convert_hf_to_gguf.py")
        subprocess.run([sys.executable, conv, merged, "--outtype", "f16", "--outfile", f16], check=True, env=env)
        subprocess.run([sys.executable, conv, merged, "--mmproj", "--outtype", "f16", "--outfile", mm], check=True, env=env)
        subprocess.run([os.path.join(TRAINING, "llama-bin", "llama-quantize.exe"), f16, q4, "Q4_K_M"], check=True)
        if not a.keep:
            os.remove(f16)
            shutil.rmtree(merged, ignore_errors=True)

    mf = os.path.join(run, "Modelfile.gguf")
    with open(mf, "w", encoding="utf-8") as f:
        f.write(MODELFILE)
    subprocess.run(["ollama", "create", a.name, "-f", mf], check=True, cwd=run)
    total_gb = (os.path.getsize(q4) + os.path.getsize(mm)) / 1e9
    print(f"Created Ollama model {a.name} ({total_gb:.2f} GB on disk, num_ctx=4096 for GTX 1060 6GB)")


if __name__ == "__main__":
    main()
