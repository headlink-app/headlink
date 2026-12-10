# Security policy

Headlink runs on your phone, talks to your car's head unit and can use Shizuku (shell-level permissions). We take
security issues seriously.

## Reporting a vulnerability

Please **do not open a public issue**. Report it privately through
[GitHub security advisories](https://github.com/headlink-app/headlink/security/advisories/new). Include what is affected,
how to reproduce it and the impact. We aim to answer within 7 days.

## Scope

In scope: the Headlink app, its protocol and transport code, the release APKs and the CI workflows.

Out of scope: vulnerabilities in third-party head units, the CarbitLink/EasyConn apps, Shizuku or Android itself
(report those to their vendors), and attacks that need physical access to an unlocked phone.

## Notes for users

- Install Headlink only from this repository's [Releases](https://github.com/headlink-app/headlink/releases) or build it
  yourself. Every release lists the APK's SHA-256 and is signed with the Headlink key (see below).
- The Wi‑Fi Direct network password is generated on your phone and never leaves it, except to your head unit when
  you type it there.
- Raw logs (Log → Share) can contain app names and notification text. Prefer the cleaned **compatibility report**
  when posting publicly.

## Verifying a release APK

Release APKs are signed with this certificate (`CN=Headlink, O=headlink-app`). Its SHA-256 fingerprint is:

```
aa89d9106fcfc189f75bfe1d8341864dc8b961be5651600f3c4198a1d651ca2b
```

Check a downloaded APK with `apksigner` from the Android SDK build tools:

```bash
apksigner verify --print-certs headlink-0.1.0.apk | grep SHA-256
shasum -a 256 headlink-0.1.0.apk   # compare with the SHA-256 in the release notes
```

If the certificate does not match, do not install the APK and please report it as described above.
