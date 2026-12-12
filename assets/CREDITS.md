# Moto Flasher 2.0.0 — Credits & License

## This app
Moto Flasher 2.0.0 — built for Kyle — https://github.com/crabcakes97

The app itself is licensed under the **GNU Affero General Public
License v3.0 (AGPL-3.0)** because it bundles the Antumbra binary (see
below). The full license text is `LICENSE.penumbra` (the AGPL-3.0
text, which covers both the bundled binary and this app).

## BROM engine — Penumbra / Antumbra
- Project: Penumbra — https://github.com/shomykohai/penumbra
- Author: Shomy (shomykohai)
- Version bundled: **v2.0.0** (commit `f721520`) with local patches
- Binary: `assets/antumbra` (static aarch64 release build),
  7,286,888 bytes,
  SHA-256 `67927b8f9309239cbbb30055de4c391400dd41feaad980cff7cd825097c7401a`
- License: AGPL-3.0-or-later. Upstream source:
  https://github.com/shomykohai/penumbra (tag v2.0.0).
- Local patches on top of v2.0.0 (patched source kept in the build
  tree at `~/workspace/penumbra-eval/src`; see BUILD_2.0.3.md,
  WRITEOFFSET_FIX.md and BUILD_2.0.28.md):
  - `write-offset` / `read-offset`: no panic when storage detection
    fails; new `--section` flag to skip detection.
  - XML DA downloads use a longer per-ack timeout (UFS programming
    can stall acks well past 10 s).
  - `write-flash <name> <file>`: the partition name goes straight to
    the DA (SP Flash Tool style) instead of requiring the name in
    the host-side pgpt list; the list is only used for the size
    check and slot resolution when the name is present.
- The binary is driven as a child process (`su -c antumbra …`); no
  Penumbra source code is copied into this app's own sources. Per
  AGPL-3.0, the Corresponding Source for the bundled binary is the
  upstream Penumbra repository at the pinned tag above plus the
  local patches listed here, and the app's own source is offered
  under AGPL-3.0.

## Other bundled components
- fastboot / adb binaries + shared libraries: Android platform tools
  (Apache-2.0), staged from the app's toolchain.
- rootusb helper: built in-app from `src/native/rootusb.c`.
- Exo 2 font: SIL Open Font License 1.1
  (https://github.com/google/fonts — ofl/exo2).
- Capstone native libs (Val Protocol analyzer): BSD-licensed
  (https://www.capstone-engine.org/).

## What this app does NOT contain
No "made by AI" branding. No bundled DA / auth files — the user picks
their own. No exploit / crasher path.
