# MoodDSU

A clean, non-destructive **Android Dynamic System Updates (DSU)** manager and searchable **GSI Store** built with **Kotlin** and **Jetpack Compose (Material 3)**.

MoodDSU lets you test and dual-boot Generic System Images (GSIs) on Project Treble–compatible Android 11+ devices using Android's native `gsid` / DSU framework — without flashing partitions, losing your main OS, or touching a PC.

## Download

Get the latest signed release APK from [**GitHub Releases →**](https://github.com/Yoyo7474/MoodDSU/releases/latest)

## Screenshots

| My OSes (Vault) | GSI Store | Settings | Sources & Safety |
| :---: | :---: | :---: | :---: |
| <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1_vault.png" width="210" alt="My OSes Vault" /> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2_store.png" width="210" alt="GSI Store" /> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3_settings_storage.png" width="210" alt="Settings Storage and Compression" /> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4_settings_sources.png" width="210" alt="Settings Sources and Safety" /> |

> [!IMPORTANT]
> **Requirements Before Installing**
> 1. **Unlocked bootloader required** — third-party / custom GSIs (Evolution X, crDroid, DerpFest, Infinity X, TrebleDroid, etc.) require an **unlocked bootloader on every phone** (locked bootloaders only accept OEM/AVB-signed official GSIs).
> 2. **Set Your Userdata Size FIRST** — go to **Settings → Default Userdata Allocation** and pick the size you want (e.g., **20 GB** or **24 GB**, default **12 GB**). On non-root (**Shizuku**) setups, Android's DSU framework does **not** allow expanding guest OS storage later without deleting and reinstalling the guest OS.

---

## Key Features

- **Non-destructive dual-booting**: Uses Android's official `gsid` / `DynamicSystemManager` / `gsi_tool` framework only. Never invokes `dd`, `fastboot`, `blockdev`, or `sgdisk`, and never writes to `/system`, `/vendor`, `/boot`, `/super`, or `/metadata`.
- **Automatic device detection & smart GSI filtering**: Dynamically reads `Build.MANUFACTURER`, `Build.MODEL`, CPU ABI / 64-bit binder mode, A/B vs A-only layout, dynamic partitions, Project Treble, Android version, and VNDK version. Displays a live compatibility banner and auto-filters the GSI Store (`Filter: Matching My Device`) with green **Compatible** badges and mismatch warnings before downloading incompatible builds.
- **3-Button safe controls** (hard-locked against accidental wipes):
  - **Resume & Reboot** (green): Enables an already-installed DSU (`gsi_tool enable -s` by default) and reboots via `svc power reboot` without reinstalling or wiping userdata.
  - **Install Fresh (Wipes Old)** (amber outlined): Always requires explicit confirmation before running `gsi_tool wipe` and starting a new install.
  - **Delete / Discard DSU** (red): Confirms and runs `gsi_tool wipe` to free `/data` while keeping downloaded Vault archives intact.
- **15 GB host storage reserve guard**: Checks `/data` free space via `StatFs` before downloading, importing, decompressing, packing, or allocating guest OS images.
- **Live in-app progress**: Unified `StateFlow` displays exact stage, percentage, and byte counters (`Extracting`, `Packing DSU gzip`, `Installing to DSU`, `Downloading`, `Compressing`) directly inside the active profile card — matching the foreground notification 1-to-1.
- **Sticky Boot Mode toggle**: Safe **One-Shot (`gsi_tool enable -s`)** is always the default so a normal reboot returns to your main OS. **Sticky mode (`gsi_tool enable`)** is gated behind an explicit toggle and confirmation dialog explaining how to return.
- **Cold-storage Zstandard compression**: Compresses inactive `userdata_gsi.img` files with bundled multithreaded `zstd-jni` and verifies xxHash64 frame integrity before removing the raw image.
- **Zero bundled images**: No `.img`, `.img.xz`, or `.zst` files are bundled in the APK.

## Supported Devices

MoodDSU works on **any unlocked-bootloader Android 11+ phone** with **Project Treble** and **dynamic partitions / `gsid`**.

### Confirmed Working (Tested)

| Device | Codename | Host OS | Layout | Mode |
| :--- | :--- | :--- | :--- | :--- |
| OnePlus 9 Pro | `lemonadep` | Android 17 (LineageOS 24) | `arm64-ab` | Shizuku |

### Compatible Device Families *(Community Testing Welcome)*

Because GSIs target Project Treble interfaces rather than specific phone models, most unlocked-bootloader devices in these families are compatible as long as MoodDSU's live banner reports **DSU Ready**:

- **Google**: Pixel 4a / 5 / 6 / 7 / 8 / 9 series (`arm64-ab`)
- **OnePlus**: OnePlus 7T / 8 / 9 / 10 / 11 / 12 series (`arm64-ab`) — *older non-native devices need retrofit dynamic partitions*
- **Nothing**: Phone (1), Phone (2), Phone (2a) (`arm64-ab`)
- **Xiaomi / POCO / Redmi**: Modern dynamic-partition models running Android 11+ (`arm64-ab`)
- **Motorola / Sony Xperia / ASUS**: Unlocked-bootloader Treble devices (`arm64-ab`)
- **Samsung Galaxy**: Unlocked-bootloader models with dynamic partitions *(some One UI builds restrict `com.android.dynsystem`; test with One-Shot mode first)*

> Tested another phone? Open an issue or PR with your device name, codename, host OS, and `arch-partition` tag from MoodDSU's banner to add it to the **Confirmed Working** table!

## Compatibility

| Feature | Shizuku Mode (No Root) | Root Mode (KernelSU / Magisk / APatch) |
| :--- | :--- | :--- |
| Host OS safety | Full (official `gsid` / `VerificationActivity`) | Full (no host partition writes) |
| Active DSU slots | **1 active slot** (Android `gsid` limit) | Multi-slot userdata stashing into vault¹ |
| Cached `.img.xz` / `.img.gz` files | Preserved in vault across discards | Preserved in vault |
| Install payload | Auto-extracts `.img.xz` → packs `.img.gz` with exact `KEY_SYSTEM_SIZE` | Streams raw/sparse `system_gsi.img` directly via `IDynamicSystemService` |
| One-shot safe default | `gsi_tool enable -s` | `gsi_tool enable -s` / `setEnable(true, true)` |
| Resume & Reboot | `gsi_tool enable [-s]` + `svc power reboot` | `setEnable(true, ...)` + `svc power reboot` |
| Expand userdata after install | No — delete & reinstall with larger size | Reinstall with larger allocation |

> Shizuku Mode is tested end-to-end on `lemonadep`; Root Mode multi-slot stashing welcomes community testing.
>
> ¹ Because MoodDSU strictly forbids writing to `/metadata`, it does not copy `/metadata/vold/metadata_encryption/gsi`. On devices with metadata encryption, restoring a stashed `userdata_gsi.img` into a fresh `gsid` slot after key rotation may prompt to re-format inside the guest OS.

### Pre-seeded GSI Store Sources

- `Doze-off/EvoX_treble` (Evolution X)
- `Doze-off/Derpfest_treble` (DerpFest)
- `Doze-off/crdroid_gsi_treble` (crDroid)
- `Doze-off/ProjectInfinity-X_gsi` (Project Infinity X)
- `phhusson/treble_experimentations` *(archived Jan 2025 — legacy Android 12 and older; use TrebleDroid for newer builds)*
- `TrebleDroid/treble_experimentations`

You can also add custom GitHub `owner/repo` entries or import local `.img` / `.img.xz` files from **Settings**.

---

## Step-by-Step Usage Guide

1. **Confirm prerequisites & grant privilege**
   - Ensure your phone has an **unlocked bootloader**, **Android 11+**, **Project Treble**, and **dynamic partitions**.
   - Install the MoodDSU APK.
   - **No root**: Install and start [Shizuku](https://github.com/RikkaApps/Shizuku) (via Wireless Debugging), then tap **Authorize Shizuku** in MoodDSU.
   - **Rooted**: Grant superuser permission via KernelSU, Magisk, or APatch.
2. **Set Userdata Size FIRST**
   - Open **Settings → Default Userdata Allocation** and choose your desired size (e.g., `16 GB`, `20 GB`, `24 GB`, or `Custom`) before installing.
   - Ensure you have enough free space above the **15 GB host reserve** shown on the Vault storage banner.
3. **Pick a GSI from the Store**
   - Open **GSI Store**. Keep **`Filter: Matching My Device`** ON to show compatible builds for your detected architecture, partition style, and Android version.
   - Check the green **Compatible** badge and release notes, then tap **Download & Add**.
4. **Install & boot**
   - Open **My OSes (Vault)** and tap **Install to DSU** (or **Install Fresh (Wipes Old)** if replacing an existing slot).
   - Follow the live progress bar in the profile card (in Shizuku mode, confirm the system prompt when `VerificationActivity` opens).
   - Tap the green **Resume & Reboot** button whenever you want to boot into your saved guest OS.
5. **Return / Exit Sticky Mode**
   - By default (**One-Shot** mode, `gsi_tool enable -s`), a normal reboot returns straight to your main OS.
   - If you enabled **Sticky Mode** (`gsi_tool enable`), exit via:
     - **Pause / Disable** or **Discard DSU** inside MoodDSU, **or**
     - **Discard** in the Android DSU system notification, **or**
     - `adb shell gsi_tool disable` (via ADB, Shizuku, or root shell).

---

## FAQ

- **Do I need an unlocked bootloader?**
  Yes. Every phone needs an **unlocked bootloader** to boot custom/third-party GSIs (Evolution X, crDroid, DerpFest, Infinity X, TrebleDroid, etc.). Locked bootloaders will reject unsigned/custom system images via Verified Boot (AVB).
- **Why isn't my specific phone model in the Confirmed table?**
  Only devices directly tested end-to-end are listed under **Confirmed Working** above. Project Treble GSIs work across brands and models by matching CPU architecture (`arm64` / `a64` / `arm32`), partition layout (`A/B` vs `A-only`), and Android/VNDK version — check MoodDSU's top compatibility banner on your phone to confirm support, and open an issue/PR to add it!
- **Will MoodDSU wipe my main OS?**
  No. DSU runs guest OSes inside isolated files managed by Android's `gsid` daemon. MoodDSU never flashes or modifies host partitions.
- **How do I exit Sticky Mode?**
  Tap **Pause / Disable** or **Discard DSU** in MoodDSU, tap **Discard** in the Android DSU notification, or run `adb shell gsi_tool disable`.
- **Why did the install fail even though I have more than 15 GB free?**
  On many Android versions, Android's `gsid` enforces its own free-space threshold and rejects DSU allocations when available storage drops below **~40%** of `/data`. This limit is enforced by `gsid` itself and is separate from MoodDSU's 15 GB host reserve guard.
- **Do debloated ROMs need any specific system app enabled?**
  Yes — do **not** disable or uninstall **Dynamic System Updates** (`com.android.dynsystem`). MoodDSU hands Shizuku installations directly to it.
- **Can I install a DSU inside a DSU?**
  No. Android's `gsid` blocks nested DSU installations while booted inside a guest OS. Reboot back to your main OS first.
- **I hit GitHub API rate limits (HTTP 403/429). What should I do?**
  GitHub limits unauthenticated requests to **60/hr**. MoodDSU uses ETag conditional caching and an Atom feed fallback automatically, and you can paste an optional free read-only **GitHub Personal Access Token (PAT)** in **Settings → GitHub API Token** to raise the limit to **5,000/hr** (stored locally only; app backups are disabled).

---

## Troubleshooting / Known GSI Notes

- **Calls dropping or cutting out:** Not a MoodDSU bug — typically caused by missing VoLTE/IMS inside the GSI. Fix inside the booted GSI via **Settings → Phh Treble Settings → IMS Features** (install Qualcomm IMS APK if needed, enable *Request IMS Network* and *Force the presence of 4G Calling Setting*, and dial `*#*#4636#*#*` to confirm preferred network type).
- **Under-display fingerprint (UDFPS):** Depends on the GSI's vendor/HBM hooks (e.g., on optical sensors like OnePlus 9 Pro `lemonadep`, generic GSIs often fail to unlock even when the screen illuminates). Use PIN/Face Unlock while testing GSIs in DSU.

---

## Building from Source

Requires **JDK 21** and Android SDK (API 35).

```bash
git clone https://github.com/Yoyo7474/MoodDSU.git
cd MoodDSU
export JAVA_HOME=/path/to/jdk-21
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

---

## Credits & License

- [VegaBobo/DSU-Sideloader](https://github.com/VegaBobo/DSU-Sideloader) (Apache-2.0) — Shizuku/RootService IPC patterns, `IDynamicSystemService` streaming install, `SparseInputStream` (originally AOSP, Copyright 2019), `VerificationActivity` `.img.gz` contract, and `hidden-api-stub` design.
- [R15Hi/Dsu-Multi-sideloader](https://github.com/R15Hi/Dsu-Multi-sideloader) (Apache-2.0) — GSI asset classification pattern and rate-limit-resilient Atom feed / `expanded_assets` fallback.

Licensed under the **Apache License 2.0** — see [LICENSE](LICENSE) for full terms.

---

## More from Blueprint AI

- GitHub Organization: [blueprint-ai-hq-git](https://github.com/blueprint-ai-hq-git)
- Featured Project: [GlassNet](https://github.com/blueprint-ai-hq-git/glassnet) — A transparent language model built from scratch: custom tensors, backward pass, and optimizer with no PyTorch and no pretrained weights.
- Hugging Face: [blueprint-ai-hq-main](https://huggingface.co/blueprint-ai-hq-main)
