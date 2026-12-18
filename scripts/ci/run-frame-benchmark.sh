#!/usr/bin/env bash
# Runs NuvioFrameMetricsBenchmark (frame timing of the five journeys, with the baseline profile and
# without any compilation) on a connected device or emulator and writes a summary table.
#
# Usage: scripts/ci/run-frame-benchmark.sh [addon-manifest-url] [degraded-allowed]
# Build the APKs first, without the emulator running:
#   ./gradlew :app:assembleFullBenchmarkRelease :baselineprofile:assembleBenchmarkRelease
set -euo pipefail

cd "$(dirname "$0")/../.."

addon_link="$(scripts/ci/addon-install-link.sh "${1:-}")"
degraded_allowed="${2:-player}"
results_dir="baselineprofile/build/device-output/frame-benchmark"
rm -rf "${results_dir}"

status=0
scripts/ci/run-device-instrumentation.sh benchmarkRelease \
  com.nuvio.tv.baselineprofile.NuvioFrameMetricsBenchmark "${results_dir}" \
  "androidx.benchmark.enabledRules=Macrobenchmark" \
  "androidx.benchmark.suppressErrors=EMULATOR,LOW-BATTERY" \
  "degradedAllowed=${degraded_allowed}" \
  "addonManifestUrl=${addon_link}" || status=$?

summary="$(python3 - "${results_dir}" <<'PY'
import glob, json, os, sys

files = glob.glob(os.path.join(sys.argv[1], "**", "*benchmarkData.json"), recursive=True)
rows = []
for path in files:
    with open(path) as f:
        data = json.load(f)
    for bench in data.get("benchmarks", []):
        sampled = bench.get("sampledMetrics", {})
        metrics = bench.get("metrics", {})
        cpu = sampled.get("frameDurationCpuMs", {})
        overrun = sampled.get("frameOverrunMs", {})
        runs = [v for run in overrun.get("runs", []) for v in run]
        jank = f"{100 * sum(1 for v in runs if v > 0) / len(runs):.1f}%" if runs else "n/a"
        frames = metrics.get("frameCount", {}).get("median")
        def ms(d, k):
            v = d.get(k)
            return f"{v:.1f}" if isinstance(v, (int, float)) else "n/a"
        rows.append((bench.get("name", "?"), frames, ms(cpu, "P50"), ms(cpu, "P90"), ms(cpu, "P99"),
                     ms(overrun, "P50"), ms(overrun, "P90"), ms(overrun, "P99"), jank))

if not rows:
    print("No benchmark results were written.")
    sys.exit(0)
rows.sort()
print("| Benchmark | Frames (median) | CPU ms P50 | P90 | P99 | Overrun ms P50 | P90 | P99 | Janky frames |")
print("|---|---|---|---|---|---|---|---|---|")
for r in rows:
    print("| " + " | ".join("n/a" if v is None else str(v) for v in r) + " |")
print()
print("Overrun = how far past its deadline a frame finished (negative is on time). "
      "Janky frames = share of frames with overrun > 0. Lower is better everywhere.")
PY
)"

echo "${summary}"
{
  echo "### Frame benchmark (Android TV emulator)"
  echo
  echo "- full flavor, benchmarkRelease build; degraded journeys allowed: ${degraded_allowed}"
  echo
  echo "${summary}"
} >> "${GITHUB_STEP_SUMMARY:-/dev/null}"

exit "${status}"
