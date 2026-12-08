#!/usr/bin/env python3
"""Receipt line-item extraction eval over OpenRouter.

Usage: OPENROUTER_API_KEY=... python3 -I scripts/receipt-eval/eval.py --runs 2 model/a model/b ...
Each <receipts>/<name>.jpg is scored against <name>.json (hand-made ground truth); by default the
server's test fixtures. Raw responses and the cached model list go to scripts/receipt-eval/out/.
A run is "perfect" when every line's name and amount match in order and the total is right.
"""
import argparse, base64, concurrent.futures as cf, difflib, json, os, re, sys, time, urllib.request, urllib.error
from pathlib import Path

HERE = Path(__file__).resolve().parent
RECEIPTS = HERE.parent.parent / "server/crates/tasky-server/tests/fixtures/receipts"
OUT = HERE / "out"
API = "https://openrouter.ai/api/v1/chat/completions"

SCHEMA = {
    "type": "object",
    "additionalProperties": False,
    "required": ["merchant", "date", "currency", "total", "lines"],
    "properties": {
        "merchant": {"type": ["string", "null"]},
        "date": {"type": ["string", "null"], "description": "YYYY-MM-DD, null if not legible"},
        "currency": {"type": "string", "description": "ISO 4217, e.g. EUR"},
        "total": {"type": "number", "description": "The final amount paid, as printed"},
        "lines": {
            "type": "array",
            "items": {
                "type": "object",
                "additionalProperties": False,
                "required": ["name", "amount"],
                "properties": {
                    "name": {"type": "string", "description": "Item text exactly as printed"},
                    "amount": {"type": "number", "description": "Line total as printed; negative for returns/discounts"},
                },
            },
        },
    },
}

PROMPT = """Extract the line items from this shopping receipt.

Rules:
- One entry per priced line, in receipt order. Copy the item text exactly as printed.
- `amount` is the line total in the right-hand price column (not the unit price). Use a dot as the decimal separator.
- Lines like "3 Stk x 0,95" or "Handeingabe E-Bon 0,364 kg" are details of the neighbouring item, not items of their own.
- Include deposit lines (e.g. PFAND) and negative lines (e.g. LEERGUT, discounts) as their own entries; negative amounts stay negative.
- Do not include the total, payment, tax or change lines as items.
- `total` is the final sum (e.g. SUMME).

Reply with JSON only, matching this schema:
""" + json.dumps(SCHEMA)


def load_models_meta():
    OUT.mkdir(exist_ok=True)
    p = OUT / "models.json"
    if not p.exists():
        with urllib.request.urlopen("https://openrouter.ai/api/v1/models", timeout=30) as r:
            p.write_bytes(r.read())
    return {m["id"]: m for m in json.loads(p.read_text())["data"]}


def call(model, image_b64, meta):
    supported = meta.get(model, {}).get("supported_parameters", [])
    body = {
        "model": model,
        "messages": [{"role": "user", "content": [
            {"type": "image_url", "image_url": {"url": f"data:image/jpeg;base64,{image_b64}"}},
            {"type": "text", "text": PROMPT},
        ]}],
        "max_tokens": 16000,
        "usage": {"include": True},
    }
    if "structured_outputs" in supported:
        body["response_format"] = {"type": "json_schema", "json_schema": {"name": "receipt", "strict": True, "schema": SCHEMA}}
        body["provider"] = {"require_parameters": True}
    elif "response_format" in supported:
        body["response_format"] = {"type": "json_object"}
    req = urllib.request.Request(API, data=json.dumps(body).encode(), headers={
        "Authorization": f"Bearer {os.environ['OPENROUTER_API_KEY']}",
        "Content-Type": "application/json",
        "X-Title": "Tasky receipt eval",  # shown in the OpenRouter activity log
    })
    t0 = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=300) as r:
            resp = json.loads(r.read())
    except urllib.error.HTTPError as e:
        return {"error": f"HTTP {e.code}: {e.read()[:300].decode(errors='replace')}", "seconds": time.monotonic() - t0}
    except Exception as e:  # timeouts, connection resets
        return {"error": repr(e), "seconds": time.monotonic() - t0}
    out = {"seconds": time.monotonic() - t0, "raw": resp}
    if "error" in resp:
        out["error"] = json.dumps(resp["error"])[:300]
        return out
    content = resp["choices"][0]["message"].get("content") or ""
    out["provider"] = resp.get("provider")
    out["cost"] = (resp.get("usage") or {}).get("cost")
    out["tokens"] = resp.get("usage")
    m = re.search(r"\{.*\}", content, re.S)  # tolerate ```json fences on non-strict models
    try:
        out["parsed"] = json.loads(m.group(0) if m else content)
    except Exception:
        out["error"] = "invalid JSON: " + content[:200]
    return out


def norm(s):
    return re.sub(r"[^a-z0-9]", "", s.lower())


def cents(x):
    return round(float(x) * 100)


def score(parsed, truth):
    want = [(norm(n), a) for n, a in truth["lines"]]
    got = []
    for l in parsed.get("lines") or []:
        try:
            got.append((norm(str(l["name"])), cents(l["amount"])))
        except Exception:
            got.append(("", None))
    used, exact = set(), 0
    for wn, wa in want:  # greedy, in order: same amount and a similar name
        best, best_r = None, 0.6
        for i, (gn, ga) in enumerate(got):
            if i in used or ga != wa:
                continue
            r = difflib.SequenceMatcher(None, wn, gn).ratio()
            if r >= best_r:
                best, best_r = i, r
        if best is not None:
            used.add(best)
            exact += 1
    amounts_got = sorted(a for _, a in got if a is not None)
    total = cents(parsed["total"]) if isinstance(parsed.get("total"), (int, float)) else None
    line_sum = sum(amounts_got)
    return {
        "lines_ok": exact,
        "lines_want": len(want),
        "lines_got": len(got),
        "extra": len(got) - len(used),
        "total_ok": total == truth["total_minor"],
        "sum_ok": line_sum == truth["total_minor"],
        "sum_diff": (line_sum - truth["total_minor"]) / 100,
        "perfect": exact == len(want) and len(got) == len(want) and total == truth["total_minor"],
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("models", nargs="+")
    ap.add_argument("--runs", type=int, default=2)
    ap.add_argument("--parallel", type=int, default=6)
    ap.add_argument("--receipts", type=Path, default=RECEIPTS)
    args = ap.parse_args()
    meta = load_models_meta()
    receipts = sorted(args.receipts.glob("*.jpg"))
    jobs = [(m, r, i) for m in args.models for r in receipts for i in range(args.runs)]
    images = {r: base64.b64encode(r.read_bytes()).decode() for r in receipts}
    (OUT / "results").mkdir(parents=True, exist_ok=True)
    results = []

    def run(job):
        model, receipt, i = job
        res = call(model, images[receipt], meta)
        res.update(model=model, receipt=receipt.stem, run=i)
        if "parsed" in res and "error" not in res:
            res["score"] = score(res["parsed"], json.loads(receipt.with_suffix(".json").read_text()))
        fname = f"{model.replace('/', '__')}__{receipt.stem}__{i}.json"
        (OUT / "results" / fname).write_text(json.dumps(res, indent=1, ensure_ascii=False))
        return res

    with cf.ThreadPoolExecutor(args.parallel) as ex:
        for res in ex.map(run, jobs):
            results.append(res)
            s = res.get("score")
            tag = f"{s['lines_ok']}/{s['lines_want']} lines, extra {s['extra']}, total {'ok' if s['total_ok'] else 'WRONG'}, sum diff {s['sum_diff']:+.2f}" if s else f"ERROR {res.get('error', '')[:160]}"
            cost = f"${res['cost']:.5f}" if isinstance(res.get("cost"), (int, float)) else "-"
            print(f"{res['model']:45s} run {res['run']}  {res['seconds']:6.1f}s  {cost:>10s}  {tag}", flush=True)


if __name__ == "__main__":
    main()
