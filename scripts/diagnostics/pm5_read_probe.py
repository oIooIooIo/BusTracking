"""Read-only Windows HID probe for the CYB/TCC reader supplied as NFC-PM5.

Requires hidapi in --tool-libs. Sends only 0x0069 (HF card info) and
0x0072 with mode/frequency selector 0/0 (EM ID scan, verified with 125 kHz). No card writes,
key recovery, firmware changes, or database/network access.
"""

import argparse
import json
import sys
import time


def frame(command, payload=b""):
    checksum = 0
    for value in payload:
        checksum ^= value
    return (b"\x55" + command.to_bytes(2, "big") + len(payload).to_bytes(2, "big")
            + payload + bytes((checksum ^ 0xFF, checksum)))


def replies(device, command, payload=b""):
    outgoing = frame(command, payload)
    # Windows HID reports include report ID zero and a full 64-byte data report.
    if device.write(b"\0" + outgoing.ljust(64, b"\0")) <= 0:
        raise RuntimeError("HID command was not written")
    pending = b""
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        pending += bytes(device.read(64, 500))
        while pending:
            header = pending.find(b"\x55")
            if header < 0:
                pending = b""
                break
            pending = pending[header:]
            if len(pending) < 5:
                break
            length = int.from_bytes(pending[3:5], "big")
            if length > 2041:
                pending = pending[1:]
                continue
            if len(pending) < length + 7:
                break
            data = pending[5:5 + length]
            checksum = 0
            for value in data:
                checksum ^= value
            if pending[5 + length:7 + length] != bytes((checksum ^ 0xFF, checksum)):
                pending = pending[1:]
                continue
            reply_command = int.from_bytes(pending[1:3], "big")
            pending = pending[length + 7:]
            if reply_command == command:
                yield data
                if command == 0x69 or (len(data) == 24 and (data[2] or not data[20])):
                    return
    raise TimeoutError(f"No final response to read command {command:04X}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tool-libs", required=True)
    parser.add_argument("--seconds", type=int, default=20, choices=range(1, 121))
    args = parser.parse_args()
    sys.path.insert(0, args.tool_libs)
    import hid

    candidates = hid.enumerate(0x0483, 0x4343)
    candidates = [item for item in candidates if item.get("interface_number") in (1, -1)]
    if not candidates:
        raise RuntimeError("The supported NFC-PM5 USB HID interface is not connected to this PC")
    device = hid.device()
    device.open_path(candidates[0]["path"])
    try:
        print(json.dumps({"reader": device.get_product_string(), "operation": "read-only"}), flush=True)
        deadline = time.monotonic() + args.seconds
        previous = {}
        while time.monotonic() < deadline:
            for label, command, request in (("HF", 0x69, b""), ("LF125", 0x72, b"\0\0")):
                for payload in replies(device, command, request):
                    encoded = payload.hex().upper()
                    if previous.get(label) != encoded:
                        print(json.dumps({"mode": label, "payload": encoded}), flush=True)
                        previous[label] = encoded
            time.sleep(0.25)
    finally:
        device.close()


if __name__ == "__main__":
    main()
