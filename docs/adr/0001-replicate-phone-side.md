# 0001 — Replicate the phone side of the CarbitLink protocol

- **Status:** accepted
- **Date:** 2026-12-03

## Context

The head unit already ships with a CarbitLink/EasyConn receiver. Modifying its firmware is risky (warranty, risk of
bricking it) and hard.

## Decision

Leave the head unit untouched. Implement, in our own Android app, the role that the CarbitLink app plays on the
phone, and use it as a generic video/audio/input channel.

## Consequences

- ➕ No risk to the car's hardware; works with the factory firmware.
- ➕ The same channel can carry a generic mirror, native apps or our own launcher.
- ➖ We depend on the protocol not having cryptographic authentication that is hard to replicate.
- ➖ Head-unit firmware updates could change the protocol.

## Alternatives considered

- Installing Android Auto/CarPlay on the head unit (if it runs Android) — rejected: risky, and an Android Auto
  receiver requires Google certification.
- Hooking the original app to inject content — rejected (see [ADR 0007](0007-native-apps-as-main-path.md): no
  patching of third-party apps).
