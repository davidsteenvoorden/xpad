# XPad

Turns an Android phone into a controller for a Linux PC: gamepad, mouse and keyboard.
Built to play Bopl Battle through Steam.

- Three presets (Xbox, Trackpad Aim, Mouse & Keys) and your own controllers, with sticks,
  trackpads, D-pads, triggers and any button or key, moved and resized by hand.
- Each controller has its own shell colour.
- Flick a mouse trackpad and the pointer rolls on and slows down; touch the pad to stop it.
  Settings has a slider for how far it rolls.
- Sticks come to your thumb, or turn on Fixed stick centre in Settings to keep them put.
- Three ways to the PC: Bluetooth, Wi-Fi or a USB cable.
- Settings can check for a new release and install it.

## Install

From the [latest release](https://github.com/davidsteenvoorden/xpad/releases/latest):

1. On the phone, download `XPad-v0.8.apk`, open it and allow the install.
2. Open XPad and allow Nearby devices.
3. Connect over Bluetooth, Wi-Fi or a cable (below). For Wi-Fi and the cable you also need `xpad-cable.py` on the PC.

## Build

```bash
JAVA_HOME=/opt/android-studio/jbr ./gradlew assembleRelease
```

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

Android 9 or newer, on a phone whose ROM includes the Bluetooth HID Device profile.
The release build is signed with the local debug key.

## Bluetooth

Nothing to install on the PC.

1. In XPad: Connection, Bluetooth, Make Phone Visible.
2. On the PC, search in Bluetooth settings and pair the phone.

After an update that changes the buttons (mouse, keyboard), remove the phone on the PC,
forget the PC on the phone, and pair again.

Keep XPad open while you play. Android drops the controller when the app leaves the screen.

## Wi-Fi

Phones and PC on the same Wi-Fi; the app finds the PC by itself. Needs Python 3 and write access
to `/dev/uinput`.

1. On the PC: `python3 pc/xpad-cable.py --wifi`. On a new network it asks for your password once, to
   open the firewall.
2. In XPad: Connection, Wi-Fi.
3. On the PC, type `y` to let a new phone in. Each phone is its own controller.

Turn the phone's own hotspot off while you play; it can break the connection.

Input is not encrypted: don't type passwords with it on a network you don't trust.

## USB cable

Needs Python 3, `adb`, USB debugging on the phone and write access to `/dev/uinput`
(Steam's udev rules give you that).

1. In XPad: Connection, Cable.
2. On the PC:

```bash
python3 pc/xpad-cable.py
```

If you only downloaded the script from the release, run `python3 xpad-cable.py`.

The PC sees a wired Xbox 360 pad, a mouse and a keyboard. Stop it with Ctrl+C.

## Tested

Galaxy A71 (crDroid, Android 16) with CachyOS. Gamepad input over Bluetooth was checked
event by event on version 0.1; the cable path was checked on 0.4. Steam Input and Bopl
Battle still need a play test.
