#!/usr/bin/env bash
# Build the benchmark APK for one commit in a separate worktree, so A/B builds never pick up
# work in progress. Usage: tools/bench/build_apk.sh <rev> <name>  ->  ~/strix-bench-apks/<name>.apk
set -euo pipefail
rev=${1:?rev}; name=${2:?name}
repo=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
rev=$(git -C "$repo" rev-parse --verify "$rev^{commit}")  # resolve here, not in the worktree
wt=${STRIX_BENCH_WORKTREE:-$HOME/strix-bench-wt}
out=${STRIX_BENCH_APKS:-$HOME/strix-bench-apks}
mkdir -p "$out"
if [ ! -d "$wt" ]; then git -C "$repo" worktree add --detach "$wt" "$rev"; fi
git -C "$wt" checkout -q --detach --force "$rev"
git -C "$wt" clean -qfd
cp "$repo/local.properties" "$wt/local.properties"
# Older commits predate STRIX_BUILD_ROOT; patch the build root in the worktree only.
if ! grep -q STRIX_BUILD_ROOT "$wt/build.gradle.kts"; then
  python3 - "$wt/build.gradle.kts" <<'PY'
import sys, pathlib
p = pathlib.Path(sys.argv[1]); s = p.read_text()
old = 'val strixBuildRoot = file("${System.getProperty("user.home")}/.strix-build/${rootProject.name}")'
assert old in s
p.write_text(s.replace(old, 'val strixBuildRoot = file(providers.environmentVariable("STRIX_BUILD_ROOT").orNull ?: "${System.getProperty("user.home")}/.strix-build/${rootProject.name}")'))
PY
fi
export STRIX_BUILD_ROOT=$HOME/.strix-build/bench-wt
(cd "$wt" && ./gradlew --max-workers=4 -q :app:assembleBenchmark)
cp "$STRIX_BUILD_ROOT/app/outputs/apk/benchmark/app-benchmark.apk" "$out/$name.apk"
echo "$out/$name.apk ($(git -C "$wt" rev-parse --short HEAD))"
