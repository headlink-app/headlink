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
  yourself.
- The Wi‑Fi Direct network password is generated on your phone and never leaves it, except to your head unit when
  you type it there.
- Raw logs (Log → Share) can contain app names and notification text. Prefer the cleaned **compatibility report**
  when posting publicly.
