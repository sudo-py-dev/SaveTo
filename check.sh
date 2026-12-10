#!/usr/bin/env bash
# Local check script: runs exactly what CI runs. Use it before every push.
set -euo pipefail
cd "$(dirname "$0")"

echo "== Leftover guard"
# Tracked text files only; binaries and the Gradle wrapper are skipped.
files=$(git ls-files -- ':!*.png' ':!*.jar' ':!gradlew.bat' ':!check.sh' ':!LICENSE')
fail=0
guard() {
    local label=$1 pattern=$2
    if hits=$(printf '%s\n' "$files" | xargs grep -nP -- "$pattern" 2>/dev/null); then
        echo "FAIL: $label"
        echo "$hits"
        fail=1
    fi
}
guard "em dash" '\x{2014}'
guard "TODO or FIXME token" '\b(TODO|FIXME|XXX)\b'
guard "personal home path" '/home/[a-z]|/Users/[A-Za-z]|C:\\\\Users\\\\'
guard "private key" '-----BEGIN [A-Z ]*PRIVATE KEY-----'
[ "$fail" -eq 0 ] || exit 1
echo "ok"

echo "== Tests, lint, debug build"
./gradlew test lintFossDebug assembleFossDebug
