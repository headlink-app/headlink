# Contributing to Headlink

Thanks for helping! Headlink is young, so there is room for every kind of contribution.

## Ways to help

- **Test your head unit** and send a [head unit report](https://github.com/headlink-app/headlink/issues/new?template=head_unit_report.yml)
  (see [Help support more head units](README.md#help-support-more-head-units)).
- **Translate**: review or improve the app UI translations (`res/values-*`) and the READMEs.
- **Protocol findings**: document them in [`docs/protocol`](docs/protocol/README.md).
- **Code**: pick an issue labeled `good first issue` or `help wanted`, or open one to discuss your idea first.

## Development setup

```bash
git clone https://github.com/headlink-app/headlink.git
cd headlink/app
./gradlew test                         # must pass before every PR
./gradlew :app:installDebug            # phone connected with USB debugging
./gradlew :tools:fake-car:installDist  # simulated head unit, see app/README.md
```

You don't need a car: `fake-car` plays the head unit's side (handshake, video pull, touches, keys) against the app on
your phone through `adb forward`. Android Studio works too (open the `app/` folder).

## Rules

1. **No third-party code or binaries.** Never commit CarbitLink/EasyConn APKs, decompiled sources, `.so` files or
   raw captures. Cite only minimal facts (constants, field names, class names as evidence).
2. **Evidence first.** Every protocol fact in `docs/protocol` states its source and certainty:
   ✅ confirmed (seen in a capture or on a real car) · 🔎 inferred (static analysis only) · ❓ hypothesis.
3. **No personal data** in code, docs, tests or fixtures: MAC addresses, head-unit IDs, phone serials, names,
   locations, notification text. Sanitize logs before sharing.
4. **Driver safety.** Nothing may require touching the phone while driving; everything is controlled from the head
   unit.
5. **UI icons**: Material Symbols Rounded (filled) as vector drawables in `app/app/src/main/res/drawable/ic_*.xml`.
   No emojis in the UI.
6. **Architecture decisions** go in a new ADR under [`docs/adr`](docs/adr/README.md).
7. Identifiers in English. Code comments may be in English or Spanish; new docs in English.
8. **Every new UI string in every supported language** (English, Spanish, Russian, Arabic, Simplified Chinese):
   add it to `res/values*/strings_<group>.xml` with the same key in all five folders and read it with
   `context.tr(R.string.x)`. A PR with a string missing in any language is not ready. See rule 9 in
   [AGENTS.md](AGENTS.md).

## Pull requests

- Keep them focused; one topic per PR.
- Describe how you tested it (unit tests, fake-car, real head unit and which one).
- By contributing you agree that your contribution is licensed under the [Apache License 2.0](LICENSE).
