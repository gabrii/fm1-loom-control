# LOOM-8 Performance, Parity & Hardware QA Harness

Fork-maintained verification suite (`verify_opt.py`, `verify_hw.py`, `workflow_bench.{c,sh}`) kept under `tools/perf/` on `loom-control` so it can validate both `loom-control` and **clean upstream PR branches** (without adding harness files to upstream PRs).

## Testing a Clean Upstream Optimization Branch

```sh
# 1. Create a clean worktree branched from upstream/main (zero harness files inside)
git worktree add ../fm1-opt -b opt-my-change upstream/main
git -C ../fm1-opt submodule update --init --recursive

# 2. Capture baseline against ../fm1-opt from your loom-control checkout
python3 tools/perf/verify_opt.py save /tmp/base.json --repo ../fm1-opt

# 3. Implement your optimization in ../fm1-opt

# 4. Compare host bit/byte/pixel parity, stack depth & firmware footprint
python3 tools/perf/verify_opt.py compare /tmp/base.json --repo ../fm1-opt

# 5. Optional: real-FM-1 24 MHz profiling & USB audio glitch scan
python3 tools/perf/verify_hw.py pack --repo ../fm1-opt
python3 tools/perf/verify_hw.py save /tmp/hw_base.json --repo ../fm1-opt --pkg BASE_DEV.fwsc
python3 tools/perf/verify_hw.py compare /tmp/hw_base.json --repo ../fm1-opt --pkg CAND_DEV.fwsc
```

Omitting `--repo` (or setting `LOOM_REPO=/path/to/checkout`) targets the checkout containing `tools/perf/` (`loom-control`).
