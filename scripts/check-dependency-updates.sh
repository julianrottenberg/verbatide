#!/usr/bin/env bash
# Lists newer stable releases for every version in gradle/libs.versions.toml,
# the Gradle wrapper, and the vendored sherpa-onnx AAR. Prints a Markdown
# list and exits 0; prints nothing when everything is current.
#
# Plain bash + curl + grep + sed + sort: the Forgejo runner has no python3
# or jq. Each version ref is checked against the first library (or plugin)
# that uses it, in Google's Maven repository first, then Maven Central.
#
# Updating is still a reviewed change: bump the version, then regenerate
# gradle/verification-metadata.xml as described in docs/build-and-ci.md.
set -euo pipefail
cd "$(dirname "$0")/.."

TOML=gradle/libs.versions.toml
GOOGLE=https://dl.google.com/dl/android/maven2
CENTRAL=https://repo1.maven.org/maven2
PORTAL=https://plugins.gradle.org/m2

# Pre-releases and other non-final versions are not offered.
UNSTABLE='(alpha|beta|rc|cr|m[0-9]|milestone|preview|dev|eap|snapshot|-[0-9]+-[0-9a-f]{7,})'

metadata_versions() { # group artifact -> one version per line, from the first repo that has it
  local path="${1//.//}/$2/maven-metadata.xml" repo
  for repo in "$GOOGLE" "$CENTRAL" "$PORTAL"; do
    if out=$(curl -fsSL --proto '=https' --max-time 20 "$repo/$path" 2>/dev/null); then
      printf '%s\n' "$out" | grep -o '<version>[^<]*</version>' | sed 's/<[^>]*>//g'
      return 0
    fi
  done
  return 1
}

newest_stable() { # current group artifact -> newest stable version above current, or nothing
  local current=$1 vs best
  vs=$(metadata_versions "$2" "$3") || { echo "?"; return; }
  best=$(printf '%s\n' "$vs" | grep -viE "$UNSTABLE" | sort -V | tail -n 1 || true)
  if [ -n "$best" ] && [ "$best" != "$current" ] \
     && [ "$(printf '%s\n%s\n' "$current" "$best" | sort -V | tail -n 1)" = "$best" ]; then
    echo "$best"
  fi
}

report=""
add() { report+="- $1"$'\n'; }

# [versions]: name = "x.y.z"
while IFS='=' read -r name value; do
  name=$(echo "$name" | tr -d ' ')
  current=$(echo "$value" | tr -d ' "')
  # The first library or plugin that references this version.
  ref=$(grep -E "version\.ref = \"$name\"" "$TOML" | head -n 1 || true)
  [ -n "$ref" ] || continue
  if module=$(echo "$ref" | grep -oE 'module = "[^"]+"' | sed 's/module = "//; s/"$//'); [ -n "$module" ]; then
    group=${module%%:*}; artifact=${module##*:}
  else
    # Plugins resolve through their marker artifact: <id>:<id>.gradle.plugin
    id=$(echo "$ref" | grep -oE 'id = "[^"]+"' | sed 's/id = "//; s/"$//')
    group=$id; artifact="$id.gradle.plugin"
  fi
  latest=$(newest_stable "$current" "$group" "$artifact")
  if [ "$latest" = "?" ]; then
    add "\`$group:$artifact\` $current: could not read its maven-metadata.xml"
  elif [ -n "$latest" ]; then
    add "\`$group:$artifact\` $current → **$latest** (\`$name\` in libs.versions.toml)"
  fi
done < <(sed -n '/^\[versions\]/,/^\[/p' "$TOML" | grep -E '^[A-Za-z0-9_-]+ *= *"')

# Gradle wrapper
wrapper=$(grep -oE 'gradle-[0-9.]+-(bin|all)\.zip' gradle/wrapper/gradle-wrapper.properties | sed -E 's/gradle-([0-9.]+)-.*/\1/' || true)
if gv=$(curl -fsSL --proto '=https' --max-time 20 https://services.gradle.org/versions/current 2>/dev/null); then
  latest=$(printf '%s' "$gv" | grep -oE '"version" *: *"[^"]+"' | head -n 1 | sed -E 's/.*"([^"]+)"$/\1/' || true)
  if [ -n "$latest" ] && [ "$latest" != "$wrapper" ] \
     && [ "$(printf '%s\n%s\n' "$wrapper" "$latest" | sort -V | tail -n 1)" = "$latest" ]; then
    add "Gradle wrapper $wrapper → **$latest** (update distributionUrl and distributionSha256Sum)"
  fi
fi

# Vendored sherpa-onnx AAR (app/libs/sherpa-onnx-<version>.aar)
aar=$(ls app/libs/sherpa-onnx-*.aar 2>/dev/null | sed -E 's/.*sherpa-onnx-([0-9.]+)\.aar/\1/' | head -n 1 || true)
# The repo also publishes non-version tags (model bundles, web apps), so the
# newest version tag among recent releases is the one that counts.
if [ -n "$aar" ] && rel=$(curl -fsSL --proto '=https' --max-time 20 \
      "https://api.github.com/repos/k2-fsa/sherpa-onnx/releases?per_page=50" 2>/dev/null); then
  latest=$(printf '%s' "$rel" | grep -oE '"tag_name" *: *"v?[0-9]+\.[0-9]+\.[0-9]+"' \
           | sed -E 's/.*"v?([0-9.]+)"$/\1/' | sort -V | tail -n 1 || true)
  if [ -n "$latest" ] && [ "$latest" != "$aar" ] \
     && [ "$(printf '%s\n%s\n' "$aar" "$latest" | sort -V | tail -n 1)" = "$latest" ]; then
    add "sherpa-onnx AAR $aar → **$latest** (replace app/libs/sherpa-onnx-*.aar and app/libs/SHA256SUMS)"
  fi
fi

printf '%s' "$report"
