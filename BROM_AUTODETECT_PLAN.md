# BROM auto-detection — plan (Kyle, 2026-11-27 ~18:30 CST)

**Status: PLAN ONLY. Kyle said "dont implement yet." Build only when he says go.**

## The problem

Today: to catch a dead MTK phone in preloader mode, Kyle taps Connect over and
over until one tap lands inside the preloader's brief USB window. Annoying and
timing-dependent.

## How the preloader window works

- A powered-off MTK phone plugged into USB enumerates briefly as the preloader
  (USB 0e8d:2000) for ~2-3 seconds, then boots or drops off.
- Antumbra must start its handshake inside that window. Once the DA loads, the
  device re-enumerates and Antumbra handles the rest internally.
- A dead-battery phone runs the preloader off USB power — same brief window.

## Design: "Wait for preloader" mode

1. User sets up the BROM operation as today (DA file, auth, operation:
   blankflash / read / write / pgpt...), then taps **Start** once.
2. App enters WAITING state: a background thread polls the USB bus every
   ~200-300 ms (root shell over sysfs: /sys/bus/usb/devices/*/idVendor +
   idProduct) looking for 0e8d:2000 (preloader). Status LED pulses, log shows
   "Waiting for preloader... plug the phone in".
3. The instant the preloader appears, the app launches Antumbra with the
   pre-staged DA/auth/operation — no human reaction time in the loop.
4. Antumbra does handshake → DA → the operation. App logs verbatim as today.
5. Cancel button stops the watcher. Wake lock held while waiting (existing
   acquireWake/releaseWake).
6. Log each sighting ("Preloader seen, connecting...") and each miss/retry if
   Antumbra exits before handshake (watcher can re-arm automatically for the
   next enumeration — the phone re-enumerates every few seconds while plugged
   in dead, so a missed catch retries itself).

## Pieces to build (when ordered)

- `UsbWatcher` (Kotlin): root-shell sysfs poll loop, callback on 0e8d:2000
  sighting. Fallback: also watch for the DA-mode re-enumeration if Antumbra
  needs a second start (verify against Antumbra behavior on-device).
- BROM tab UI: Start/Stop waiting button + status line; operation + DA/auth
  pickers stay as they are.
- State machine: IDLE → WAITING → CAUGHT (antumbra running) → DONE/FAILED
  (FAILED re-arms to WAITING if the phone is still plugged in, until cancel).
- No gates: any DA accepted, no battery check, no greyed buttons (standing
  rules). The watcher never blocks; it only fires Antumbra sooner.

## Related (already discussed 2026-11-24, separate)

- Reboot-and-catch for alive phones: app reboots the target (adb/fastboot) and
  the same watcher catches the preloader on the way up. Same watcher, second
  trigger. Kyle parked the build-or-not question then; still parked.

## On-device proof needed (when built)

- Dead Nevada/Kansas plugged in after Start → caught first try, DA loads.
- Missed catch (Antumbra started late) → watcher re-arms and catches the next
  enumeration without another tap.
- Cancel during WAITING stops cleanly.
