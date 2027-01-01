<div align="center">
  <p>
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="assets/logo-white-transparent.png" />
      <source media="(prefers-color-scheme: light)" srcset="assets/logo-transparent.png" />
      <img src="assets/logo-transparent.png" alt="IQTV Lite" width="280" />
    </picture>
  </p>

  <p>
    <strong>A clean, lightweight, fast-zapping IPTV player for Android TV &amp; TV boxes</strong><br />
    <sub>D-pad first · Hardware 4K HEVC/HDR · Direct RTP/UDP/RTSP · Lazy WebView &amp; Multi-Quality · Always-on LAN WebUI &amp; Phone Remote</sub>
  </p>

  <p>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-2563EB.svg?style=flat-square" alt="License: GPLv3" /></a>
    <a href="https://github.com/zqs1qiwan/iqtvlite/releases/latest"><img src="https://img.shields.io/github/v/release/zqs1qiwan/iqtvlite?style=flat-square&color=16A34A&label=Release" alt="Latest Release" /></a>
    <a href="https://github.com/zqs1qiwan/iqtvlite/actions/workflows/apk.yml"><img src="https://github.com/zqs1qiwan/iqtvlite/actions/workflows/apk.yml/badge.svg" alt="Android CI" /></a>
    <img src="https://img.shields.io/badge/Android%20TV-7.0%2B-3DDC84?style=flat-square" alt="Android TV 7.0+" />
    <img src="https://img.shields.io/badge/Legacy-4.2%2B-16A34A?style=flat-square" alt="Legacy Android 4.2+" />
    <img src="https://img.shields.io/badge/Core-Kotlin%20%2B%20Rust-F97316?style=flat-square" alt="Kotlin + Rust" />
    <a href="https://zqs1qiwan.github.io/iqtvlite/#en/home"><img src="https://img.shields.io/badge/Wiki-Docs-0EA5E9?style=flat-square" alt="User Wiki" /></a>
  </p>

  <p>
    <b>English</b> ·
    <a href="README.zh-CN.md">简体中文</a> ·
    <a href="https://zqs1qiwan.github.io/iqtvlite/#en/home">Online Wiki</a> ·
    <a href="https://github.com/zqs1qiwan/iqtvlite/releases">All Releases</a>
  </p>
</div>

> **Player Only**: IQTV Lite ships **no** built-in channels, playlists, EPG sources, or subscriptions. Bring your own M3U / TXT playlists and XMLTV guides. See the **[Interactive User Wiki](https://zqs1qiwan.github.io/iqtvlite/#en/home)** for full guides and troubleshooting.

---

## Download &amp; Install

| Build | Android Version | Architecture | Download |
| :--- | :--- | :--- | :--- |
| **Universal (Recommended)** | Android 7.0+ (API 24+) | `arm64-v8a` + `armeabi-v7a` | [IQTV-Lite-latest.apk](https://github.com/zqs1qiwan/iqtvlite/releases/latest/download/IQTV-Lite-latest.apk) |
| **Legacy 32-bit** | Android 4.2 ~ 6.0 (API 17–23) | `armeabi-v7a` | [IQTV-Lite-android4-legacy-latest.apk](https://github.com/zqs1qiwan/iqtvlite/releases/download/legacy-latest/IQTV-Lite-android4-legacy-latest.apk) |

1. Sideload onto your Android TV or set-top box via USB or `adb install -r IQTV-Lite-latest.apk`.
2. Complete the **2-step first-run wizard**: choose language (English / 简体中文) → scan the QR code on the same Wi-Fi to push a playlist (auto-starts playback) or enter an M3U / TXT URL manually.
3. Reopen the LAN WebUI guide anytime from **Settings → General → Phone QR Setup &amp; Backup** — see the **[Getting Started Wiki](https://zqs1qiwan.github.io/iqtvlite/#en/install)**.

---

## Features

Built with **Jetpack Compose for TV**, **Media3 ExoPlayer**, and a **Rust native core (`iqtvlite-capi`)**, engineered for both 512 MB–1 GB set-top boxes and 4K HDR / multicast home setups.

| Area | Highlights |
| :--- | :--- |
| **Playback &amp; Decoding** | Hardware-first 4-tier fallback + per-channel HW/SW override · Auto Frame Rate matching (AFR, 1,200 ms debounce) · 4K anti-artifacting · Audio-Only mode · Dual-screen Multi-view |
| **Audio Tuning** | Per-output lip-sync delay (`±500 ms` for Speaker / Bluetooth / HDMI) · 150% soft-clipped volume boost (exact bypass when untouched) · HDMI/eARC raw bitstream passthrough |
| **Streams &amp; Sources** | Direct `rtp://` / `udp://` multicast (4 MB ring buffer) · **RTSP MP2T** live streams · M3U / TXT / **Xtream Codes** · Multi-source racing · Single-source hot refresh &amp; seamless switching |
| **Web Channels (WebView)** | Lazy universal WebView engine (**0 extra RAM/CPU** when unused; omitted from Legacy build) · `webview://https://...`, `#webview` &amp; automatic web-player detection · **9 web player engines** (Bitmovin / HLS.js / Shaka / JWPlayer / Video.js / Dash.js / DPlayer / ArtPlayer / Clappr) with highest-resolution unlock &amp; native D-pad Video Quality dialog · Desktop Chrome UA, non-video iframe exclusion &amp; low-RAM reclaim |
| **Network &amp; EPG** | IPv6 / IPv4 dual-stack priority with fallback · Zero-dependency DoH (System / AliDNS / DNSPod / Cloudflare) · SQLite EPG with `±12h` offset &amp; drawer EPG modes (Expanded / Collapsed / Hidden) · Live `HH:mm:ss` catchup/timeshift seek timestamp |
| **WebUI &amp; Controls** | Always-on background LAN WebUI · Phone remote (`POST /api/control`) · Local `.m3u/.txt` upload · Pinyin-initial channel search · 15–120 min sleep timer · Stats for Nerds HUD &amp; `/api/diag` export |

---

## Screenshots

<table>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/first-run-language.png" alt="First-Run · Language Selection" /><br />
      <sub><b>First-Run · Language Selection</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/first-run-setup.png" alt="First-Run · QR Scan & Manual Setup" /><br />
      <sub><b>First-Run · QR Scan &amp; Manual Setup</b></sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/player-infocard.png" alt="Two-Step Info Card" /><br />
      <sub><b>Two-Step Info Card · Recent &amp; 9 Quick Actions (incl. Search)</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/numeric-jump.png" alt="Numeric Direct Tuning" /><br />
      <sub><b>Numeric Direct Tuning · Live Match List</b></sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/channel-drawer.png" alt="Channel Browser & EPG" /><br />
      <sub><b>Channel Browser &amp; EPG Schedule</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/drawer-groups-sources.png" alt="Groups & Multi-Source Drawer" /><br />
      <sub><b>Groups &amp; Multi-Source Columns</b></sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/settings.png" alt="Settings Center" /><br />
      <sub><b>7-Category Settings Center</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/settings-playback.png" alt="Playback Settings" /><br />
      <sub><b>Playback · HUD, AFR &amp; Audio DSP</b></sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/webui-qr.png" alt="Phone QR WebUI Guide" /><br />
      <sub><b>Phone QR Setup · Always-on Background Toggle</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/about-updates.png" alt="About & Updates" /><br />
      <sub><b>About &amp; In-App Updater (v0.3.18)</b></sub>
    </td>
  </tr>
</table>

---

## Phone WebUI &amp; Remote

The LAN WebUI stays running in the background while the app is open — leaving the TV QR guide never interrupts source management, single-source refresh, or phone remote control (see the **[Phone WebUI Guide](https://zqs1qiwan.github.io/iqtvlite/#en/webui)**).

<table>
  <tr>
    <td width="50%" align="center">
      <img src="assets/screenshots/webui-mobile-sources.png" alt="Phone WebUI Sources Manager" width="280" /><br />
      <sub><b>Sources · Multi-source switching &amp; single-source refresh</b></sub>
    </td>
    <td width="50%" align="center">
      <img src="assets/screenshots/webui-mobile-control.png" alt="Phone WebUI Remote Pad" width="280" /><br />
      <sub><b>Phone Remote · Live status &amp; full D-pad controls</b></sub>
    </td>
  </tr>
</table>

---

## Remote Control Shortcuts

| Key | Default Action | Notes |
| :--- | :--- | :--- |
| `↑` / `↓` | Previous / Next channel | Immediate tune + bottom Now/Next EPG banner |
| `OK` / `Enter` | Two-step info console | 1st press: details · 2nd press: Recent &amp; 9 Quick Actions (incl. Search) |
| `←` | Open sidebar columns | Channels + EPG → Groups → Sources (`→` opens programs/dates) |
| `→` | Previous channel | Quick swap back (or swaps PiP windows in Multi-view) |
| `0–9` | Numeric jump | Real-time top-right candidate match list |
| `Back` | Dismiss / 2× Exit | Closes top overlay, or double-Back within 2s to exit fullscreen |

> Remap any action's short/long press under **Settings → Remote Control** — see the **[Wiki Remote Guide](https://zqs1qiwan.github.io/iqtvlite/#en/remote)**.

---

## Documentation &amp; License

- [Online Wiki](https://zqs1qiwan.github.io/iqtvlite/#en/home) · [Playlists &amp; Streams](https://zqs1qiwan.github.io/iqtvlite/#en/sources) · [Web Channels (WebView)](https://zqs1qiwan.github.io/iqtvlite/#en/webview) · [HTTP Headers Guide](https://zqs1qiwan.github.io/iqtvlite/#en/headers) · [Phone WebUI &amp; Remote](https://zqs1qiwan.github.io/iqtvlite/#en/webui)
- Licensed under [GPLv3](LICENSE). Report bugs on [GitHub Issues](https://github.com/zqs1qiwan/iqtvlite/issues) (attaching `iqtvlite-diag.json` from the phone WebUI helps diagnose playback issues quickly).
