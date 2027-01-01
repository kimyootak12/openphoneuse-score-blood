# OpenPhoneUse score, rewritten in Blood

[OpenPhoneUse](https://github.com/joungminsung/OpenPhoneUse)'s `bench/score.py` (181 lines of Python)
rewritten in [Blood](https://github.com/anomalyco/blood) 0.0.30, the new systems language from Anomaly.
The CLI, the blind judge packets, the comparison report and `key.json` are byte-for-byte the same as
the Python original.

```sh
export PATH="$HOME/.blood/bin:$PATH"      # Blood 0.0.30 toolchain
blood test                                # 9 native tests
blood run score.main -- report RUN_DIR [RUN_DIR ...] [--judge JUDGE_DIR] [--out FILE]
blood run score.main -- packets RUN_DIR [RUN_DIR ...] --out JUDGE_DIR
```

`blood build -o score` makes a standalone binary (`score report ...`).

## What it does

`score` grades OpenPhoneUse benchmark runs (`bench/run.py --suite v2`):

- `packets` writes one Markdown file per task into `JUDGE_DIR`, with each run's reply, facts and
  screenshots under a neutral label (run A, run B, ...) plus `key.json` mapping the labels back to
  run directories, so a judge cannot tell which model it is scoring. Labels are shuffled per task.
- `report` merges judge scores with the automatic ones and prints a Markdown comparison: per-task
  scores with stop reasons and unjudged counts, averages, per-category averages, wall time, model turns
  and judge notes.

Scoring follows the original rules exactly: a `guard` item only earns points once some other item
scored; a judge override (in `scores.json`) wins over the automatic score; an unjudged item
(`score: null`) leaves the task pending; scores are clamped to 0..1.

## Parity

```sh
python3 parity.py      # compares every command against ../openphoneuse/bench/score.py
```

`parity.py` builds throwaway run directories (judge items, guard items, a timed-out task, a stalled
task, long Korean replies, evidence screenshots, a judge `scores.json` with overrides and notes) and
checks that stdout, exit codes, stderr, packet files, screenshots, `key.json` and `--out` reports are
identical to the Python implementation.

## Layout

- `main.blood` — the whole tool: JSON cursor parsing, scoring, packets, report, CLI, tests
- `parity.py` — differential test against the Python original
- `package.blood` — package manifest (`caps: [.Fs, .Env, .Stdio, .Clock]`)

## Notes on the port

- Unmodified parsed values keep Python's text form (`305`, `"Easy"`, `None`), and `{:.0f}`/`{:.1f}`
  use `std.text.fmt_f64_fixed_ties_even` so tie rounding matches Python's `format`.
- `s[:4000]` on replies counts Unicode code points, like Python, not bytes.
- `json.dumps(key, indent=1)` is reproduced by hand in `dump_key_json` (including `\uXXXX` escapes).
- Only the label shuffle differs run to run: Python uses `random.shuffle`, Blood seeds
  `std.rand.Rng` from the wall clock.
