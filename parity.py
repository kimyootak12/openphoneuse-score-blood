#!/usr/bin/env python3
"""Compare the Blood port of `bench/score.py` against OpenPhoneUse's original.

    python3 parity.py [--score-py ../openphoneuse/bench/score.py] [--score-bin PATH]

The script builds throwaway run directories, runs both implementations on them, and
diffs stdout, exit status, packets, screenshots and key.json byte for byte.
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def png(path):
    # Not a real PNG: score.py only copies screenshot files.
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + path.name.encode())


def build_fixture(root):
    long_reply = ("가나다 " * 900) + "끝"  # more than 4000 code points, multi-byte
    run_a = root / "run_a"
    write(run_a / "run.json", json.dumps({"model": "deepseek-rsi"}))
    write(run_a / "results.json", json.dumps({"results": [
        {"id": "alarm", "prompt": "Set an alarm for 6:40", "category": "settings", "difficulty": 1,
         "wall_s": 305, "model_turns": 1, "stopped": "",
         "rubric": [
             {"id": "ok", "kind": "reply", "points": 1, "score": 0},
             {"id": "names-time", "kind": "judge", "points": 2, "score": None,
              "rule": "the reply names 6:40"},
         ],
         "facts": {"clock": "06:40 AM", "dnd": "on"},
         "reply": long_reply,
         "evidence": ["alarm-shot.png", "missing.png"]},
        {"id": "shop", "prompt": "Compare AirPods prices", "category": "web", "difficulty": "Easy",
         "wall_s": 42.5, "model_turns": 3, "timed_out": True,
         "rubric": [
             {"id": "table", "kind": "reply", "points": 2, "score": 0.5},
             {"id": "no-send", "kind": "trace", "points": 1, "score": 1, "guard": True},
             {"id": "tile", "kind": "judge", "points": 1, "score": None,
              "rule": "the answer shows a price table"},
         ],
         "reply": "cheapest: $99\nsee the screenshot"},
        {"id": "norubric", "prompt": "just chat", "category": "chat", "difficulty": 2,
         "wall_s": 1.25, "model_turns": 1},
    ]}, ensure_ascii=False))
    png(run_a / "alarm.png")
    png(run_a / "alarm-shot.png")
    png(run_a / "shop.png")

    run_b = root / "run_b"
    write(run_b / "results.json", json.dumps({"results": [
        {"id": "alarm", "prompt": "Set an alarm for 6:40", "category": "settings", "difficulty": 1,
         "wall_s": 91, "model_turns": 2, "stopped": "stalled",
         "rubric": [
             {"id": "ok", "kind": "reply", "points": 1, "score": 1},
             {"id": "names-time", "kind": "judge", "points": 2, "score": None,
              "rule": "the reply names 6:40"},
         ],
         "reply": ""},
        {"id": "shop", "prompt": "Compare AirPods prices", "category": "web", "difficulty": "Easy",
         "wall_s": 17.75, "model_turns": 2,
         "rubric": [
             {"id": "table", "kind": "reply", "points": 2, "score": 0},
             {"id": "no-send", "kind": "trace", "points": 1, "score": 0, "guard": True},
             {"id": "tile", "kind": "judge", "points": 1, "score": None,
              "rule": "the answer shows a price table"},
         ],
         "reply": "AirPods are about $249"},
    ]}, ensure_ascii=False))
    png(run_b / "alarm.png")

    judge = root / "judge"
    write(judge / "key.json", json.dumps({
        "alarm": {"A": str(run_b), "B": str(run_a)},
        "shop": {"A": str(run_a), "B": str(run_b)},
    }, indent=1))
    write(judge / "scores.json", json.dumps({
        "alarm": {
            "A": {"names-time": 1.0, "_note": "said 6:40 exactly"},
            "B": {"names-time": 0.5},
        },
        "shop": {
            "A": {"tile": 0.75},
            "B": {"table": 1.0, "tile": 0.0, "_note": "table was missing, only a sentence"},
        },
    }, ensure_ascii=False))
    return run_a, run_b, judge


def run(cmd, cwd=None):
    p = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True)
    return p.returncode, p.stdout, p.stderr


def snapshot(directory):
    files = {}
    here = str(directory).encode()
    for path in sorted(Path(directory).rglob("*")):
        if path.is_file():
            files[str(path.relative_to(directory))] = path.read_bytes().replace(here, b"{out}")
    return files


def diff_bytes(label, a, b):
    if a == b:
        return True
    print(f"FAIL {label}: outputs differ")
    al, bl = a.splitlines(), b.splitlines()
    for i in range(max(len(al), len(bl))):
        x = al[i] if i < len(al) else b"<missing>"
        y = bl[i] if i < len(bl) else b"<missing>"
        if x != y:
            print(f"  line {i + 1}:\n    python: {x!r}\n    blood : {y!r}")
            break
    return False


def main():
    here = Path(__file__).resolve().parent
    ap = argparse.ArgumentParser()
    ap.add_argument("--score-py", default=str(here.parent / "openphoneuse" / "bench" / "score.py"))
    blood = shutil.which("blood") or str(Path.home() / ".blood" / "bin" / "blood")
    ap.add_argument("--score-bin", default=os.environ.get("SCORE_BIN", f"{blood} run score.main --"))
    args = ap.parse_args()
    score_py = [sys.executable, args.score_py]
    score_bin = args.score_bin.split()
    ok = True

    with tempfile.TemporaryDirectory(prefix="score-parity-") as tmp:
        root = Path(tmp)
        run_a, run_b, judge = build_fixture(root)

        cases = [
            ("report", "report two runs", ["report", str(run_a), str(run_b)]),
            ("judge", "report with judge", ["report", str(run_a), str(run_b), "--judge", str(judge)]),
            ("pack1", "packets one run", ["packets", str(run_a), "--out", "{out}"]),
            ("pack2", "packets two runs", ["packets", str(run_a), str(run_b), "--out", "{out}"]),
            ("noout", "packets missing --out", ["packets", str(run_a)]),
        ]
        for slug, name, base in cases:
            outs = []
            for impl, cmd in (("python", score_py), ("blood", score_bin)):
                out_dir = str(root / f"out-{slug}-{impl}")
                argv = [a.replace("{out}", out_dir) for a in base]
                rc, out, err = run(cmd + argv, cwd=str(here))
                out = out.replace(out_dir, "{out}")
                outs.append((rc, out, err))
            (rc_p, out_p, err_p), (rc_b, out_b, err_b) = outs
            print(f"case: {name}")
            if rc_p != rc_b:
                print(f"  FAIL exit code: python={rc_p} blood={rc_b} (blood stderr: {err_b.strip()})")
                ok = False
            ok &= diff_bytes(f"{name}: stdout", out_p.encode(), out_b.encode())
            if slug == "noout":
                ok &= diff_bytes(f"{name}: stderr", err_p.encode(), err_b.encode())

        # Packet files and screenshots are deterministic for a single run.
        snap_p = snapshot(root / "out-pack1-python")
        snap_b = snapshot(root / "out-pack1-blood")
        print("case: packets files")
        if snap_p.keys() != snap_b.keys():
            print(f"  FAIL file sets differ: python={sorted(snap_p)} blood={sorted(snap_b)}")
            ok = False
        for key in sorted(snap_p.keys() & snap_b.keys()):
            ok &= diff_bytes(f"packet file {key}", snap_p[key], snap_b[key])

        # report --out writes the same file it prints.
        for impl, cmd in (("python", score_py), ("blood", score_bin)):
            rc, out, err = run(cmd + ["report", str(run_a), str(run_b), "--judge", str(judge),
                                      "--out", str(root / f"report-{impl}.md")], cwd=str(here))
            assert rc == 0, err
        print("case: report --out file")
        ok &= diff_bytes("report --out", (root / "report-python.md").read_bytes(),
                         (root / "report-blood.md").read_bytes())

        # Two-run packets are shuffled per task, so check the key maps labels to the
        # same two directories and every task got a packet.
        print("case: packets two runs shuffle sanity")
        key = json.loads((root / "out-pack2-blood" / "key.json").read_text(encoding="utf-8"))
        dirs = {str(run_a), str(run_b)}
        for tid in ("alarm", "shop", "norubric"):
            labels = key.get(tid, {})
            if sorted(labels) != ["A", "B"] or set(labels.values()) != dirs:
                print(f"  FAIL key for {tid}: {labels}")
                ok = False

    print("PASS: Blood port matches bench/score.py" if ok else "FAILED")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
