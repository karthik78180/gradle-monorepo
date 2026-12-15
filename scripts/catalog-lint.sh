#!/usr/bin/env bash
# Catalog lint (ADR-0001 §9.2). Gradle makes every catalog visible to every project, so this script
# enforces the boundaries, and keeps every plugin version in a catalog:
#   1. A build file may only use its own platform version's catalog.
#   2. No plugin version written inline in a build file: declare the plugin in the catalog's [plugins]
#      section and apply it with alias(...), so versions stay central and bots can update them.
set -euo pipefail
cd "$(dirname "$0")/.."
fail=0
forbid() { # <dir> <forbidden accessor>
  if [ -d "$1" ] && grep -RIn --include='*.gradle.kts' "$2\." "$1"; then
    echo "ERROR: $1 must not use catalog '$2'"; fail=1
  fi
}
forbid functions/jvm-v1 jvmV2Libs
forbid functions/jvm-v2 jvmV1Libs
forbid shared/common    jvmV1Libs
forbid shared/common    jvmV2Libs
forbid shared/jvm-v1    jvmV2Libs
forbid shared/jvm-v2    jvmV1Libs

if grep -RInE --include='*.gradle.kts' '\b(id|kotlin)\("[^"]+"\)[[:space:]]+version[[:space:]]' functions shared; then
  echo "ERROR: plugin versions belong in the catalog: add the plugin under [plugins] and use alias(...)"; fail=1
fi
exit $fail
