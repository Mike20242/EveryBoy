# Saves & Pokémon Wireless Link

## Cross-Console Battery Saves

EveryBoy stores battery-backed SRAM saves inside app-private storage (`filesDir/saves/`), keyed by the ROM's truncated **SHA-256 hash**:

| Console Family | Save Filename Pattern | Shared Across |
|---|---|---|
| GB / GBC Family | `gb_<sha256>.sav` | `DMG`, `GBP (MGB)`, `GBC`, `SGB`, `SGB2`, and `GBA` / `GBA SP` GB/GBC compat mode |
| Native GBA | `gba_<sha256>.sav` | `GBA (AGB-001)`, `GBA SP`, and `Game Boy Micro (OXY-001)` (`.gba` cartridges) |

> **Note:** Matching real hardware, **Game Boy Micro** plays `.gba` cartridges only and rejects `.gb`/`.gbc` ROMs.

Saving a game (such as *Pokémon Yellow*) on one GB-family console and opening the exact same ROM on another GB-family console automatically loads the same `gb_<sha256>.sav` file.

### Legacy Save Migration
If an older per-console save (`dmg_`, `gbp_`, `mgb_`, `gbc_`, `sgb_`, or `sgb2_` + `<sha256>.sav`) exists and no unified `gb_<sha256>.sav` exists yet, EveryBoy automatically loads the most recently modified legacy save and writes it to `gb_<sha256>.sav`.

## Import Battery (`.sav`)

To overwrite the active cartridge's save file with an external `.sav` dump:

1. Load the target ROM on its console.
2. Open **`☰` Menu** from the top bar.
3. Tap **Import Battery (.sav)**.
4. Select your `.sav` file (must be non-empty and ≤ 1 MB).
5. EveryBoy writes the imported file over `saves/gb_<hash>.sav` (or `saves/gba_<hash>.sav`), loads it into the emulator core, and reboots cleanly into the imported save.

> **Tip:** Battery saves auto-flush whenever you pause the app, return to the library, reset, switch consoles, or eject the cartridge.

## Pokémon GBA Wireless Link (AGB-015 RFU)

EveryBoy includes a LAN UDP implementation (`crates/gba-core/src/rfu.rs`, port `55110`) of the **Nintendo AGB-015 Wireless Adapter** for Pokémon GBA games (`FireRed`, `LeafGreen`, `Emerald`, `Ruby`, `Sapphire`).

### Requirements
- Two Android devices running **EveryBoy** with the **same Pokémon GBA ROM**.
- Both devices connected to the **same Wi-Fi network** (or one device connected to the other's **mobile hotspot**).

### How to Connect
1. Load the Pokémon GBA ROM on both phones and enter a Wireless Club area (e.g., **Union Room** or **Direct Corner**).
2. Open **`☰` Menu → Pokémon Wireless Link** on **Phone A**:
   - Tap **Host Wireless Room (Wi-Fi / Hotspot)**.
   - The app acquires a Wi-Fi `MulticastLock` and listens/broadcasts beacons on **UDP `55110`**.
3. Open **`☰` Menu → Pokémon Wireless Link** on **Phone B**:
   - Tap **Scan Nearby Rooms** to discover Phone A automatically over LAN broadcast.
   - If your router blocks UDP broadcast (common on public/guest Wi-Fi), choose **Join by IP Address** and enter Phone A's local Wi-Fi IP (e.g., `192.168.1.42`).
4. Check **`☰` Menu → Pokémon Wireless Link** to confirm the status shows `HOST_LINKED` / `CLIENT_LINKED` with live `tx=` / `rx=` packet counters.
5. Select **Disconnect Wireless** when finished to close the UDP socket cleanly.

> **Note:** Wireless Link operates purely over your local LAN/hotspot with no external server. Some routers isolate wireless clients ("AP Isolation"); using one phone's mobile hotspot avoids this issue.
