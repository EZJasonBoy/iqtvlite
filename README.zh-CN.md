<div align="center">
  <p>
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="assets/logo-white-transparent.png" />
      <source media="(prefers-color-scheme: light)" srcset="assets/logo-transparent.png" />
      <img src="assets/logo-transparent.png" alt="IQTV Lite" width="280" />
    </picture>
  </p>

  <p>
    <strong>纯净、轻量、极速换台的 Android TV 直播播放器</strong><br />
    <sub>遥控器优先 · 4K HEVC/HDR 硬解优先 · 原生直连 RTP/UDP/RTSP · 懒加载 WebView 网页源与多清晰度 · 后台常驻局域网 WebUI 与手机遥控</sub>
  </p>

  <p>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-2563EB.svg?style=flat-square" alt="License: GPLv3" /></a>
    <a href="https://github.com/zqs1qiwan/iqtvlite/releases/latest"><img src="https://img.shields.io/github/v/release/zqs1qiwan/iqtvlite?style=flat-square&color=16A34A&label=Release" alt="Latest Release" /></a>
    <a href="https://github.com/zqs1qiwan/iqtvlite/actions/workflows/apk.yml"><img src="https://github.com/zqs1qiwan/iqtvlite/actions/workflows/apk.yml/badge.svg" alt="Android CI" /></a>
    <img src="https://img.shields.io/badge/Android%20TV-7.0%2B-3DDC84?style=flat-square" alt="Android TV 7.0+" />
    <img src="https://img.shields.io/badge/Legacy-4.2%2B-16A34A?style=flat-square" alt="Legacy Android 4.2+" />
    <img src="https://img.shields.io/badge/Core-Kotlin%20%2B%20Rust-F97316?style=flat-square" alt="Kotlin + Rust" />
    <a href="https://zqs1qiwan.github.io/iqtvlite/#zh/home"><img src="https://img.shields.io/badge/Wiki-%E5%9C%A8%E7%BA%BF%E6%96%87%E6%A1%A3-0EA5E9?style=flat-square" alt="Wiki" /></a>
  </p>

  <p>
    <a href="README.md">English</a> ·
    <b>简体中文</b> ·
    <a href="https://zqs1qiwan.github.io/iqtvlite/#zh/home">在线 Wiki</a> ·
    <a href="https://github.com/zqs1qiwan/iqtvlite/releases">全部版本</a>
  </p>
</div>

> **纯播放器声明**：IQTV Lite 不内置任何电视频道、直播源或订阅链接，请自行导入合法的 M3U / TXT 直播源与 XMLTV 节目单。完整配置教程与排障指南请参阅 **[在线使用文档 (Wiki)](https://zqs1qiwan.github.io/iqtvlite/#zh/home)**。

---

## 下载与安装

| 版本 | 适用系统 | 架构 | 下载 |
| :--- | :--- | :--- | :--- |
| **通用版（推荐）** | Android 7.0+ (API 24+) | `arm64-v8a` + `armeabi-v7a` | [IQTV-Lite-latest.apk](https://github.com/zqs1qiwan/iqtvlite/releases/latest/download/IQTV-Lite-latest.apk) |
| **老安卓版 (Legacy)** | Android 4.2 ~ 6.0 (API 17–23) | `armeabi-v7a` (32 位) | [IQTV-Lite-android4-legacy-latest.apk](https://github.com/zqs1qiwan/iqtvlite/releases/download/legacy-latest/IQTV-Lite-android4-legacy-latest.apk) |

1. 通过 U 盘安装到电视/机顶盒，或执行 `adb install -r IQTV-Lite-latest.apk`。
2. 首次启动完成 **2 步向导**：选择界面语言（简体中文 / English）→ 同一 Wi-Fi 下手机扫码推送源（自动开播）或手动输入 M3U / TXT 源地址。
3. 后续可在 **设置 → 通用 → 手机扫码管理与备份** 随时获取局域网后台地址，详见 **[快速上手 Wiki](https://zqs1qiwan.github.io/iqtvlite/#zh/install)**。

---

## 核心特性

基于 **Jetpack Compose for TV**、**Media3 ExoPlayer** 与 **Rust 原生核心（`iqtvlite-capi`）** 构建，兼顾 512MB–1GB 入门老盒子的低占用流畅度与 4K HDR / 组播场景。

| 分类 | 核心能力 |
| :--- | :--- |
| **播放与解码** | 硬解优先四级回退梯队 + 单频道强制软/硬解记忆 · 自动帧率匹配 (AFR，1200ms 防抖) · 4K 切台防花屏 · 纯音频模式 · 双画面多屏同看 |
| **音频调校** | 分设备音画延迟（`±500 ms`，扬声器 / 蓝牙 / HDMI 独立记忆）· 150% 软限幅响度增益（未开启零开销旁路）· HDMI/eARC 源码直通 |
| **协议与线路** | 原生直连 `rtp://` / `udp://` 组播（4 MB 环形缓冲）· **RTSP MP2T** 直播流 · M3U / TXT / **Xtream Codes** · 同台多线路智能竞速择优 · 单源热更新与无缝切源 |
| **网页频道 (WebView)** | 懒加载通用 WebView 播放引擎（不播网页源 **0 额外内存/CPU 开销**，Legacy 版不含）· 支持 `webview://https://...` / `#webview` 与网页源自动识别 · **9 大网页播放器内核**（Bitmovin / HLS.js / Shaka / JWPlayer / Video.js / Dash.js / DPlayer / ArtPlayer / Clappr）自动解锁最高画质与遥控器原生「画质选择」弹窗 · 桌面 Chrome UA 适配、防误全屏聊天室与低内存自动回收 |
| **网络与 EPG** | IPv6 / IPv4 双栈优先级与自动回退 · 零依赖 DoH（系统 / 阿里 / 腾讯 / Cloudflare）· SQLite EPG 索引 + `±12h` 时区偏移 + 抽屉节目单展示模式（展开/收起/隐藏）· 回看/时移进度条实时 `HH:mm:ss` 时间戳 |
| **WebUI 与遥控** | 应用运行期间默认常驻后台的局域网 WebUI · 手机遥控按键（`POST /api/control`）· 本地 `.m3u/.txt` 上传 · 拼音首字母搜台 · 15–120 分钟休眠定时 · 实时性能浮层 (HUD) 与 `/api/diag` 诊断导出 |

---

## 实机界面预览

<table>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/first-run-language.png" alt="首次开机 · 语言选择" /><br />
      <sub><b>首次开机 · 语言选择</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/first-run-setup.png" alt="首次开机 · 扫码与手动配源" /><br />
      <sub><b>首次开机 · 扫码与手动配源</b></sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/player-infocard.png" alt="两段式底部信息栏" /><br />
      <sub><b>两段式信息栏 · 最近观看与 9 项快捷调节（含搜台）</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/numeric-jump.png" alt="数字键直达换台" /><br />
      <sub><b>数字键直达换台 · 实时候选列表</b></sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/channel-drawer.png" alt="频道列表与 EPG 节目单" /><br />
      <sub><b>频道列表与 EPG 节目单</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/drawer-groups-sources.png" alt="分组与多播放源切换" /><br />
      <sub><b>分组整理与多播放源切换</b></sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/settings.png" alt="设置中心" /><br />
      <sub><b>7 大分类设置中心</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/settings-playback.png" alt="播放与解码设置" /><br />
      <sub><b>播放与解码 · HUD、AFR 与音频调校</b></sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/webui-qr.png" alt="扫码网页配置与后台常驻开关" /><br />
      <sub><b>扫码网页配置 · 后台常驻开关</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/about-updates.png" alt="关于与在线更新" /><br />
      <sub><b>关于与在线检查更新 (v0.3.18)</b></sub>
    </td>
  </tr>
</table>

---

## 手机 WebUI 与遥控器

应用运行期间局域网 WebUI 默认常驻后台，退出电视端二维码向导页后依然可通过手机浏览器随时管理播放源、单源热更新与遥控换台（详见 **[手机 WebUI 文档](https://zqs1qiwan.github.io/iqtvlite/#zh/webui)**）。

<table>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/webui-mobile-sources.png" alt="手机 WebUI 播放源管理" width="280" /><br />
      <sub><b>播放源管理 · 多源切换与单源热更新</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/webui-mobile-control.png" alt="手机 WebUI 遥控器面板" width="280" /><br />
      <sub><b>手机遥控器 · 实时播放状态与方向键操控</b></sub>
    </td>
  </tr>
</table>

---

## 遥控器快捷键

| 按键 | 默认功能 | 说明 |
| :--- | :--- | :--- |
| `↑` / `↓` | 上 / 下切换频道 | 立即换台并在底部显示当前与下一档节目 |
| `OK` / `确认` | 两段式底部控制台 | 第 1 次显示详情；第 2 次展开最近观看与 9 项快捷按钮（含搜台） |
| `←` | 逐级打开选台抽屉 | 频道与 EPG → 分组 → 播放源（`→` 进入节目/日期列） |
| `→` | 一键切回上一频道 | 双画面多屏模式下自动用于互换大小窗 |
| `0–9` | 数字键直达选台 | 右上角实时显示匹配台名与台号 |
| `Back` | 逐层收起 / 双击退出 | 有浮层时关闭当前层；全屏播放时 2 秒内双击退出 |

> 可在电视端 **设置 → 遥控设置** 自由绑定任意功能的短按/长按键，详见 **[Wiki 遥控器说明](https://zqs1qiwan.github.io/iqtvlite/#zh/remote)**。

---

## 更多文档与开源协议

- [在线使用文档 (Wiki)](https://zqs1qiwan.github.io/iqtvlite/#zh/home) · [播放源与线路](https://zqs1qiwan.github.io/iqtvlite/#zh/sources) · [网页源播放 (WebView)](https://zqs1qiwan.github.io/iqtvlite/#zh/webview) · [HTTP 请求头完全指南](https://zqs1qiwan.github.io/iqtvlite/#zh/headers) · [手机 WebUI 与遥控](https://zqs1qiwan.github.io/iqtvlite/#zh/webui)
- 本项目基于 [GPLv3](LICENSE) 开源，欢迎通过 [GitHub Issues](https://github.com/zqs1qiwan/iqtvlite/issues) 反馈问题（附带手机 WebUI 导出的 `iqtvlite-diag.json` 可加速定位）。
