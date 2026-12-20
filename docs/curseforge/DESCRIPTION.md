<!--
========================================================================
CurseForge 后台快速填写参考（不要把这段注释贴进 Description 正文）
========================================================================
Project Name:     MCphone Online Reader
Short Summary:    In-game novel reader, Legado book source aggregator, RSS reader, and audiobook player for MCphone (1.20.1–26.4.1).
Main Category:    Addons
Additional Cats:  Utility & QoL, Miscellaneous
License:          MIT
Source URL:       https://github.com/Beijingdragon233/mcphone-online-reader
Issues URL:       https://github.com/Beijingdragon233/mcphone-online-reader/issues
Avatar File:      docs/curseforge/avatar-512.png (512x512 PNG)
========================================================================
以下正文可直接整体复制粘贴到 CurseForge 的 Project Description（Markdown 模式）
========================================================================
-->

# MCphone Online Reader

A standalone **in-game online novel reader, Legado book source aggregator, RSS feed reader, and background audiobook player** for the **MCphone** mod ecosystem — built on **MCphone Modern UI** (`mcphone-modern-ui`) across **Fabric, NeoForge, and Forge** for **Minecraft 1.20.1 – 26.4.1**.

> **Client-side add-on** — safe to install on clients playing on any server running MCphone `1.12.0+`. No books or copyrighted content are bundled; users import their own Legado-compatible JSON book sources, RSS feeds, or third-party Java `ModBookSource` extensions.

---

## Key Features

- **Modern Material 3 & Aero Glass UI**: Registers as a native `IPhoneApp` powered by `ModernPhonePage`, automatically adapting to your global Monet dynamic theme or classic Win7 Aero frosted-glass preset with smooth page transitions, bottom navigation tabs (Bookshelf / Search / Explore / Sources / RSS), and floating action buttons.
- **Legado Book Sources & RSS Subscriptions**: Import Legado-compatible JSON book sources and RSS feeds via local files (`config/mcphone-online-reader/sources/`), URL import, or one-click directory scan, with batch enable/disable, built-in login forms, and optional embedded web login via **MCphone Browser**.
- **Full-Featured Reading Experience**: Multi-source incremental aggregated search, live source switching, book details & collapsible volume TOC with marquee titles, offline batch chapter caching, persistent reading progress, and seamless MCphone page-turn keybindings.
- **Background Audiobook & TTS Engine**: Continues playing even after closing the phone screen, with paragraph highlighting, automatic mid-paragraph page turning, playback speed, sleep timer, and cross-restart resume:
  - Built-in Minecraft `Narrator` (offline, zero configuration)
  - OpenAI-compatible HTTP TTS (`/v1/audio/speech`) & custom HTTP templates (Kokoro, CosyVoice, GPT-SoVITS, Fish-Speech, TTS-Server, etc.)
  - Native audiobook sources (Legado audio sources & `ModBookSource.fetchChapterAudio`)
  - Extensible Java SPI (`ModTtsEngine`)
- **Cross-Version Input & IME Support**: Full Minecraft `26.x` SDL3 IME / clipboard shortcuts (`AeroTextField`) alongside `1.20.1 – 26.2` GLFW compatibility.
- **Extensible Java APIs for Add-on Developers**:
  - `ModBookSource` / `ModBookSourceRegistry` (plus Java SPI `META-INF/services/com.mcphone.addon.onlinereader.api.ModBookSource`) for registering custom book & audiobook providers directly in Java.
  - `ModTtsEngine` / `ModTtsRegistry` (plus Java SPI) for custom speech synthesis engines.

---

## Supported Minecraft Versions (14 Targets)

| Minecraft | Loaders | Java |
|---|---|---|
| **26.4.1** | Fabric, NeoForge | Java 25 |
| **26.3** | Fabric, NeoForge | Java 25 |
| **26.2** | Fabric, NeoForge | Java 25 |
| **26.1.2** | Fabric, NeoForge | Java 25 |
| **1.21.11** | Fabric, NeoForge | Java 21 |
| **1.21.1** | Fabric, NeoForge | Java 21 |
| **1.20.1** | Fabric, Forge | Java 17 |

---

## Requirements

- **Required:** [MCphone](https://www.curseforge.com/minecraft/mc-mods/mcphone) `>= 1.12.0` (or [MCphone - More Versions](https://www.curseforge.com/minecraft/mc-mods/mcphone-more-versions) for `26.1.2-fabric` and `26.2 – 26.4.1`)
- **Required:** [MCphone Modern UI](https://www.curseforge.com/minecraft/mc-mods/mcphone-modernui) `>= 0.3.0`
- **Required on Fabric:** [Fabric API](https://www.curseforge.com/minecraft/mc-mods/fabric-api)
- **Optional:** [MCPhone Media](https://www.curseforge.com/minecraft/mc-mods/mcphone-media) `>= 0.2.1` (for Ogg Opus / multi-format audiobook decoding and richer cover formats)
- **Optional:** [MCphone Browser](https://www.curseforge.com/minecraft/mc-mods/mcphone-browser) (for embedded RSS & book-source web login pages)

---

## Installation & Storage

1. Download the JAR matching your exact **Minecraft version** and **mod loader**.
2. Drop it into your client's `mods/` folder along with **MCphone** and **MCphone Modern UI**.
3. Place Legado `.json` book source files in `config/mcphone-online-reader/sources/` (or import via URL inside the app). Cached books and reading progress are stored under `config/mcphone-online-reader/`.

## Source & License
- **Source Code & Issues:** [github.com/Beijingdragon233/mcphone-online-reader](https://github.com/Beijingdragon233/mcphone-online-reader)
- **License:** MIT

---

# MCphone 在线阅读器（简体中文）

从 MCphone 主模组拆出的独立附属 App，全面接入 **MCphone 现代化UI (`mcphone-modern-ui`)** SDK，在游戏内提供小说书架、Legado 书源聚合搜索、RSS 订阅、离线缓存与后台听书体验。全系列覆盖 **Minecraft 1.20.1 – 26.4.1**（Fabric / NeoForge / Forge 共 14 个平台目标）。

> 本模组为纯客户端扩展，不内置、不分发任何小说内容或书源，用户可自行导入兼容 Legado 规则格式的 JSON 书源、RSS 订阅源或第三方 Java `ModBookSource` 扩展模组。

## 核心功能
- **现代化视觉与多端交互**：自动跟随全局莫奈动态配色 / Win7 Aero 毛玻璃主题，提供书架 / 搜索 / 发现 / 书源 / 订阅底部多 Tab 导航、悬浮按钮与平滑页面转场，并完整适配 26.x SDL3 中文输入法与剪贴板快捷键。
- **书源与阅读体验**：支持本地目录扫描（`config/mcphone-online-reader/sources/`）与 URL 导入 Legado JSON 书源及 RSS 源，内置登录表单、多书源增量聚合搜索、换源、分卷折叠目录、章节离线批量缓存、翻页按键复用与阅读进度持久化。
- **全局后台听书引擎**：关闭手机界面仍可持续播放，支持当前朗读段落高亮、跨页自动翻页、倍速、定时关闭与断点续听；内置系统朗读、OpenAI 兼容 / 自定义 HTTP TTS、原生有声书源与 `ModTtsEngine` 扩展。
- **开发者扩展 API**：提供 `ModBookSource` 与 `ModTtsEngine` 接口及 Java SPI 自动发现机制，第三方附属无需编写 Legado 规则即可直接接入聚合搜索、书城、缓存与听书。

## 依赖说明
- **必需前置**：[MCphone](https://www.curseforge.com/minecraft/mc-mods/mcphone) `>= 1.12.0`（26.2–26.4.1 / 26.1.2-fabric 请使用 [MCphone - More Versions](https://www.curseforge.com/minecraft/mc-mods/mcphone-more-versions)）+ [MCphone 现代化UI](https://www.curseforge.com/minecraft/mc-mods/mcphone-modernui) `>= 0.3.0`（Fabric 端需装 Fabric API）。
- **可选联动**：[MCPhone Media](https://www.curseforge.com/minecraft/mc-mods/mcphone-media) `>= 0.2.1`（Ogg Opus 等全格式有声书与封面解码）、[MCphone 浏览器](https://www.curseforge.com/minecraft/mc-mods/mcphone-browser)（内嵌打开 RSS 与书源网页登录页）。
- **开源仓库**：[github.com/Beijingdragon233/mcphone-online-reader](https://github.com/Beijingdragon233/mcphone-online-reader)（MIT 协议）
