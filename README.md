> **CRONCHROLA™ — Unauthorized Department of Device Resurrection.** Motorola fears the CRONCH. If it boots, we flash it. If it doesn't boot, we make it boot. Powered by Cool Ranch™ technology. Built by the community-minded. Powered by CRONCH. Against the tyranny of expensive repair software.

# Moto Flasher

Flash MediaTek Motorolas from your phone. No PC. No "just install these 47 drivers and pray." Your rooted Android is the PC now.

Moto Flasher runs on a rooted Android phone and talks to a target Moto over a USB OTG cable. It does BROM flashing (via Penumbra/Antumbra), fastboot, ADB, and it has the Val Protocol LK patcher built in — the whole unlock flow, in-app, no Termux gymnastics required.

**Current version: 2.0.30.** In development — some features are partial.

## What you need

- A rooted Android phone to run this on (aarch64, USB OTG capable). It was built and tested on a Galaxy S26 FE, but anything rooted with OTG should work.
- A USB OTG cable/adapter.
- A MediaTek Motorola to flash. (If you flash the wrong phone's firmware to it, that's between you and the phone. It will not forgive you.)
- For BROM work: a DA file and auth file for your target. The app takes any DA you hand it — no checks, no lectures. That's on purpose. Pick the right one anyway.

## The tabs

- **HOME** — status at a glance: version, root, whether fastboot/adb/antumbra are ready, the connected device (live watcher), and quick links into the main sections.
- **FLASH** — fastboot flashing. Flash one partition, erase, or flash-all from a firmware folder or flashfile.xml with a slot picker (Active / A / B — pick B and it actually flashes B) and an optional back-up-before-flashing step. Quick-flash buttons for the common partitions, TWRP flash/boot, vbmeta verity disabler, and a read-only boot image inspector.
- **BROM** — preloader/BROM mode via Antumbra. Pick DA + auth, tap Connect, plug the target in — it catches the preloader when it appears, and the connection state shows live in the Connection card. Detect, Check GPT, read the partition table off the phone (or load a GPT file from a stock ROM), read/write/erase selected partitions, read/write by raw offset or sector, blankflash from a scatter package, reset target. BROM reads land in `Download/MotoFlasher/pulls-brom/`.
- **VAL** — bootloader unlock and the Val Protocol LK patcher. Bootloader status, get unlock data, unlock with key, relock, custom AVB key. The Val flow: pull the LK off the phone, analyze, patch with a preset (unlock-serial, FRP skip/compare, modem unlock — 23 presets), re-sign, flash it back to lk / lk_a / lk_b, generate the unlock key. Patched images are verified in-app (CERT1/CERT2 signatures and hashes) before flashing, and there's a standalone Verify image button for any signed .img. Puller reads partitions off a temp-rooted target. Outputs land in `Download/MotoFlasher/val/`, `pulls/`, and `lk/`.
- **ADB** — run adb against a booted phone or TWRP. Raw adb/shell commands, devices, reboot presets (system / bootloader / recovery / sideload / EDL), Diagnose ADB, logcat streaming with filter, screenshot and screen recording, install APK, sideload ZIP, push/pull files, device info, app list with uninstall/clear, wireless ADB, remote keys and send-text.
- **EXTRAS** — every fastboot/oem command pulled out of the actual LK command tables, plus quick actions and a reboot menu. Experimental commands. Some of them do things. Some of them do *things*. You were warned.
- **MORE** — raw fastboot with LK presets, the log (filter, live follow, copy/clear/save, show/hide), 8 themes, settings (animations, verbose log, log text size, follow at launch, keep screen on), and credits.

## Val unlock, the short version

1. Patch the LK with the `unlock-serial` preset and your secret.
2. Flash the patched LK (both slots on A/B devices).
3. Generate the key from your secret + the phone's serial number.
4. `fastboot oem unlock <key>` — type it by hand if paste acts up.

**Heads up:** units on the September security patch can't be unlocked with Val — Motorola patched it. The app will tell you, but now you know too.

## Building from source

You need a JDK (21), the Android SDK build-tools (34), and Kotlin (kotlinc 2.4.20). Then:

```
./build_motoflasher.sh
```

No Gradle — the script drives aapt2 + kotlinc + d8 directly. It signs with `motoflasher.keystore` if present, or generates one. If it generates a fresh one, your build has a different signing cert than the released APKs — Android will make you uninstall before installing yours over an official build. That's not a bug, that's just how signing works.

## Warnings, the honest kind

- Flashing the wrong thing to the wrong partition can brick the target phone. BROM can usually bring it back. "Usually" is doing a lot of work in that sentence.
- The in-app verifier checks CERT1/CERT2 signatures and hashes before you flash a patched LK, and the log shows the full output. Read it. A green check on the wrong file is still the wrong file.
- Erase means erase. There is no undo. There is no "are you sure" that saves you from yourself — well, there is a confirm dialog, but you know how that goes.
- The app is in development. Some features are partial. The log tells you exactly what ran — trust the log, not the button label.

## Credits

Made with love by [crabcakes97](https://github.com/crabcakes97).

- BROM engine: [Penumbra/Antumbra](https://github.com/shomykohai/penumbra) by Shomy — AGPL-3.0.
- LK container handling: [liblk](https://github.com/R0rt1z2/liblk) by Roger Ortiz.
- Val Protocol by Maikyxd — the LK patcher this app's Val tab is ported from.
- Capstone disassembly engine, and the usual Android tools (adb/fastboot) from the Android Open Source Project.

Long live the CRONCH.
