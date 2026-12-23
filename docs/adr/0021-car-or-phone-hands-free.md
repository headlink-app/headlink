# 0021 — Hands-free through the car or the phone

- **Status:** accepted; tested in the car: the phone's microphone and speaker are used
- **Date:** 2026-12-22

## Context

During calls and with voice assistants Android opens the Bluetooth call channel, and some head units put their own call
screen over Headlink. It only stays away if the car doesn't have the calls.

## Decision

**Hands-free in the car**, a switch on the phone, on by default (`CarCalls`). Turned off, through Shizuku (`ShellCalls`):

1. Calls are taken away from the car, the same as the *Calls* switch of that device in Android's Bluetooth settings.
   Music audio is not touched.
2. During a call, the voice goes to the phone's speaker.

It applies right away, also during a call, and only while Headlink is running with the car connected: when it stops, calls
go back to the car.

## Consequences

- Needs Shizuku.
- With the phone, calls can't be answered from the car's buttons, and the speaker stays on during the call.
- If Shizuku dies suddenly, calls are given back the next time Headlink starts with Shizuku.
