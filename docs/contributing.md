
# Contributing — from a fresh checkout

from GitHub + code only (fresh instance)

- `git clone https://git.julianrottenberg.com/julianrottenberg/verbatide.git` — Forgejo is canonical, GitHub is a mirror.
- Edit in `~/projects/verbatide` (or any worktree), keep `applicationId`/`namespace` as `com.julianrottenberg.verbatide` unless the user asks to rename again.
- Any provider change: update `ProviderConfig.kt` `Defaults`, `fromString`, `sttUrl/sttModel/chatUrl/chatModel` resolvers, and `MainActivity.kt` provider rows + `saveCustom` paths.
- Any prompt/cleanup change: `PostProcessor.kt` `DEV_PROMPT`/`SIMPLE_PROMPT` + `withLanguageGuard` + `MainActivity promptPresets()`.
- Any persistence: `SecurePrefs.kt` (keys) or `TranscriptionHistory.kt`/`Dictionary.kt`.
- Workflow: `.github/workflows/build.yml` — the `Rename APK to verbatide` copy steps must precede `Upload APK`/`Create release and upload APK`; the release step globs `verbatide-*.apk`. No `softprops/action-gh-release`, no `python3`/`jq`: the same file has to run on the Forgejo runner.
- To hand off: push to `main` (Forgejo), tag `vX.Y.Z`, then read the run status through the Forgejo API or `fj actions tasks`; if the tag run goes red, read the issue the workflow files on failure.

## After cloning

```bash
git clone https://git.julianrottenberg.com/julianrottenberg/verbatide.git
cd verbatide
# edit ~/projects/verbatide — not /tmp/pwf (ephemeral)
```

- Keep `applicationId`/`namespace` as `com.julianrottenberg.verbatide` unless the user asks to rename.
- Any provider change: `ProviderConfig.kt` + `MainActivity.kt`.
- Any prompt/cleanup change: `PostProcessor.kt` + `MainActivity promptPresets()`.
- Any persistence: `SecurePrefs.kt` / `TranscriptionHistory.kt` / `Dictionary.kt`.
- Workflow: `.github/workflows/build.yml` (rename `verbatide-*.apk` copy precedes upload/release; Forgejo builds and signs the release).

See `AGENTS.md` / `docs/ARCHITECTURE.md` equivalent in this folder.
