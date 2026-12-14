#!/usr/bin/env bash
# Fails if a module references another JVM line's catalog. Gradle makes every catalog
# visible to every project, so this lint enforces the per-line boundary (ADR-0001 §9.2).
set -euo pipefail
cd "$(dirname "$0")/.."
fail=0
check() { # <dir> <forbidden accessor>
  if [ -d "$1" ] && grep -RIn --include='*.gradle.kts' "$2\." "$1"; then
    echo "ERROR: $1 must not use catalog '$2'"; fail=1
  fi
}
check functions/jvm-v1 jvmV2Libs
check functions/jvm-v2 jvmV1Libs
check shared jvmV1Libs
check shared jvmV2Libs
exit $fail
