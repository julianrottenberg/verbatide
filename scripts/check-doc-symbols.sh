#!/usr/bin/env bash
# Every code identifier the developer docs name in backticks must still exist
# in the app's sources, the version the docs name must be the one the build
# produces, and the accessibility flags they list must be the ones the service
# requests. Catches docs that describe functions a refactor renamed or
# removed, a supported version left behind by a release, and a stale list of
# what the accessibility service asks for. Plain bash + grep: the Forgejo runner has no python3.
set -euo pipefail
cd "$(dirname "$0")/.."

DOCS=(docs/architecture.md docs/providers.md docs/security.md docs/build-and-ci.md docs/maintaining.md README.md SECURITY.md PRIVACY.md)
SOURCES=(app/src app/build.gradle.kts .github/workflows/build.yml gradle Makefile scripts)
# Named on purpose although absent: the events the service does NOT subscribe to.
ALLOW=" typeViewTextChanged typeViewSelectionChanged "

missing=0
for doc in "${DOCS[@]}"; do
  # `identifier` or `identifier()` with a lower-to-upper case change or a
  # leading capital, i.e. something shaped like Kotlin code, not a word.
  while IFS= read -r sym; do
    [[ "$ALLOW" == *" $sym "* ]] && continue
    if ! grep -rqw -- "$sym" "${SOURCES[@]}"; then
      echo "::error file=$doc::\`$sym\` is not in the sources (renamed or removed?)"
      missing=$((missing + 1))
    fi
  done < <(grep -oE '`[A-Za-z_][A-Za-z0-9_]*(\(\))?`' "$doc" | tr -d '`()' \
             | grep -E '^[A-Z][a-z]+[A-Z][A-Za-z0-9]*$|^[a-z]+[A-Z][A-Za-z0-9]*$' | sort -u)
done
if [ "$missing" -gt 0 ]; then
  echo "$missing documented identifier(s) no longer exist."
  exit 1
fi
echo "Documented identifiers all exist."

# The version the docs name must be the one the build produces: the supported
# series in SECURITY.md, and the versionName the developer docs describe.
version="$(grep -oE 'versionName = "[^"]+"' app/build.gradle.kts | cut -d'"' -f2)"
series="${version%.*}.x"
stale=0
supported="$(grep -E '^\| [0-9]+\.[0-9]+\.x \| Yes \|$' SECURITY.md | cut -d' ' -f2)"
if [ "$supported" != "$series" ]; then
  echo "::error file=SECURITY.md::the supported series is '${supported:-none}', the build is $version ($series)"
  stale=1
fi
while IFS= read -r line; do
  echo "::error file=${line%%:*}::names ${line#*:}, the build is versionName $version"
  stale=1
done < <(grep -oE 'versionName [0-9]+\.[0-9]+\.[0-9]+' docs/README.md docs/maintaining.md | grep -v "versionName $version\$" || true)
if [ "$stale" -ne 0 ]; then exit 1; fi
echo "Documented version matches the build ($version)."

# Every accessibility flag the docs name must be one the service config
# requests, except on a line that says it is not requested.
xml=app/src/main/res/xml/accessibility_service_config.xml
requested=" $(grep -oE 'accessibilityFlags="[^"]+"' "$xml" | cut -d'"' -f2 | tr '|' ' ') "
while IFS= read -r hit; do
  where="${hit%%:*}"; rest="${hit#*:}"; line="${rest%%:*}"; text="${rest#*:}"
  case "$text" in *" not "* | *"No \`flag"*) continue ;; esac
  for flag in $(grep -oE 'flag[A-Z][A-Za-z]+' <<< "$text"); do
    if [[ "$requested" != *" $flag "* ]]; then
      echo "::error file=$where,line=$line::names $flag, which $xml does not request"
      stale=1
    fi
  done
done < <(grep -nE 'flag[A-Z][A-Za-z]+' SECURITY.md PRIVACY.md README.md docs/*.md || true)
if [ "$stale" -ne 0 ]; then exit 1; fi
echo "Documented accessibility flags match the service config."
