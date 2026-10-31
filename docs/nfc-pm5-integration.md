# NFC-PM5 USB reader integration

This integration targets the actual reader inspected on this development PC:
VID `0483`, PID `4343`, product `TCC-TSY-TBY`, serial label `BEGIN-2025`.
It exposes storage plus a non-keyboard HID interface. Its embedded drive links
to <https://www.camelote.cn/nfctools/>. The vendor tool identifies this firmware
as the CYB/TCC family; the case's NFC-PM5 name alone is insufficient to identify
compatible hardware. Other PM5 variants are not automatically supported.

## Evidence and scope

The vendor's NFC-X product manual describes PC and Android software, automatic
USB connection, HF ISO14443A cards, and LF ID cards. It does not publish an SDK
or packet specification. The read-only protocol below was identified by static
inspection of the vendor-distributed Android tool's USB transport and card-info
functions. Vendor application binaries and code are not included in this project.
No vendor APK, firmware, or Windows executable was installed or run.

Sources:

- Vendor downloads: <https://www.camelote.cn/nfctools/>
- Manual: <https://www.camelote.cn/nfctools/file/NFC-X%20Product%20Manual.docx>
- Vendor Android artifact: <https://www.camelote.cn/nfctools/Nfc_Tool/Android/Cyb_Nfctool.apk>
- Android USB host APIs: <https://developer.android.com/develop/connectivity/usb/host>

An owner-approved Windows HID probe on October 31, 2026 successfully read an
ISO14443A card with a four-byte UID and a 125 kHz ID card with a 40-bit identifier.
Both card-present and card-removed replies were observed, with valid frame
checksums. After installing the integrated APK, the owner connected the reader
through the hub to the Samsung SM-X110 and confirmed that both frequency families
displayed the correct card numbers in BusTracking on October 31, 2026.

The 16 `Pm5ProtocolTest` cases passed and the Android debug APK built successfully
on the same date. The APK was signed with the original development key and
updated on the Samsung SM-X110 without uninstalling; the main Activity launched
successfully. Initial tablet USB transport and card-number decoding are therefore
validated. Extended checks for permission denial, repeated hot-plugging, RF
removal debounce, and long-running vehicle operation have not been completed.

## Read-only protocol

The HID interface has interrupt IN/OUT endpoints. Android uses `UsbRequest`
without a Windows report-ID prefix; Windows HID reports prepend report ID zero.
Frames contain `55`, a big-endian 16-bit command, a big-endian 16-bit payload
length, the payload, and the two checksum bytes `xor(payload) XOR FF`,
`xor(payload)`. Only the following commands are implemented:

| Family | Request | Response interpretation |
|---|---|---|
| HF ISO14443A | `0069`, empty payload | 19-byte payload; byte 0 indicates presence, UID starts at byte 2, UID length is byte 12 (4, 7, or 10) |
| LF EM4100/4200 ID, tested at 125 kHz | `0072`, payload `00 00` | 24-byte payload; byte 0 indicates ID mode, byte 1 is reader-reported frequency metadata, byte 2 indicates success, byte 20 indicates scanning still in progress |

The request's second byte is the vendor's default scan selector. The reader
reports frequency metadata `01` for the verified 125 kHz scan; it is not a direct
echo of the request selector. No-card HF responses can contain uninitialized
bytes after the presence flag, which must be ignored rather than converted to a UID.

LF numeric data comprises three little-endian 32-bit words at offsets 4, 8,
and 12, highest word first. EM IDs must fit 40 bits. `CardSN` remains uppercase
hexadecimal: HF preserves the exact UID bytes including zeros; LF uses the full
five-byte identifier (10 hexadecimal characters). No conversion to printed
decimal card numbers or Wiegand facility/card-number pairs is performed.
Other LF encodings (including HID/Indala), ISO14443B, and ISO15693 are not covered
by these commands. Supporting a frequency does not imply every card protocol
at that frequency is supported.

## App behavior

- Enumerates supported USB devices when the App enters the foreground and
  requests Android USB permission once per attachment. The permission receiver
  stays registered while Android's permission dialog pauses the Activity, so a
  denial does not cause an immediate prompt loop. Reconnect the reader to retry.
- Claims only the HID interface; leaves the storage interface untouched.
- Alternates HF and LF read requests in one worker, validates checksums and
  lengths, and forwards confirmed card numbers to the existing permission,
  boarding-event, location, and synchronization flow.
- Each family suppresses repeated observations of the same card until two
  confirmed no-card replies. Pending scans and communication errors do not
  count as removal. Tablet validation must verify this debounce policy.
- Releases the USB connection on pause, handles unplug/replug, and reconnects
  after communication errors. It does not lock the App or alter Device Owner.
- Cardlan's vendor-specific reader starts only on legacy QCM2290 devices;
  Samsung shows USB reader status instead of irrelevant Cardlan errors.

## Validation and wiring

Tests/builds/device operations require the exact approval specified in AGENTS.md.
The optional `scripts/diagnostics/pm5_read_probe.py` uses Python `hidapi` to
inspect read-only replies while the reader is connected to the Windows PC.
It never writes card memory or updates firmware.

For tablet use, connect the hub's upstream cable to the tablet, the reader to
the hub's USB port, and the charger to its PD input. Grant BusTracking USB access
on the tablet. The hub's PD input is not an ADB data path. LOCAL connectivity
continues to require the approved physical USB/ADB reverse topology; changes to
that topology (for example wireless ADB while using the hub) require separate
approval. Reader-only offline scans do not require a backend connection, but
boarding authorization needs an existing synchronized permission snapshot.
