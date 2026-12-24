#!/usr/bin/env python3
"""XPad over a USB cable.

Talks to the XPad app through `adb forward` and creates a gamepad, mouse and keyboard
on this PC with uinput. Nothing to install: Python 3, adb and write access to /dev/uinput.

In the app choose Connection -> Cable, then run:   python3 pc/xpad-cable.py
"""
import argparse
import fcntl
import os
import socket
import struct
import subprocess
import sys
import time

PORT = 27345              # on this PC
SOCKET = "localabstract:xpad"   # in the app
PACKAGE = "dev.david.xpad"

EV_SYN, EV_KEY, EV_REL, EV_ABS = 0, 1, 2, 3
REL_X, REL_Y, REL_WHEEL = 0, 1, 8
ABS_X, ABS_Y, ABS_Z, ABS_RX, ABS_RY, ABS_RZ, HAT_X, HAT_Y = 0, 1, 2, 3, 4, 5, 16, 17
UI_DEV_CREATE, UI_DEV_DESTROY = 0x5501, 0x5502
UI_DEV_SETUP, UI_ABS_SETUP = 0x405C5503, 0x401C5504
UI_SET_EVBIT, UI_SET_KEYBIT, UI_SET_RELBIT, UI_SET_ABSBIT = 0x40045564, 0x40045565, 0x40045566, 0x40045567

# report bit -> event code, laid out like the kernel's driver for a wired Xbox pad
PAD_KEYS = {0: 0x130, 1: 0x131, 3: 0x133, 4: 0x134, 6: 0x136, 7: 0x137,
            10: 0x13A, 11: 0x13B, 12: 0x13C, 13: 0x13D, 14: 0x13E}
MOUSE_KEYS = [0x110, 0x111, 0x112, 0x113, 0x114]
HAT = [(0, -1), (1, -1), (1, 0), (1, 1), (0, 1), (-1, 1), (-1, 0), (-1, -1), (0, 0)]

# HID keyboard usage -> Linux key code
KEYS = dict(zip(range(4, 30), [30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50,
                               49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44]))
KEYS.update(zip(range(30, 40), range(2, 12)))          # 1..9, 0
KEYS.update({40: 28, 41: 1, 42: 14, 43: 15, 44: 57, 45: 12, 46: 13, 47: 26, 48: 27, 49: 43,
             51: 39, 52: 40, 53: 41, 54: 51, 55: 52, 56: 53, 57: 58, 70: 99, 73: 110,
             74: 102, 75: 104, 76: 111, 77: 107, 78: 109, 79: 106, 80: 105, 81: 108, 82: 103})
KEYS.update(zip(range(58, 70), [59, 60, 61, 62, 63, 64, 65, 66, 67, 68, 87, 88]))  # F1..F12
MODIFIERS = [29, 42, 56, 125, 97, 54, 100, 126]        # ctrl shift alt win, left then right


class Device:
    def __init__(self, name, vendor, product, keys=(), rel=(), axes=()):
        self.fd = os.open("/dev/uinput", os.O_WRONLY)
        fcntl.ioctl(self.fd, UI_SET_EVBIT, EV_KEY)
        for code in keys:
            fcntl.ioctl(self.fd, UI_SET_KEYBIT, code)
        if rel:
            fcntl.ioctl(self.fd, UI_SET_EVBIT, EV_REL)
            for code in rel:
                fcntl.ioctl(self.fd, UI_SET_RELBIT, code)
        if axes:
            fcntl.ioctl(self.fd, UI_SET_EVBIT, EV_ABS)
        for code, low, high in axes:
            fcntl.ioctl(self.fd, UI_SET_ABSBIT, code)
            fcntl.ioctl(self.fd, UI_ABS_SETUP, struct.pack("HHiiiiii", code, 0, 0, low, high, 0, 0, 0))
        setup = struct.pack("HHHH80sI", 3, vendor, product, 0x110, name.encode(), 0)  # bus USB
        fcntl.ioctl(self.fd, UI_DEV_SETUP, setup)
        fcntl.ioctl(self.fd, UI_DEV_CREATE)
        self.last = {}

    def emit(self, kind, code, value):
        os.write(self.fd, struct.pack("llHHi", 0, 0, kind, code, value))

    def set(self, kind, code, value):
        """Send a key or axis only when it changed."""
        if self.last.get((kind, code), 0) != value:
            self.last[kind, code] = value
            self.emit(kind, code, value)

    def sync(self):
        self.emit(EV_SYN, 0, 0)

    def close(self):
        fcntl.ioctl(self.fd, UI_DEV_DESTROY)
        os.close(self.fd)


class Pc:
    """The three devices; closing them releases everything that was held."""

    def __init__(self):
        sticks = [(a, -32767, 32767) for a in (ABS_X, ABS_Y, ABS_RX, ABS_RY)]
        others = [(ABS_Z, 0, 255), (ABS_RZ, 0, 255), (HAT_X, -1, 1), (HAT_Y, -1, 1)]
        # the ids of a wired Xbox 360 pad, so Steam and games know the layout at once
        self.pad = Device("XPad (cable)", 0x045E, 0x028E, keys=PAD_KEYS.values(), axes=sticks + others)
        self.mouse = Device("XPad mouse (cable)", 0x1209, 0x0001, keys=MOUSE_KEYS,
                            rel=(REL_X, REL_Y, REL_WHEEL))
        self.keyboard = Device("XPad keyboard (cable)", 0x1209, 0x0002,
                               keys=sorted(set(KEYS.values()) | set(MODIFIERS)))

    def report(self, kind, data):
        if kind == 1 and len(data) == 13:
            buttons, hat, lx, ly, rx, ry, lt, rt = struct.unpack("<HBhhhhBB", data)
            for bit, code in PAD_KEYS.items():
                self.pad.set(EV_KEY, code, buttons >> bit & 1)
            x, y = HAT[min(hat, 8)]
            for code, value in ((HAT_X, x), (HAT_Y, y), (ABS_X, lx), (ABS_Y, ly),
                                (ABS_RX, rx), (ABS_RY, ry), (ABS_Z, lt), (ABS_RZ, rt)):
                self.pad.set(EV_ABS, code, value)
            self.pad.sync()
        elif kind == 2 and len(data) == 6:
            buttons, dx, dy, wheel = struct.unpack("<Bhhb", data)
            for bit, code in enumerate(MOUSE_KEYS):
                self.mouse.set(EV_KEY, code, buttons >> bit & 1)
            for code, value in ((REL_X, dx), (REL_Y, dy), (REL_WHEEL, wheel)):
                if value:
                    self.mouse.emit(EV_REL, code, value)
            self.mouse.sync()
        elif kind == 3 and len(data) == 7:
            held = {code for bit, code in enumerate(MODIFIERS) if data[0] >> bit & 1}
            held |= {KEYS[usage] for usage in data[1:] if usage in KEYS}
            for code in set(KEYS.values()) | set(MODIFIERS):
                self.keyboard.set(EV_KEY, code, int(code in held))
            self.keyboard.sync()

    def close(self):
        for device in (self.pad, self.mouse, self.keyboard):
            device.close()


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=15)


def find_phone(wanted):
    lines = adb("devices").stdout.splitlines()[1:]
    serials = [line.split()[0] for line in lines if line.endswith("\tdevice")]
    for serial in serials:
        if wanted and serial != wanted:
            continue
        if wanted or adb("-s", serial, "shell", "pm", "path", PACKAGE).stdout.startswith("package:"):
            return serial
    return None


def read(sock, count):
    data = b""
    while len(data) < count:
        chunk = sock.recv(count - len(data))
        if not chunk:
            raise ConnectionError("closed")
        data += chunk
    return data


def session(serial):
    """One connection: returns when the app or the cable goes away."""
    if adb("-s", serial, "forward", f"tcp:{PORT}", SOCKET).returncode:
        return
    with socket.create_connection(("127.0.0.1", PORT), timeout=3) as sock:
        if read(sock, 5) != b"XPAD1":
            return
        sock.settimeout(None)
        pc = Pc()
        print("Connected.", flush=True)
        try:
            while True:
                kind, length = read(sock, 2)
                pc.report(kind, read(sock, length))
        finally:
            pc.close()
            print("Disconnected.", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-s", "--serial", help="adb serial, if the phone is not found by itself")
    args = parser.parse_args()
    if not os.access("/dev/uinput", os.W_OK):
        sys.exit("No write access to /dev/uinput. Installing Steam normally grants it; see the README.")
    print("Waiting for XPad (Connection -> Cable in the app). Ctrl+C to stop.", flush=True)
    serial = None
    try:
        while True:
            try:
                serial = find_phone(args.serial)
                if serial:
                    session(serial)
            except (OSError, subprocess.TimeoutExpired):
                pass
            time.sleep(1)
    except KeyboardInterrupt:
        if serial:
            adb("-s", serial, "forward", "--remove", f"tcp:{PORT}")


if __name__ == "__main__":
    main()
