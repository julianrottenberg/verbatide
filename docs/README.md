# Verbatide docs

Repository documentation for Verbatide. Start with the README one level up if you only want to install the app.

- [Overview](overview.md): what the app is, what it is not, where it is going
- [Architecture](architecture.md): Compose shell, accessibility service, pipeline, storage, migration state
- [Providers](providers.md): matrix, chains, failover, per-provider quirks, adding one
- [Security](security.md): assets, threat model, data flows, insertion rules, key storage, network policy
- [Troubleshooting](troubleshooting.md): restricted settings, missing bubble, model not ready, cleanup guard, cloud errors
- [Contributing](contributing.md): build, test, code layout, CI, docs rules
- [Build and CI](build-and-ci.md): runner constraints, signing, supply chain, release process

Elsewhere:

- [../PRIVACY.md](../PRIVACY.md): privacy policy (also as [privacy.html](privacy.html))
- [../SECURITY.md](../SECURITY.md): supported versions and vulnerability reporting
- [../HANDOFF.md](../HANDOFF.md): state of the work, for whoever picks it up next
- [index.html](index.html): the project landing page

All pages are static. `index.html` and `privacy.html` use `style.css` and `main.js`, load no third-party resources, and work without JavaScript (the demo simply does not run).

## A note on accuracy

These docs describe `versionName 0.11.0` as built from this checkout. The UI is mid-migration: several Compose screens are placeholders and the working versions are still the View-based activities behind **Settings › All settings (old screen)**. Where that matters, the page says so instead of describing the intended end state.

The site's colours come from the app palette in `ui/theme/Theme.kt`. Contrast pairs are checked against WCAG AA (4.5:1) in both schemes.
