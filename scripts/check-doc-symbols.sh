#!/usr/bin/env bash
# Every code identifier the developer docs name in backticks must still exist
# in the app's sources. Catches docs that describe functions a refactor
# renamed or removed. Plain bash + grep: the Forgejo runner has no python3.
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
