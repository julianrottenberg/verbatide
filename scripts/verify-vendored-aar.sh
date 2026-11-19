#!/usr/bin/env bash
# Provenance for the vendored sherpa-onnx AAR: download the same file from the
# upstream GitHub release and check it against app/libs/SHA256SUMS. CI checks
# the AAR against that hash on every build; this checks the hash against
# upstream, so the pin is not trust-on-first-use. Run weekly in CI.
set -euo pipefail
cd "$(dirname "$0")/.."
aar=$(ls app/libs/sherpa-onnx-*.aar | head -n 1)
name=$(basename "$aar")
version=$(echo "$name" | sed -E 's/sherpa-onnx-([0-9.]+)\.aar/\1/')
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
curl -fsSL --proto '=https' --max-time 600 -o "$tmp/$name" \
  "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$version/$name"
upstream=$(sha256sum "$tmp/$name" | cut -d' ' -f1)
pinned=$(grep " $name\$" app/libs/SHA256SUMS | cut -d' ' -f1)
if [ "$upstream" != "$pinned" ]; then
  echo "::error::$name: upstream release has $upstream, app/libs/SHA256SUMS pins $pinned"
  exit 1
fi
echo "$name matches the upstream v$version release ($upstream)."
