#!/usr/bin/env python3
"""XPad over a USB cable or Wi-Fi.

Talks to the XPad app through `adb forward` and creates a gamepad, mouse and keyboard
on this PC with uinput. Nothing to install: Python 3, adb and write access to /dev/uinput.

In the app choose Connection -> Cable, then run:   python3 pc/xpad-cable.py
For Wi-Fi choose Connection -> Wi-Fi, then run:    python3 pc/xpad-cable.py --wifi
Wi-Fi needs no adb: keep the phones on the same Wi-Fi as this PC and they find it by themselves.
You are asked once before a new phone is let in. Each phone is its own controller.
"""
import argparse
import fcntl
import hashlib
import hmac
import ipaddress
import os
import secrets
import select
import socket
import struct
import subprocess
import sys
import time

PORT = 27345              # on this PC
SOCKET = "localabstract:xpad"   # in the app
PACKAGE = "dev.david.xpad"
WIFI_PORT = 27346
PHONES_FILE = os.path.expanduser("~/.config/xpad/phones")     # phones you have let in
FIREWALL_FILE = os.path.expanduser("~/.config/xpad/networks")  # networks the firewall is open to
MAX_PHONES = 8
# a pad, mouse and keyboard with nothing held
NEUTRAL = {1: struct.pack("<HBhhhhBB", 0, 8, 0, 0, 0, 0, 0, 0), 2: bytes(6), 3: bytes(7)}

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


class Player:
    def __init__(self, number, pc):
        self.number, self.pc = number, pc
        self.nonce = self.session = self.address = None
        self.seq, self.heard, self.released = 0, 0.0, True

    def release(self):
        """Never leave a stick or key held."""
        if not self.released:
            for kind, data in NEUTRAL.items():
                self.pc.report(kind, data)
        self.released = True


class Wifi:
    """The PC end of the app's WifiLink: signed UDP packets in, one set of devices per phone."""

    def __init__(self, secret, send, devices=Pc, allow=lambda phone, name, ip: True):
        self.key = hashlib.sha256(secret.encode()).digest()
        self.send, self.devices, self.allow = send, devices, allow
        self.players = {}  # phone's IP address -> Player

    def sign(self, body):
        return body + hmac.digest(self.key, body, "sha256")[:8]

    def receive(self, data, address, now):
        body = data[:-8]
        if len(data) < 12 or not hmac.compare_digest(self.sign(body), data):
            return
        player = self.players.get(address[0])
        if body[:4] == b"XPH1" and len(body) >= 20:
            nonce, phone = body[4:12], body[12:20].hex()
            name = "".join(c for c in body[20:].decode("utf-8", "replace") if c.isprintable()) or "A phone"
            if not self.allow(phone, name, address[0]):
                return
            if not player:
                if len(self.players) >= MAX_PHONES:
                    return
                taken = {p.number for p in self.players.values()}
                number = next(n for n in range(1, MAX_PHONES + 1) if n not in taken)
                player = self.players[address[0]] = Player(number, self.devices())
                print(f"Phone {number} connected: {name}", flush=True)
            if nonce != player.nonce:
                player.release()
                player.nonce, player.session, player.seq = nonce, secrets.token_bytes(8), 0
            player.address, player.heard = address, now
            self.send(self.sign(b"XPW1" + player.nonce + player.session), address)
        elif body[:4] == b"XPI1" and len(body) >= 17 and player and body[4:12] == player.session:
            seq, kind = struct.unpack_from("<IB", body, 12)
            if seq <= player.seq:  # late, or the second copy
                return
            player.seq, player.heard, player.address, player.released = seq, now, address, False
            if kind == 0:
                self.send(self.sign(b"XPA1" + player.session + struct.pack("<I", seq)), address)
            else:
                player.pc.report(kind, body[17:])

    def tick(self, now):
        for ip, player in list(self.players.items()):
            if now - player.heard > 0.5:
                player.release()  # the network stalled
            if now - player.heard > 15:
                player.pc.close()
                del self.players[ip]
                print(f"Phone {player.number} disconnected.", flush=True)

    def close(self):
        for player in self.players.values():
            player.pc.close()
        self.players = {}


class Approvals:
    """A phone gets a keyboard and mouse on this PC, so you say yes to each new one, once."""

    def __init__(self):
        try:
            with open(PHONES_FILE) as file:
                self.known = {line.split()[0] for line in file if line.strip()}
        except FileNotFoundError:
            self.known = set()
        self.refused, self.asking = set(), None

    def allow(self, phone, name, ip):
        if phone in self.known:
            return True
        if not self.asking and phone not in self.refused:
            self.asking = (phone, name)
            print(f"\nLet {name} ({ip}) control this PC? Type y or n, then Enter: ", end="", flush=True)
        return False

    def answer(self):
        """Picks up what was typed, without ever waiting for it."""
        if not self.asking or not select.select([sys.stdin], [], [], 0)[0]:
            return
        phone, name = self.asking
        self.asking = None
        if sys.stdin.readline().strip().lower().startswith("y"):
            self.known.add(phone)
            os.makedirs(os.path.dirname(PHONES_FILE), exist_ok=True)
            with open(PHONES_FILE, "a") as file:
                file.write(f"{phone} {name}\n")
        else:
            self.refused.add(phone)


def local_network():
    """The network this PC is on, such as 192.168.1.0/24."""
    def ip(*args):
        return subprocess.run(["ip", "-4", "-o", *args], capture_output=True, text=True).stdout.split()

    route = ip("route", "show", "default")
    if "dev" not in route:
        return None
    address = ip("addr", "show", "dev", route[route.index("dev") + 1], "scope", "global")
    return str(ipaddress.ip_interface(address[address.index("inet") + 1]).network) if "inet" in address else None


def open_firewall():
    """Once per network, with one password prompt: let phones on it reach this PC."""
    network = local_network()
    if not network or subprocess.run(["systemctl", "is-active", "--quiet", "ufw"]).returncode:
        return
    try:
        with open(FIREWALL_FILE) as file:
            if network in file.read().split():
                return
    except FileNotFoundError:
        pass
    print("Your password is needed once for this network, to let phones through the firewall.", flush=True)
    rule = ["ufw", "allow", "from", network, "to", "any", "port", str(WIFI_PORT), "proto", "udp"]
    if subprocess.run(["pkexec", *rule]).returncode:
        print("The firewall was not opened, so phones may not get through.", flush=True)
        return
    os.makedirs(os.path.dirname(FIREWALL_FILE), exist_ok=True)
    with open(FIREWALL_FILE, "a") as file:
        file.write(network + "\n")


def serve_wifi():
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        try:
            sock.bind(("0.0.0.0", WIFI_PORT))
        except OSError:
            sys.exit("XPad Wi-Fi is already running.")
        sock.settimeout(0.1)
        open_firewall()

        def send(packet, address):
            try:
                sock.sendto(packet, address)
            except OSError:
                pass

        approvals = Approvals()
        wifi = Wifi("XPad Wi-Fi", send, allow=approvals.allow)
        print("Ready. On your phone: XPad -> Connection -> Wi-Fi, on the same Wi-Fi as this PC.")
        print("Close this window or press Ctrl+C to stop.", flush=True)
        try:
            while True:
                try:
                    data, address = sock.recvfrom(128)
                    wifi.receive(data, address, time.monotonic())
                except socket.timeout:
                    pass
                approvals.answer()
                wifi.tick(time.monotonic())
        except KeyboardInterrupt:
            pass
        finally:
            wifi.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-s", "--serial", help="adb serial, if the phone is not found by itself")
    parser.add_argument("--wifi", action="store_true", help="wait for phones on the same Wi-Fi instead of using USB")
    args = parser.parse_args()
    if not os.access("/dev/uinput", os.W_OK):
        sys.exit("No write access to /dev/uinput. Installing Steam normally grants it; see the README.")
    if args.wifi:
        return serve_wifi()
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
