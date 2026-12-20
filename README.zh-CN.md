<div align="center">

<h1><img src="docs/media/logo.png" alt="Headlink" width="520"></h1>

**把手机上的应用投到国产车机上。无需 Android Auto，无需 CarPlay，无需转接盒。**

[![CI](https://img.shields.io/github/actions/workflow/status/headlink-app/headlink/ci.yml?branch=main&label=CI)](https://github.com/headlink-app/headlink/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/headlink-app/headlink?include_prereleases)](https://github.com/headlink-app/headlink/releases)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

[English](README.md) · [Español](README.es.md) · [Русский](README.ru.md) · [العربية](README.ar.md) · 简体中文

<!-- TODO(launch): interim GIF recorded with fake-car (demo data, debug build); replace with a recording on the real car showing native apps -->
<img src="docs/media/demo.gif" alt="Headlink 车机仪表盘：切换主题和逐向导航栏，录自手机发送到车机的视频流" width="720">

</div>

许多中国品牌汽车的车机只支持 **CarbitLink / EasyConn**（一种封闭的投屏协议），而不支持 Android Auto 或 CarPlay。Headlink 是一款开源 Android 应用，它在手机端实现了这一协议，让车机显示**专为汽车设计的仪表盘界面以及手机上真正的应用**：Google Maps、Waze、YouTube、Spotify，以及你安装的任何应用。支持 **USB 或 Wi‑Fi** 连接，手机屏幕全程保持熄灭。

> **状态：** 尚处早期，但已在一辆 **Jetour X70 Plus（2023 款）** 上日常使用。其他搭载 CarbitLink/EasyConn 的车机很可能也能用，但需要测试。[帮我们适配你的车机](#help-support-more-head-units)。

## 功能

- **在车机屏幕上运行原生应用**（通过 [Shizuku](https://shizuku.rikka.app/)）：YouTube、Maps、Waze、Spotify……支持触控、双指缩放和屏幕键盘。
- **分屏**：两个应用并排显示（导航 + 音乐）；拖动分隔条到 ⅓ · ½ · ⅔，拖到边缘则让一个应用全屏。
- **两种切换应用的方式**（在手机上选择）：悬浮球，或像 Android Auto 那样固定的**侧栏**，包含时钟、下一个转弯、你的应用、分屏 / 全屏、语音和主页。把主页按钮拖到屏幕另一侧即可把侧栏移过去。
- **车载仪表盘**：正在播放（含专辑封面和控制按钮）、来自 Maps/Waze 的逐向导航卡片、应用 Dock 栏、主题。
- **在车内语音控制**：“导航到……”、“打开 Spotify”、“读我的消息”、“打电话给 Ana”（拨打前会确认）；消息可朗读，并支持语音回复。
- **手机屏幕保持熄灭**：一切都在车机上操作；驾驶时无需触碰手机。
- **[适配你的车机屏幕](#支持的屏幕)**：车机界面会按车机请求的分辨率缩放（1920×720、1024×600、800×480……），并可在手机上调整界面大小。
- **USB 或 Wi‑Fi**：Wi‑Fi 模式使用独立的 Wi‑Fi Direct 网络（5 GHz，较旧的车机可用 2.4 GHz），手机可继续使用自己的网络连接。H.264 编码，30 fps，延迟几乎为零。
- 车机连接时播放**启动动画**和简短的合成器主题曲（音乐可关闭）。
- **无需 Shizuku 的基础模式**：仪表盘、音乐、导航卡片、消息和语音。
- **对开发者友好**：`fake-car` 模拟器让你无需真车即可开发和测试。

<img src="docs/media/split-screen.jpg" alt="车机分屏：左侧是 Spotify，右侧是 Google 地图路线预览" width="720">

## 工作原理

```
 Phone                                                       Head unit (CarbitLink / EasyConn)
┌──────────────────────────────────────────┐                ┌─────────────────────────────┐
│ Dashboard + native apps                  │                │                             │
│ (virtual display sized to the car screen)│── H.264 ──────▶│ shows the video stream      │
│                                          │                │                             │
│ Headlink: protocol + encoder + Shizuku   │◀─ touch/keys ──│ sends touches and buttons   │
└──────────────────────────────────────────┘  USB or Wi‑Fi  └─────────────────────────────┘
```

车机本身就能通过 CarbitLink 协议接收视频并发送触控事件。Headlink 重新实现了该协议的手机端（文档见 [`docs/protocol`](docs/protocol/README.md)），并把自己的仪表盘和你的应用渲染到一块与车机屏幕尺寸相同的虚拟显示屏上。

## 系统要求

- 运行 **Android 10 及以上**的手机（随汽车蓝牙自动启动需要 Android 12 及以上）。
- 支持 **CarbitLink / EasyConn** 的车机（在车机上通常显示为 “Carbit” 或 “EasyConnection”）。
- **[Shizuku](https://shizuku.rikka.app/)**，用于在车机屏幕上打开原生应用（可选：基础模式无需 Shizuku）。

## 安装

1. 从 [Releases](https://github.com/headlink-app/headlink/releases) 下载最新的 APK 并安装。
2. 打开 Headlink 并授予权限。可按应用内指南设置 Shizuku（可选）。
3. **USB：** 将手机连接到汽车。**Wi‑Fi：** 在车机的 Wi‑Fi 设置中连接一次 `DIRECT-hl-Headlink-XXXX` 网络（名称和密码在 **车载 Wi‑Fi 网络** 中），然后在车机上打开 Carbit 应用。如果你的车机会创建**自己的** Wi‑Fi 网络（其连接界面显示网络名称和密码，或二维码），请选择 **由谁创建 Wi‑Fi 网络 → 车机** 并输入该网络（实验性）。只能连接手机热点的旧款车机：选择 **手机热点**，打开手机热点，并在车机的 Wi‑Fi 设置中连接一次（实验性）。有 Shizuku 时，开启 **自动打开热点**，Headlink 会替你打开和关闭热点；再开启 **不共享移动数据**，车机就不会使用你的移动数据。
4. 可选（默认关闭）：将 **自动启动** 与汽车蓝牙关联，让 Headlink 自动打开（适用于开机后仍在搜索 Wi‑Fi 的车机）。

> [!IMPORTANT]
> **被“Play 保护机制”拦截？** Headlink 是新应用，从 Google Play 以外安装，并且需要通知访问权限（用于朗读消息），所以
> Play 保护机制可能会发出警告或拦截安装。Headlink 是开源软件，每个版本都使用
> [Headlink 密钥](SECURITY.md#verifying-a-release-apk)签名。不需要安装任何证书：
>
> - 在警告中点按 **更多详情 → 仍然安装**。
> - 如果没有这个选项：在 **Play 商店 → 个人资料 → Play 保护机制 → 设置** 中关闭 **使用 Play 保护机制扫描应用**，
>   安装 Headlink 后再重新开启。
> - 在部分国家，Android 会拦截从 Google Play 以外安装、且需要通知访问权限的应用，并且无法继续。此时请在电脑上用
>   [adb](https://developer.android.com/tools/adb) 安装：`adb install headlink-<版本>.apk`。
>
> 我们正在请 Google 审核 Headlink，以消除这些警告。

> [!TIP]
> **Wi‑Fi：请在启动汽车之前打开 Headlink。** 车机在开机后会立即搜索已知网络，之后只会每隔几分钟搜索一次。如果网络已经开启，汽车大约 6 秒即可连接。如果等待时间较长，请打开车机的 Wi‑Fi 设置并停留在该页面，直到连接成功。

> [!NOTE]
> 应用（手机和车机屏幕）支持英语、西班牙语、俄语、阿拉伯语和简体中文：跟随手机语言，也可在 **语言** 中选择。语音命令目前仅支持西班牙语（[欢迎协助](CONTRIBUTING.md)）。

<a id="help-support-more-head-units"></a>

## 支持的屏幕

Headlink 会按车机请求的分辨率调整车机界面：卡片、语音按钮、专辑封面和应用栏都会改变大小，占满整个屏幕。下面是我们测试过的尺寸，以及使用这些尺寸的车机示例：

| 分辨率 | 屏幕 | 车机（示例） | 状态 |
|---|---|---|---|
| **1920×720** | 宽屏 8:3（10.25"、12.3"） | Jetour X70 Plus | ✅ 已在实车测试 |
| **1280×480** | 宽屏 8:3 | CarbitLink 标准尺寸 | ✅ 已在模拟器测试 |
| **1920×1080** | 16:9 | BAIC BJ30（大屏） | ✅ 已在模拟器测试 |
| **1280×720** | 16:9 | CarbitLink 标准尺寸 | ✅ 已在模拟器测试 |
| **1024×600** | 约 16:9，9–10"（很常见） | 后装车机 | ✅ 已在模拟器测试 |
| **1024×536** | 约 16:9，9–10"（很常见） | Geely Emgrand（EC-KY-4350） | ✅ 已在模拟器测试 |
| **800×480** | 小屏，7" | 7" 后装车机 | ✅ 已在模拟器测试 |
| **800×600** | 4:3 | 4:3 后装车机 | ✅ 已在模拟器测试 |
| **1024×768** | 4:3 | CarbitLink 标准尺寸 | ✅ 已在模拟器测试 |
| **1304×920** | 接近正方形 | Arcfox αS5 | ✅ 已在模拟器测试 |
| **768×1024 · 600×1024** | 竖屏 | CarbitLink 标准尺寸 | 🟡 可用；竖屏布局即将推出 |

你的车或车机不在列表中，或请求其他尺寸？它很可能也能用：请[提交兼容性报告](#帮助支持更多车机)，我们会把它加入列表。也可以在手机上把界面调小（**车机界面大小**）。

## 帮助支持更多车机

不同车机上报的屏幕尺寸、编解码器和功能各不相同。如果你的车不是 Jetour X70 Plus：

1. 在 Headlink 的 **帮助我们适配其他车机**（*Ayúdanos con otros radios*）中，开启 **兼容性报告**（*Informe de compatibilidad*）。
2. 连接你的汽车一次（USB 或 Wi‑Fi），即使无法完全正常工作也没关系。
3. 点击 **发送报告**（*Enviar informe*）并检查文本内容。其中包含你的手机型号和会话的技术日志（协议、网络、视频）。MAC 地址、车机 ID、密钥、触控、消息和目的地都会被移除。不会自动发送任何内容。
4. 将其粘贴到 [车机报告](https://github.com/headlink-app/headlink/issues/new?template=head_unit_report.yml) 中。

查看 [兼容性列表](docs/compatibility.md)。

## 从源码构建

```bash
cd app
./gradlew test                       # JVM 测试：协议、传输、应用逻辑
./gradlew :app:installDebug          # 安装到已连接的手机
./gradlew :tools:fake-car:installDist
# 模拟车机：所有选项见 app/README.md
```

| 路径 | 说明 |
|---|---|
| `app/app` | Android 应用：UI、编码器、Shizuku 桥接、车载仪表盘 |
| `app/core/protocol` | CarbitLink/EasyConn 协议（纯 JVM，有测试） |
| `app/core/transport` | USB（AOA + ADB 隧道）和 Wi‑Fi 传输 |
| `app/tools/fake-car` | 用于开发的车机模拟器 |
| `docs/protocol` | 协议规范 |
| `docs/adr` | 架构决策记录 |

## 常见问题

**这是 Android Auto 吗？** 不是。Android Auto 只能投屏到经 Google 认证的车机。Headlink 使用车机本身已有的 CarbitLink/EasyConn 协议。

**支持 CarPlay / iPhone 吗？** 不支持。CarPlay 需要 Apple 的 MFi 认证芯片。

**需要 root 吗？** 不需要。Shizuku 使用 Android 自带的开发者权限（无线调试或一条 ADB 命令）。

**本项目与 Carbit、EasyConn 或 Jetour 有关联吗？** 没有。这是一个独立的互操作性项目。

## 参与贡献

欢迎提交协议研究发现、车机报告、翻译和代码。请先阅读 [CONTRIBUTING.md](CONTRIBUTING.md)。安全问题请参阅 [SECURITY.md](SECURITY.md)。

## 法律与安全

Headlink 是一个独立项目，旨在与你拥有的硬件实现**互操作**。它不包含任何来自 CarbitLink/EasyConn 的代码或二进制文件。CarbitLink、EasyConn、Jetour、Android Auto、CarPlay 以及上文提到的应用名称均为其各自所有者的商标。驾驶时请勿操作手机，并遵守当地法律。参见 [docs/legal.md](docs/legal.md)。

图标：Google 的 [Material Symbols](https://github.com/google/material-design-icons)（Apache 2.0）。Headlink 主题字体：Astigmatic 的 [Audiowide](https://fonts.google.com/specimen/Audiowide)（SIL OFL 1.1）。

## 许可证

[Apache License 2.0](LICENSE)
