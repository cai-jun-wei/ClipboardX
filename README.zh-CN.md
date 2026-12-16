<div align="center">

<img src="assets/brand/app_icon.svg" width="88" height="88" alt="ClipboardX 品牌图标" />

# ClipboardX

[English](README.md) · 简体中文

<p align="center" style="display: flex; justify-content: center; align-items: center; gap: 6px; flex-wrap: wrap;">
  <a href="https://github.com/GXSZone/ClipboardX/releases/latest" style="display: inline-flex; align-items: center;"><img src="https://img.shields.io/github/v/release/GXSZone/ClipboardX?style=flat-square&amp;color=3B82F6" width="94" height="20" alt="Release" style="display: inline-block; vertical-align: middle;" /></a>
  <a href="https://github.com/GXSZone/ClipboardX/blob/main/LICENSE-MIT" style="display: inline-flex; align-items: center;"><img src="https://img.shields.io/badge/License-MIT-22C55E?style=flat-square" width="82" height="20" alt="License: MIT" style="display: inline-block; vertical-align: middle;" /></a>
  <a href="https://www.rust-lang.org/" style="display: inline-flex; align-items: center;"><img src="https://img.shields.io/badge/Rust-2024%20Edition-F59E0B?style=flat-square" width="114" height="20" alt="Rust" style="display: inline-block; vertical-align: middle;" /></a>
  <a href="https://github.com/GXSZone/ClipboardX/releases/latest" style="display: inline-flex; align-items: center;"><img src="https://img.shields.io/badge/Platform-Windows%20%7C%20macOS%20%7C%20Linux-A78BFA?style=flat-square" width="210" height="20" alt="Platforms" style="display: inline-block; vertical-align: middle;" /></a>
  <a href="https://linux.do/" style="display: inline-flex; align-items: center;"><img src="https://img.shields.io/badge/Community-LINUX%20DO-06B6D4?style=flat-square" width="138" height="20" alt="LINUX DO" style="display: inline-block; vertical-align: middle;" /></a>
</p>

[下载最新版安装包](https://github.com/GXSZone/ClipboardX/releases/latest) · [观看完整 50 秒有声宣传片](https://github.com/GXSZone/ClipboardX/releases/download/v0.1.0/clipboardx-promo-zh-preview.mp4)

<br />

<img src="assets/screenshots/promo-zh.gif" width="840" alt="ClipboardX 宣传片高光预览" />

</div>

---

## 界面预览

| 双栏主面板（Light 洁白） | 冰雾白贴边胶囊（38×58） |
| :---: | :---: |
| ![双栏主面板 Light](assets/screenshots/zh-light-dual.png) | ![冰雾白贴边胶囊](assets/screenshots/zh-light-capsule.png) |

| 拼音极速检索与色卡 WCAG 解析 | 图片预览与离线 OCR 文字识别 |
| :---: | :---: |
| ![拼音检索与色卡解析](assets/screenshots/zh-light-search-color.png) | ![图片与离线 OCR](assets/screenshots/zh-light-ocr.png) |

| 加密保险箱与实测低内存占用 | 同步内置 Night 暗夜模式 |
| :---: | :---: |
| ![加密保险箱与低内存实测](assets/screenshots/zh-light-vault-ram.png) | ![Night 暗夜主题](assets/screenshots/zh-night-theme.png) |

---

## 核心特性

- **纯原生的 Rust + GPUI 低内存占用**：原生 GPU 自绘渲染，本机实测待机胶囊态专用工作集约 **2.2 MB**，全场景交互（图片悬停弹窗、设置中心、OCR）峰值 **< 20 MB**。
- **悬浮窗 ↔ 贴边光感玻璃胶囊**：失焦自动收拢为屏幕边缘 `38×58` 冰雾白磨砂胶囊，复制新内容时蓝绿流光脉冲提示，悬停即弹回、支持盲拖吸边；`Ctrl + \` 可在 `680×420` 双栏与 `328×420` 单栏间 `180ms` 弹性切换，支持 Light 与 Night 无边框双主题。
- **双模热键与一步直贴**：`Alt + V`（macOS `Cmd + Shift + V`）短按常驻、长按松手即收；单击 / `Enter` 无感直贴原窗口，`Ctrl + 1~9` 极速盲贴前 9 条。
- **多维毫秒检索与智能预览**：融合 FTS5 全文、中文拼音首字母/全拼、模糊与正则（`/pattern/`）及前缀过滤（`type:image`、`app:chrome`）；自动解析代码、JSON、JWT、色值（WCAG / OKLCH）、URL（去追踪参数）与图片离线 OCR。
- **双库全量加密与账号保险箱**：`history.db` 与 `vault.db` 双库隔离，SQLCipher + 系统密钥环信封加密 + `XChaCha20-Poly1305` Blob 加密；支持 `账号 → Tab → 密码 → Enter` 一键连填并自动还原原剪贴板，内置密码管理器黑名单，100% 纯离线零遥测。

---

## 安卓版

`clipboardx-android.apk` 是功能对齐电脑版的完整剪贴板管理器：历史记录（同样的智能类型识别）、筛选标签、收藏、按标签页固定、分组与备注；同样的检索（拼音、模糊、`/正则/`、`type:` / `app:`）；智能预览；加密账号保险箱，并提供系统**自动填充服务**在其他应用里填账号密码；`.cbx` 备份可在 Windows 与安卓之间双向导入导出；主题、字体大小与中英文界面；与电脑多端同步；应用内更新。

Android 10 起只有前台应用能读剪贴板。在 设置 → 常规 里开启可选的**后台捕获（无障碍）**后，在其他应用里复制的内容会自动记入历史，已配对时同时同步；它只监听复制操作，不读取屏幕内容。荣耀 / 华为手机还需在“保持后台运行”里允许忽略电池优化和应用启动管理。不开启时，手机在以下时机记录：打开 ClipboardX、点快捷设置磁贴、点通知栏按钮、分享到 ClipboardX，或打开可选的**悬浮球**——它能在任意应用上方弹出历史面板，单击即复制。按需求未包含 OCR 和输入法。完整的电脑 ↔ 安卓功能对照表、权限与签名说明见 [docs/ANDROID.md](docs/ANDROID.md)。**从 v0.3.x 升级：**旧版签名不同，请先卸载一次旧版再安装。


**配套输入法（可选）：** [ClipboardX 输入法](https://github.com/cai-jun-wei/ClipboardX-IME)（基于 CyIME：五笔 86/98、Rime、离线语音）。设为默认输入法后，它能在后台读到你复制的文字（Android 10+ 只有默认输入法可以），交给 ClipboardX 加密同步；其他设备的内容显示在键盘剪贴板的「ClipboardX」分类。输入法只通过签名保护的系统接口和 ClipboardX 通信，自己不联网同步。需 ClipboardX v0.4.11+。

---

## 快捷键速查

| 快捷键 | 功能说明 |
| :--- | :--- |
| `Alt + V`（macOS：`Cmd + Shift + V`） | 智能双模呼出 / 收起（短按常驻，长按松手即收） |
| `Ctrl + \` | `180ms` 切换 `680×420` 双栏 ↔ `328×420` 简洁单栏 |
| `Ctrl + Alt + P` | 一键暂停 / 恢复剪贴板监听 |
| `Enter` / 左键单击 | 直接粘贴到原窗口（保险箱页为**一键连填**） |
| `Shift + Enter` | 纯文本粘贴（保险箱页为仅填密码） |
| `Ctrl + 1` ~ `Ctrl + 9` | 极速直贴第 1 ~ 9 条记录 |
| `Esc` | 清空搜索词，再按一次收起回到贴边胶囊或托盘 |

---

## 下载安装

前往 [GitHub Releases](https://github.com/GXSZone/ClipboardX/releases/latest) 获取全平台预编译安装包：

| 平台 | 安装包 |
| :--- | :--- |
| **Windows (x86_64)** | `clipboardx-windows-x86_64-setup.exe`（安装器） · `ClipboardX-portable.exe`（便携版，单文件免安装） · `clipboardx-windows-x86_64-portable.zip`（便携版） |
| **macOS (Apple Silicon)** | `clipboardx-macos-aarch64.dmg` · `clipboardx-macos-aarch64.zip` |
| **Linux (x86_64)** | `clipboardx-linux-x86_64.AppImage` · `clipboardx-linux-x86_64.tar.gz` |
| **Android**（8.0+） | `clipboardx-android.apk`（完整剪贴板管理器 + 多端同步，调试签名） |

---

## 仓库架构

| Crate | 职责 |
| :--- | :--- |
| `clipboardx-model` | 唯一事实来源（SSOT）：领域模型、主题色表、布局常量、快捷键、配置 Schema 与端口 Trait |
| `clipboardx-core` | 纯业务逻辑：内容识别、多维检索、去重淘汰与 `.cbx` 加密归档导入导出 |
| `clipboardx-storage` | 加密持久化：SQLCipher 双库、CAS `XChaCha20-Poly1305` 存储、缩略图缓存与系统密钥环 |
| `clipboardx-platform` | 跨平台原生桥：剪贴板监听、隐私门禁、双模热键状态机、系统托盘与模拟连填 |
| `clipboardx-ocr` | OCR 适配层：系统原生识别与子进程沙箱化离线插件管理 |
| `clipboardx-updater` | 可选更新器：Ed25519 验签与 SHA-256 校验 |
| `clipboardx-app` | GPUI 桌面应用：悬浮窗壳层、历史列表、账号保险箱、设置中心与主题动效 |
| `android/core` | 核心逻辑的 Kotlin/JVM 移植：内容识别、拼音/模糊检索、淘汰策略、`.cbx` 格式、保险箱加密 |
| `android/app` | 安卓 App（Kotlin + Jetpack Compose + Room）：历史、保险箱与自动填充、悬浮球、同步、更新 |

---

## 构建与运行

```bash
# 启动桌面应用
cargo run -p clipboardx-app

# 运行全仓编译检查、Clippy 门禁与单元测试
cargo check --workspace --all-targets
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

---

## 开源协议

基于 [MIT License](LICENSE-MIT) 开源。
