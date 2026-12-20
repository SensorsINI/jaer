#!/usr/bin/env bash
# Run Ant with a JDK 25+ even when the parent process has an older desktop Java.
set -eu

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# shellcheck source=ensure-jdk25.sh
. "$ROOT/scripts/ensure-jdk25.sh"
jaer_ensure_jdk25

if command -v ant >/dev/null 2>&1; then
    exec ant "$@"
fi

echo "ant not found in PATH." >&2
echo "Install Apache Ant, add it to PATH, or set NETBEANS_HOME." >&2
exit 1
