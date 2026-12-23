#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

if xcodebuild -version >/dev/null 2>&1; then
  swift test
else
  CLT_FRAMEWORKS="/Library/Developer/CommandLineTools/Library/Developer/Frameworks"
  CLT_LIB="/Library/Developer/CommandLineTools/Library/Developer/usr/lib"
  swift test \
    --enable-swift-testing \
    --disable-xctest \
    -Xswiftc -F -Xswiftc "$CLT_FRAMEWORKS" \
    -Xlinker -F -Xlinker "$CLT_FRAMEWORKS" \
    -Xlinker -rpath -Xlinker "$CLT_FRAMEWORKS" \
    -Xlinker -rpath -Xlinker "$CLT_LIB"
fi
