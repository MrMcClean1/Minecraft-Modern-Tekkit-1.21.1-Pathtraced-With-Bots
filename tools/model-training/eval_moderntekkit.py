#!/usr/bin/env python3
"""Held-out evaluation comparing base qwen3.5:4b vs fine-tuned moderntekkit-qwen:4b across
structured JSON-Schema planning, Machine Doctor diagnostics, Modern Tekkit Q&A, and chat.
"""
import argparse
import json
import re
import statistics
import time
import urllib.request

THINK_RE = re.compile(r"<think>.*?</think>", re.DOTALL)


def ask_ollama(url: str, model: str, messages: list) -> tuple[str, float]:
    body = json.dumps({
        "model": model,
        "messages": messages,
        "stream": False,
        "think": False,
        "options": {"temperature": 0.1, "num_predict": 140, "num_ctx": 4096},
    }).encode("utf-8")
    req = urllib.request.Request(
        f"{url.rstrip('/')}/api/chat",
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    t0 = time.perf_counter()
    with urllib.request.urlopen(req, timeout=60) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    ms = (time.perf_counter() - t0) * 1000.0
    content = data.get("message", {}).get("content", "")
    content = THINK_RE.sub("", content).strip()
    return content, ms


def score_row(row: dict, reply: str) -> tuple[bool, bool]:
    kind = row.get("kind", "chat")
    if kind == "planner":
        try:
            s = reply
            a, b = s.find("{"), s.rfind("}")
            if a >= 0 and b > a:
                s = s[a : b + 1]
            obj = json.loads(s)
            valid_json = all(k in obj for k in ("tool", "target", "count", "reasoning", "say"))
            exact = valid_json and obj.get("tool") == row["expected_tool"]
            return valid_json, exact
        except Exception:
            return False, False
    else:
        low = reply.lower()
        no_ai = ("as an ai" not in low) and ("language model" not in low)
        kws = row.get("keywords", [])
        hit = any(k.lower() in low for k in kws) if kws else bool(reply.strip())
        return no_ai, (no_ai and hit)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="http://127.0.0.1:11434")
    ap.add_argument("--models", required=True, help="Comma-separated Ollama model names")
    ap.add_argument("--data", required=True)
    ap.add_argument("--limit", type=int, default=120)
    args = ap.parse_args()

    rows = [json.loads(l) for l in open(args.data, encoding="utf-8")][: args.limit]
    for model in [m.strip() for m in args.models.split(",") if m.strip()]:
        # Warmup
        ask_ollama(args.url, model, [{"role": "user", "content": "hi"}])
        by_kind = {}
        times = []
        valid_tot = 0
        pass_tot = 0
        for r in rows:
            reply, ms = ask_ollama(args.url, model, r["messages"][:2])
            times.append(ms)
            valid, ok = score_row(r, reply)
            k = r.get("kind", "chat")
            st = by_kind.setdefault(k, [0, 0, 0])
            st[0] += 1
            st[1] += int(valid)
            st[2] += int(ok)
            valid_tot += int(valid)
            pass_tot += int(ok)
        med = statistics.median(times) if times else 0.0
        print(f"\n=== Model: {model} (n={len(rows)}, median={med:.0f} ms) ===")
        print(f"  OVERALL : pass={pass_tot}/{len(rows)} ({100.0*pass_tot/len(rows):.1f}%), format/rules={valid_tot}/{len(rows)}")
        for k, (tot, v, ok) in sorted(by_kind.items()):
            print(f"  {k:10s}: pass={ok}/{tot} ({100.0*ok/tot:.1f}%), valid={v}/{tot}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
