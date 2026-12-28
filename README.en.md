[![GitHub release](https://img.shields.io/github/v/release/Haru762/BD2ToolsBox)](https://github.com/Haru762/BD2ToolsBox/releases/latest)
[![GitHub pre-release](https://img.shields.io/github/v/release/Haru762/BD2ToolsBox?include_prereleases&label=beta)](https://github.com/Haru762/BD2ToolsBox/releases)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](./LICENSE)
[![Platform](https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-3DDC84)](https://github.com/Haru762/BD2ToolsBox/releases)

[简体中文](./README.md) | [English](./README.en.md)

# BD2 ToolsBox

**Manage, preview, and install your BrownDust 2 mods locally on Android — no PC required.**

---

## Preview

| Features | Themes & Languages |
| :---: | :---: |
| ![Features Preview](./docs/assets/preview-interaction.gif) | ![Themes Preview](./docs/assets/preview-themes.gif) |

---

## Features

*   **On-Device Repacking**: Reads folders and `.zip` archives directly on Android, handling texture conversion, multi-page atlas merging, and bundle repacking locally.
*   **Multi-Variant & Live Preview**: Manage multiple variants per costume with cached fast switching, and preview Spine animations or static illustrations before installing.
*   **Official PC Assets (`_v3`)**: Apply or restore official PC-exclusive cutscenes and assets in one tap via the built-in catalog.
*   **Rootless Install**: Built-in Wireless ADB direct access (Android 11+, no Shizuku app needed) plus Shizuku support, with automatic original backups and one-tap restore.
*   **Wiki & Coupon Redemption**: Built-in GameKee wiki reader (with offline cache and lineup rendering) and one-tap multi-account coupon redemption.
*   **Bilingual & Updates**: Chinese / English UI switching, colour themes, custom wallpaper, and in-app Stable / Beta updates.

---

## Getting Started

1.  **Requirements**: Android 10 (API 29)+ and the official *BrownDust 2* app (Android 11+ can use built-in Wireless debugging directly; [Shizuku](https://shizuku.rikka.app/) is supported for Android 10 or Root).
2.  **Install**: Download the matching APK from [Releases](https://github.com/Haru762/BD2ToolsBox/releases) — **`arm64-v8a`** for phones/tablets, **`x86_64`** for PC Android emulators.
3.  **Initial Setup**:
    *   Pair built-in Wireless debugging (or authorize Shizuku) via the in-app guide;
    *   Add your mod folder (a dedicated folder is recommended; nested subfolders and archives are scanned automatically);
    *   On first use or after a major game update, run **"Rebuild Bundle Index"** in Settings once so story, dating, and newly added costume mods can be recognized.

> For Wireless debugging / Shizuku setup tips, mod folder conventions, and troubleshooting FAQs, visit the **[Project Wiki](https://github.com/Haru762/BD2ToolsBox/wiki/Home-(EN))**.

---

## Development

```powershell
& (Join-Path $Root 'tools/verification.ps1') -ProjectRoot $Root -Mode LocalAll
```

Runs dependency resolution, JVM & Python unit tests, per-ABI release builds (`arm64` / `x64`, versioned in `gradle/version.properties`), and architecture/ABI audits. Details: [`docs/refactor/build-and-verify.md`](docs/refactor/build-and-verify.md) and [`docs/refactor/data-contracts.md`](docs/refactor/data-contracts.md).

---

## Credits & License

*   Built upon [browndust2-repacker-android](https://codeberg.org/kxdekxde/browndust2-repacker-android) (GPL-3.0), [ReDustX](https://github.com/Jelosus2/ReDustX) (MIT), [UnityPy](https://github.com/K0lb3/UnityPy) (MIT), [astc-encoder](https://github.com/ARM-software/astc-encoder) (Apache-2.0), and [BD2ModManager](https://github.com/bruhnn/BD2ModManager) (GPL-3.0), with character/art data from [browndust2modding.pages.dev](https://browndust2modding.pages.dev/characters) and [Brown-Dust-2-Asset](https://github.com/myssal/Brown-Dust-2-Asset). Full details in [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md).
*   Licensed under **GNU General Public License v3** ([`LICENSE`](LICENSE)). `pixi-spine` is not bundled due to license restrictions and is downloaded on first preview use.
*   *Brown Dust 2* and its game assets are the property of Neowiz / Round8 Studio. This tool only modifies local caches and redistributes no game assets.
