#!/usr/bin/env bash
# Runs BaselineProfileGenerator.generate (cold start plus the five journeys) on a connected device
# or emulator and merges the recorded rules into app/src/main/generated/baselineProfiles/.
#
# Usage: scripts/ci/generate-baseline-profile.sh [addon-manifest-url]
# Build the APKs first, without the emulator running:
#   ./gradlew :app:assembleFullNonMinifiedRelease :baselineprofile:assembleNonMinifiedRelease
set -euo pipefail

cd "$(dirname "$0")/../.."

addon_link="$(scripts/ci/addon-install-link.sh "${1:-}")"
output_dir="baselineprofile/build/device-output/baseline-profile"
profile_dir="app/src/main/generated/baselineProfiles"
rm -rf "${output_dir}"

status=0
scripts/ci/run-device-instrumentation.sh nonMinifiedRelease \
  "com.nuvio.tv.baselineprofile.BaselineProfileGenerator#generate" "${output_dir}" \
  "androidx.benchmark.enabledRules=BaselineProfile" \
  "androidx.benchmark.suppressErrors=EMULATOR,LOW-BATTERY" \
  "addonManifestUrl=${addon_link}" || status=$?

# The library also writes timestamped copies of every profile; skip those.
recorded() {
  find "${output_dir}" -name "*-$1-prof.txt" -size +0 2>/dev/null \
    | grep -vE -- '-prof-[0-9]{4}-[0-9]{2}-[0-9]{2}-' | sort
}
mapfile -t baseline_files < <(recorded baseline)
mapfile -t startup_files < <(recorded startup)
if (( ${#baseline_files[@]} + ${#startup_files[@]} == 0 )); then
  echo "No baseline profile was recorded (instrumentation exit status ${status})." >&2
  exit 1
fi
if (( status != 0 )); then
  echo "::warning::The generator did not pass; merging the profiles it recorded."
fi

# `awk 1` ends every file with a newline, so the last rule of one file is never glued onto the
# first rule of the next. Only lines in ART's human-readable profile format are kept.
valid_rules() {
  awk 1 "$@" | grep -v '^[[:space:]]*$' \
    | grep -E '^[HSP]*\[*L[^;[:space:]]+;(->[^([:space:]]+\([^)[:space:]]*\)[^[:space:]]+)?$|\*' \
    | LC_ALL=C sort -u
}

merge_into() {
  local target="$1"; shift
  local before=0 merged
  [[ -f "${target}" ]] && before="$(wc -l < "${target}")"
  merged="$(mktemp)"
  if [[ -f "${target}" ]]; then valid_rules "$@" "${target}" > "${merged}"; else valid_rules "$@" > "${merged}"; fi
  mv "${merged}" "${target}"
  echo "${before} -> $(wc -l < "${target}")"
}

mkdir -p "${profile_dir}"
# Startup rules also belong to the baseline profile, as the baselineprofile plugin does it.
baseline_change="$(merge_into "${profile_dir}/baseline-prof.txt" "${baseline_files[@]}" "${startup_files[@]}")"
startup_change="none recorded"
if (( ${#startup_files[@]} > 0 )); then
  startup_change="$(merge_into "${profile_dir}/startup-prof.txt" "${startup_files[@]}")"
fi

echo "baseline-prof.txt: ${baseline_change} rules"
echo "startup-prof.txt: ${startup_change} rules"
{
  echo "### Baseline profile"
  echo
  echo "- baseline-prof.txt: ${baseline_change} rules"
  echo "- startup-prof.txt: ${startup_change} rules"
  echo "- generator exit status: ${status}"
} >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
