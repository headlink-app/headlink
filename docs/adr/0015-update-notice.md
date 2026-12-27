# 0015 — New version notice from the website

- **Status:** accepted
- **Date:** 2026-12-22

## Context

Headlink is installed from an APK on GitHub, so users don't find out about new versions.

## Decision

1. **The website publishes `https://headlink-app.dev/version.json`** (`version`, `apk`, `page`). It is not committed:
   `pages.yml` writes it on every deploy from the latest release, and `release.yml` starts that deploy.
2. **The phone app reads it when opened**, at most once a day, without sending the installed version or phone model.
3. **The notice shows only on the phone**, as a card: Download, What's new and Skip this version. It can be turned off.
4. **Download opens the APK in the browser**, never in the GitHub app, whose download may not finish. Android requires the same signature to install it over the current one.
   Only links to this repository's releases are accepted.
5. Development builds (`-dev`) don't show it: they have a different signature.

## Consequences

- GitHub Pages sees the IP address of whoever asks; the privacy policy says so.
- Versions up to 0.5.0 have no notice and need one manual update.

## Alternatives considered

- **Downloading and installing from the app:** needs `REQUEST_INSTALL_PACKAGES`, which can make Play Protect stricter.
- **GitHub API:** rate limited by IP address, and ties the app to its format.
