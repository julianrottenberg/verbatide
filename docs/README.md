# Verbatide docs

Repository documentation for Verbatide. Start with the README one level up if you only want to install the app.

- [Overview](overview.md): what the app is, what it is not, where it is going
- [Architecture](architecture.md): Compose screens, accessibility service, pipeline, storage, model downloads
- [Providers](providers.md): matrix, chains, failover, per-provider quirks, adding one
- [Security](security.md): assets, threat model, data flows, insertion rules, key storage, network policy
- [Troubleshooting](troubleshooting.md): restricted settings, missing bubble, model not ready, cleanup guard, cloud errors
- [Contributing](contributing.md): build, test, code layout, CI, docs rules
- [Build and CI](build-and-ci.md): runner constraints, signing, supply chain, release process, instrumented tests on a device
- [Performance](performance.md): measured cold start, model load time and speed, memory and APK size, and how to reproduce them

Elsewhere:

- [../PRIVACY.md](../PRIVACY.md): privacy policy (also as [privacy.html](privacy.html))
- [../SECURITY.md](../SECURITY.md): supported versions and vulnerability reporting
- [maintaining.md](maintaining.md): where things live, building and releasing, and the invariants not to break
- [index.html](index.html): the project landing page

All pages are static. `index.html` and `privacy.html` use `style.css` and `main.js`, load no third-party resources, and work without JavaScript (the demo simply does not run).

## A note on accuracy

These docs describe `versionName 0.13.2` as built from this checkout. Every screen is Compose, settings import is reviewed before it is applied, and model downloads are checksum-verified. Where the docs name a file, that file is the place to check the claim.

The site's colours come from the app palette in `ui/theme/Theme.kt`. Contrast pairs are checked against WCAG AA (4.5:1) in both schemes.
