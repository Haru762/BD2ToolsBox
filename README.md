[![GitHub release](https://img.shields.io/github/v/release/Haru762/BD2ToolsBox)](https://github.com/Haru762/BD2ToolsBox/releases/latest)
[![GitHub pre-release](https://img.shields.io/github/v/release/Haru762/BD2ToolsBox?include_prereleases&label=beta)](https://github.com/Haru762/BD2ToolsBox/releases)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](./LICENSE)
[![Platform](https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-3DDC84)](https://github.com/Haru762/BD2ToolsBox/releases)

[简体中文](./README.md) | [English](./README.en.md)

# BD2 ToolsBox

**在 Android 设备上本地管理、预览和装入《棕色尘埃 2》（Brown Dust 2）Mod，无需电脑。**

---

## 界面预览

| 功能浏览 | 主题与语言 |
| :---: | :---: |
| ![功能浏览](./docs/assets/preview-interaction.gif) | ![主题与语言](./docs/assets/preview-themes.gif) |

---

## 主要功能

*   **本地重打包**：直接读取文件夹与 `.zip` 压缩包，在手机端本地完成纹理转换、多页图集合并及重打包。
*   **多形态与动态预览**：支持同一服装多形态管理与缓存快速切换；装入前可预览 Spine 骨骼动画或静态立绘。
*   **PC 端资源一键应用**：内置官方 PC 端独占资源（`_v3`）索引，可一键转换装入或还原。
*   **免 Root 装入**：支持内置无线调试直连（Android 11+，免装 Shizuku）与 Shizuku 双通道访问，装入前自动备份原版，支持一键还原。
*   **攻略与兑换码**：内置 GameKee 攻略阅读（支持离线缓存与阵容渲染）及多账号兑换码一键批量领取。
*   **多语言与更新**：支持中英双语切换、主题配色与自定义壁纸，内置正式版 / Beta 双通道更新。

---

## 快速开始

1.  **环境要求**：Android 10（API 29）及以上，已安装官方最新版《棕色尘埃 2》（Android 11+ 可直接用内置无线调试，无需额外安装 [Shizuku](https://shizuku.rikka.app/)；Android 10 或 Root 设备配合 Shizuku 使用）。
2.  **下载安装**：前往 [Releases](https://github.com/Haru762/BD2ToolsBox/releases) 下载对应架构安装包——手机/平板选 **`arm64-v8a`**，电脑模拟器选 **`x86_64`**。
3.  **首次配置**：
    *   按应用内引导配对内置无线调试（或授权 Shizuku）以连接游戏目录；
    *   添加存放 Mod 的目录（建议单独建一个专用目录，支持多层子目录与压缩包混放）；
    *   首次使用或游戏大版本更新后，在设置中执行一次「**重建资源索引**」，以便完整识别剧情、约会及新实装服装 Mod。

> 详细的无线调试 / Shizuku 配置、Mod 目录说明与常见问题排查请查阅 **[项目 Wiki](https://github.com/Haru762/BD2ToolsBox/wiki)**。

---

## 开发与构建

```powershell
& (Join-Path $Root 'tools/verification.ps1') -ProjectRoot $Root -Mode LocalAll
```

一键执行依赖解析、JVM 与 Python 单元测试、双 ABI Release 构建（`arm64` / `x64`，版本维护于 `gradle/version.properties`）及架构/ABI 审计。详细构建说明与数据契约见 [`docs/refactor/build-and-verify.md`](docs/refactor/build-and-verify.md) 与 [`docs/refactor/data-contracts.md`](docs/refactor/data-contracts.md)。

---

## 致谢与许可

*   核心参考与依赖：[browndust2-repacker-android](https://codeberg.org/kxdekxde/browndust2-repacker-android)（GPL-3.0）、[ReDustX](https://github.com/Jelosus2/ReDustX)（MIT）、[UnityPy](https://github.com/K0lb3/UnityPy)（MIT）、[astc-encoder](https://github.com/ARM-software/astc-encoder)（Apache-2.0）、[BD2ModManager](https://github.com/bruhnn/BD2ModManager)（GPL-3.0）；角色与立绘数据来自 [browndust2modding.pages.dev](https://browndust2modding.pages.dev/characters) 与 [Brown-Dust-2-Asset](https://github.com/myssal/Brown-Dust-2-Asset)。完整清单见 [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md)。
*   本项目按 **GNU General Public License v3**（[`LICENSE`](LICENSE)）分发。`pixi-spine` 因许可证限制不随安装包分发，首次预览动画时由应用按需下载。
*   *Brown Dust 2* 及其游戏素材版权归 Neowiz / Round8 Studio 所有。本工具仅修改本地缓存，不分发任何官方游戏素材。
