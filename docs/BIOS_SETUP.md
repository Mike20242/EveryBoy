# BIOS Setup Guide

EveryBoy **does not** bundle any proprietary BIOS or boot ROM files. You must dump your own legally owned BIOS images and import them manually on your device.

## Supported BIOS Files

| Console | Slot Name | Filename | Required Size | Notes |
|---|---|---|---|---|
| Game Boy (DMG) | `DMG` | `dmg_rom.bin` | `256 bytes` | Required for DMG mode & optional fallback for GBA/SP compat mode |
| Game Boy Pocket (MGB) | `MGB` | `mgb_boot.bin` | `256 bytes` | Optional; enables authentic GBP startup (`A = 0xFF`) |
| Game Boy Color (GBC) | `GBC` | `gbc_bios.bin` | `2,304 bytes` | Required for GBC & GBC-only cartridges on GBA/SP compat mode |
| Super Game Boy (SGB) | `SGB` | `sgb_boot.bin` | `256 bytes` | Optional; enables SGB mode (`A = 0x01`) |
| Super Game Boy 2 (SGB2) | `SGB2` | `sgb2_boot.bin` | `256 bytes` | Optional; enables SGB2 mode (`A = 0xFF`) |
| GBA / GBA SP / Micro | `GBA` | `gba_bios.bin` | `16,384 bytes` | Shared retail GBA BIOS (validated ARM exception vectors) |
| GBA Prototype *(optional)* | `GBA_PROTO` | `gba_proto_bios.gba` | `16 KB – 256 KB` | Optional prototype GBA BIOS ROM (first 16 KB used if padded) |

> **Note:** **Game Boy Light (`MGL-001`)** is currently a library/wiki placeholder and does not require a BIOS file yet.

At least **one** BIOS file must be imported before accessing the Newsstand console library.

## How to Import BIOS Files

1. Copy your legally dumped BIOS files onto your Android phone (e.g., `Downloads/`).
2. Open **EveryBoy**.
   - On first launch, the app automatically opens **BIOS Manager**.
   - Later, tap the top-right **`☰`** button on the main bookshelf (opens **BIOS Manager** directly), or choose **BIOS Manager** from the in-emulator menu.
3. Tap the slot you want to import (e.g., `Game Boy Color (GBC)`).
4. Pick the matching file using Android's document picker.
5. EveryBoy validates the file and stores it privately inside app storage (`context.filesDir`), displaying a short **SHA-256 fingerprint** when verified.
6. Return to the **Library** bookshelf — ready consoles display a **green dot** on their bottom plaque; missing consoles display an **amber dot**.

## Legacy `cgb_boot.bin` Migration

If you previously imported `cgb_boot.bin` on an earlier EveryBoy build, `BiosManager` automatically migrates it to `gbc_bios.bin` on startup — you do not need to re-import it.

## Switching Between Retail & Prototype GBA BIOS

When both `gba_bios.bin` and `gba_proto_bios.gba` are installed:
- Open **`☰` Menu** inside **Original GBA**, **GBA SP**, or **Game Boy Micro**.
- Toggle **GBA Prototype BIOS** ON to boot with `gba_proto_bios.gba`, or OFF to use retail `gba_bios.bin`.
- The selection is saved automatically in `SharedPreferences` and shared across all three GBA consoles.

## Troubleshooting

- **"Invalid size" error:** Double-check you extracted the raw binary (not a `.zip`/`.7z` archive).
- **"ARM exception vector table unrecognized":** `gba_bios.bin` and `gba_proto_bios.gba` must start with valid ARM branch (`0xEA...`) or `LDR PC` (`0xE59F_F...` / `0xE51F_F...`) vectors at offsets `0x00` (Reset), `0x08` (SWI), and `0x18` (IRQ).
- **"File appears empty or uniform":** Your BIOS dump contains repeated bytes (e.g., all `0x00` or `0xFF`). Re-dump from hardware.
- **Replacing or removing a BIOS:** Open **BIOS Manager**, tap an installed slot to replace it, or use the clear/remove option to delete it from private storage.
