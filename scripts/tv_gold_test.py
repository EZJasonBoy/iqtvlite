#!/usr/bin/env python3
"""
IQTV Lite Gold-Standard Real-Device Verification Harness (Android TV / Google TV).

Covers:
  - Tier 1: Pre-flight safety guard (validation package only by default), cold-start timing,
            baseline memory snapshot, and guaranteed original-state restoration.
  - Tier 2: Full feature matrix traversal (WebUI API + copy hygiene, all 7 TV Settings pages
            & pickers, normal/inverted zap, numeric jump, last-channel toggle, Issue #7 drawer
            reopen focus, EPG master switch & 3 drawer modes, info banner console, search dialog,
            and display/language/buffer/EPG-offset round-trip).
  - Tier 3: Full all-channel sweep across target sources (source-side dead/404/timeout streams
            are strictly recorded without altering sources; app crashes/ANRs/hangs fail immediately).
  - Tier 4: Post-sweep memory delta & zero-crash/zero-ANR logcat gate + JSON report export.

Usage:
  python scripts/tv_gold_test.py --device 192.168.8.235:5555 --report report.json
"""

import argparse
import json
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple


DEFAULT_PKG = "tv.iqtvlite.app.validation"
PROD_PKG = "tv.iqtvlite.app"
WEBUI_PORT = 28081


@dataclass
class StepResult:
    name: str
    passed: bool
    elapsed_ms: int
    detail: str = ""


class TvGoldRunner:
    def __init__(self, args: argparse.Namespace) -> None:
        self.device = args.device
        self.host = args.device.split(":")[0]
        self.pkg = args.package
        self.webui = f"http://{self.host}:{args.port}"
        self.channel_timeout = args.channel_timeout
        self.max_channels_per_source = args.max_channels
        self.skip_sweep = args.skip_sweep
        self.include_multicast = args.include_multicast
        self.source_filter = [s.strip().lower() for s in args.sources.split(",") if s.strip()] if args.sources else []
        self.report_path = args.report

        if self.pkg == PROD_PKG and not args.allow_prod:
            raise SystemExit(
                f"SAFETY GUARD: refusing to run automated mutations against prod package {PROD_PKG}. "
                f"Use {DEFAULT_PKG} or pass --allow-prod explicitly."
            )

        self.steps: List[StepResult] = []
        self.sweep_report: List[Dict[str, Any]] = []
        self.app_defects: List[str] = []
        self.metrics: Dict[str, Any] = {}

    # ── Low-level ADB & HTTP helpers ────────────────────────────────────────

    def adb(self, *args: str, check: bool = True, timeout: int = 25) -> str:
        res = subprocess.run(
            ["adb", "-s", self.device, *args],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
        )
        if check and res.returncode != 0:
            raise RuntimeError(f"adb {' '.join(args)} failed ({res.returncode}): {res.stderr.strip()}")
        return res.stdout

    def api_get_text(self, path: str, timeout: int = 15) -> str:
        with urllib.request.urlopen(f"{self.webui}{path}", timeout=timeout) as r:
            return r.read().decode("utf-8", errors="replace")

    def api_get(self, path: str, timeout: int = 15) -> Dict[str, Any]:
        return json.loads(self.api_get_text(path, timeout=timeout))

    def api_post(self, path: str, body: Dict[str, Any], timeout: int = 45) -> Dict[str, Any]:
        req = urllib.request.Request(
            f"{self.webui}{path}",
            data=json.dumps(body).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read().decode("utf-8", errors="replace"))

    def ctrl(self, action: str, delay: float = 0.75) -> Dict[str, Any]:
        res = self.api_post("/api/control", {"action": action}, timeout=15)
        if not res.get("ok"):
            raise RuntimeError(f"/api/control {action} failed: {res}")
        time.sleep(delay)
        return res

    def keyevent(self, code: str, delay: float = 0.6) -> None:
        self.adb("shell", "input", "keyevent", code)
        time.sleep(delay)

    def dump_ui(self) -> Tuple[List[str], List[List[str]]]:
        self.adb("shell", "uiautomator", "dump", "/sdcard/iqtv_gold_ui.xml", timeout=20)
        xml_str = self.adb("shell", "cat", "/sdcard/iqtv_gold_ui.xml", timeout=15)
        root = ET.fromstring(xml_str)
        texts: List[str] = []
        focused: List[List[str]] = []
        for n in root.iter("node"):
            t = (n.attrib.get("text") or "").strip()
            if t:
                texts.append(t)
            if n.attrib.get("focused") == "true":
                sub = [
                    (c.attrib.get("text") or "").strip()
                    for c in n.iter("node")
                    if (c.attrib.get("text") or "").strip()
                ]
                focused.append(sub)
        return texts, focused

    def read_pss_kb(self) -> Optional[int]:
        out = self.adb("shell", "dumpsys", "meminfo", self.pkg, check=False, timeout=15)
        m = re.search(r"TOTAL PSS:\s+(\d+)", out) or re.search(r"TOTAL\s+(\d+)", out)
        return int(m.group(1)) if m else None

    def check_crashes(self) -> List[str]:
        logs = self.adb("logcat", "-d", "-s", "AndroidRuntime:E", "FATAL:E", "ActivityManager:E", check=False)
        hits: List[str] = []
        for line in logs.splitlines():
            if "FATAL EXCEPTION" in line or f"ANR in {self.pkg}" in line:
                hits.append(line.strip())
        return hits

    def record_step(self, name: str, fn) -> Any:
        t0 = time.monotonic()
        try:
            detail = fn()
            ms = int((time.monotonic() - t0) * 1000)
            self.steps.append(StepResult(name=name, passed=True, elapsed_ms=ms, detail=str(detail or "")))
            print(f"[PASS] {name} ({ms} ms)" + (f" — {detail}" if detail else ""))
            return detail
        except Exception as e:
            ms = int((time.monotonic() - t0) * 1000)
            self.steps.append(StepResult(name=name, passed=False, elapsed_ms=ms, detail=str(e)))
            self.app_defects.append(f"{name}: {e}")
            print(f"[FAIL] {name} ({ms} ms) — {e}")
            return None

    # ── Wait helpers ────────────────────────────────────────────────────────

    def wait_for_resolution(self, max_wait: float = 12.0) -> Dict[str, Any]:
        deadline = time.monotonic() + max_wait
        last: Dict[str, Any] = {}
        while time.monotonic() < deadline:
            diag = self.api_get("/api/diag", timeout=10)
            st = diag.get("stream", {})
            last = st
            res = str(st.get("resolution", "-"))
            if "x" in res and not res.startswith("0x") and st.get("lastError", "-") == "-":
                return st
            time.sleep(0.5)
        return last

    def ensure_settings_closed(self) -> None:
        for _ in range(3):
            texts, _ = self.dump_ui()
            if not texts or ("设置" not in texts[:3] and "通用" not in texts[:3] and "遥控设置" not in texts[:3]):
                break
            self.ctrl("key_back", 0.7)

    # ── Phase A: Pre-flight & Cold Start ────────────────────────────────────

    def phase_preflight(self) -> Dict[str, Any]:
        self.adb("logcat", "-c")
        self.adb("shell", "am", "force-stop", self.pkg)
        time.sleep(0.5)
        t0 = time.monotonic()
        self.adb("shell", "am", "start", "-n", f"{self.pkg}/tv.iqtvlite.app.SplashActivity")

        ping = None
        for _ in range(35):
            try:
                ping = self.api_get("/api/ping", timeout=3)
                if ping.get("ok"):
                    break
            except Exception:
                time.sleep(0.5)
        if not ping or not ping.get("ok"):
            raise RuntimeError("WebUI /api/ping did not become ready after cold start")
        webui_ready_ms = int((time.monotonic() - t0) * 1000)
        self.metrics["cold_start_webui_ready_ms"] = webui_ready_ms
        self.metrics["app_version"] = ping.get("versionName")

        st = self.wait_for_resolution(max_wait=12.0)
        self.metrics["cold_start_first_channel"] = st.get("channel")
        self.metrics["cold_start_resolution"] = st.get("resolution")
        self.metrics["pss_baseline_kb"] = self.read_pss_kb()
        print(
            f"[PREFLIGHT] version={ping.get('versionName')} webui_ready={webui_ready_ms}ms "
            f"ch={st.get('channel')} res={st.get('resolution')} pss={self.metrics['pss_baseline_kb']}KB"
        )
        return self.api_get("/api/state")

    # ── Phase B: Full Feature Matrix Traversal ──────────────────────────────

    def phase_features(self, orig_state: Dict[str, Any]) -> None:
        sources = orig_state.get("sources", [])

        # B1: WebUI HTML + copy hygiene + API contracts
        def check_webui() -> str:
            html = self.api_get_text("/", timeout=10)
            assert len(html) > 10_000, f"WebUI HTML unexpectedly small ({len(html)})"
            for must in [
                "播放源地址 (URL)", "台标预加载", "查看实时诊断",
                "展开（默认）", "收起（按右键呼出）", "隐藏（保留台名下节目）",
                "上下键换台反转", "启用频道 +/- 键",
                "网页频道播放", "网页默认画质",
            ]:
                assert must in html, f"WebUI missing expected label: {must}"
            for banned in [
                "查看 /api/diag 实时诊断", "台标预取", "电视选台列表",
                "直播源地址 (URL)", "166/167", "遥控器与操作",
            ]:
                assert banned not in html, f"WebUI contains banned legacy label: {banned}"
            bk = self.api_get("/api/backup", timeout=15)
            assert isinstance(bk, dict) and "prefs" in bk, f"Invalid backup JSON keys: {list(bk.keys())}"
            return f"html={len(html)}B backup_keys={len(bk)}"

        self.record_step("WebUI HTML copy hygiene & /api/backup", check_webui)

        # B2: Batch source probe
        def check_probe() -> str:
            probe = self.api_post("/api/sources/probe", {}, timeout=60)
            assert probe.get("ok") is True, f"probe error: {probe}"
            results = probe.get("results", [])
            ok_cnt = sum(1 for r in results if r.get("ok"))
            self.metrics["probe_results"] = results
            return f"{ok_cnt}/{len(results)} reachable"

        self.record_step("WebUI 2.0 batch /api/sources/probe", check_probe)

        # Ensure we are on a reliable public source (LBZS if present, else first public) for feature checks
        lbzs = next((s for s in sources if "lbzs.laobaitv.net" in s.get("url", "").lower()), None)
        if lbzs is None:
            lbzs = next(
                (s for s in sources if "iptv.laobaitv.net" not in s.get("url", "").lower()),
                sources[0] if sources else None,
            )
        if lbzs:
            self.api_post("/api/sources/save", {"activeSourceId": lbzs["id"], "playNow": True}, timeout=30)
            time.sleep(3.0)
            self.wait_for_resolution(max_wait=10.0)

        # B3: Channel Search API (ASCII, Chinese, Pinyin, Number, Full ?all=1)
        def check_search_api() -> str:
            all_res = self.api_get("/api/channels?all=1", timeout=15)
            all_chs = all_res.get("channels", [])
            assert len(all_chs) > 0, "/api/channels?all=1 returned 0 channels"
            cctv = self.api_get("/api/channels?q=CCTV").get("channels", [])
            num1 = self.api_get("/api/channels?q=1").get("channels", [])
            assert len(cctv) > 0 and len(num1) > 0, "search q=CCTV or q=1 empty"
            return f"total={len(all_chs)} cctv={len(cctv)} q1={len(num1)}"

        self.record_step("Channel Search API (full + keyword + number)", check_search_api)

        # B4: All 7 TV Settings Pages + Pickers
        def check_all_settings_pages() -> str:
            self.ctrl("open_settings", 1.1)
            root_texts, _ = self.dump_ui()
            for must in ["设置", "通用", "播放源", "节目单", "外观", "播放解码", "遥控设置", "上次频道"]:
                assert must in root_texts, f"Settings root missing {must}: {root_texts}"
            for banned in ["节目列表", "节目预告", "切换上一频道"]:
                assert banned not in root_texts, f"Settings root has legacy {banned}"

            # 1) 通用
            self.ctrl("key_ok", 0.9)
            t, _ = self.dump_ui()
            assert "通用" in t and "网络协议" in t and "安全 DNS" in t, f"General page mismatch: {t}"
            self.ctrl("key_back", 1.1)

            # 2) 播放源
            self.ctrl("key_down", 0.7)
            self.ctrl("key_ok", 0.9)
            t, _ = self.dump_ui()
            assert "播放源" in t and "管理播放源" in t and "频道分组管理" in t, f"Playlists page mismatch: {t}"
            self.ctrl("key_back", 1.1)

            # 3) 节目单 + 右侧节目单 picker
            self.ctrl("key_down", 0.7)
            self.ctrl("key_ok", 0.9)
            t, _ = self.dump_ui()
            assert "节目单" in t and "启用节目单" in t and "右侧节目单" in t, f"EPG page mismatch: {t}"
            self.ctrl("key_down", 0.7)
            self.ctrl("key_ok", 0.9)
            tp, _ = self.dump_ui()
            for must in ["右侧节目单", "展开", "默认", "收起", "按右键呼出", "隐藏", "保留频道名下节目"]:
                assert must in tp, f"Right EPG picker missing {must}: {tp}"
            self.ctrl("key_back", 1.1)
            self.ctrl("key_back", 1.1)

            # 4) 外观
            self.ctrl("key_down", 0.7)
            self.ctrl("key_ok", 0.9)
            t, _ = self.dump_ui()
            assert "外观" in t and "字体与台标大小" in t, f"Appearance page mismatch: {t}"
            self.ctrl("key_back", 1.1)

            # 5) 播放解码
            self.ctrl("key_down", 0.7)
            self.ctrl("key_ok", 0.9)
            t, _ = self.dump_ui()
            assert "播放解码" in t and "起播缓冲" in t and "视频解码" in t, f"Playback page mismatch: {t}"
            self.ctrl("key_back", 1.1)

            # 6) 遥控设置 (top + bottom custom keys)
            self.ctrl("key_down", 0.7)
            self.ctrl("key_ok", 0.9)
            rt, _ = self.dump_ui()
            for must in ["遥控设置", "常用设置", "上下键", "上下键换台反转", "OK 键", "数字键"]:
                assert must in rt, f"Remote top missing {must}: {rt}"
            for _ in range(7):
                self.ctrl("key_down", 0.35)
            rb, _ = self.dump_ui()
            joined = " ".join(rt + rb)
            for must in ["按键自定义", "向上换台", "向下换台", "CH+", "搜索键", "OK / Enter"]:
                assert must in joined, f"Remote custom keys missing {must}"
            for banned in ["166", "167", "键84", "OK / Enter / Enter"]:
                assert banned not in joined, f"Remote leaked raw keycode {banned}"
            self.ctrl("key_back", 1.1)

            # 7) 关于与更新
            self.ctrl("key_down", 0.7)
            self.ctrl("key_ok", 0.9)
            t, _ = self.dump_ui()
            assert "关于与更新" in t and "检查更新" in t, f"About page mismatch: {t}"
            self.ctrl("key_back", 0.8)
            self.ctrl("key_back", 0.8)
            return "7 pages + Right EPG picker + custom keys verified"

        self.record_step("All 7 TV Settings pages & pickers traversal", check_all_settings_pages)

        # B5: Normal zap + Inverted zap + Last Channel toggle
        def check_zap_and_invert() -> str:
            self.api_post("/api/remote", {"invertUpDown": False})
            time.sleep(0.4)
            # Step once first so ch1 is committed into recent history, then step to ch2
            self.ctrl("key_down", 1.5)
            ch1 = self.api_get("/api/diag").get("stream", {}).get("channel")
            self.ctrl("key_down", 1.5)
            ch2 = self.api_get("/api/diag").get("stream", {}).get("channel")
            assert ch2 != ch1, f"Normal DOWN did not change channel ({ch1})"
            # Last channel via RIGHT should jump right back to ch1!
            self.ctrl("key_right", 1.5)
            ch_last = self.api_get("/api/diag").get("stream", {}).get("channel")
            assert ch_last == ch1, f"Last-channel RIGHT returned {ch_last}, expected {ch1}"

            # Invert Up/Down: DOWN must move opposite to normal DOWN (not to ch2)
            self.api_post("/api/remote", {"invertUpDown": True})
            time.sleep(0.4)
            assert self.api_get("/api/state").get("remoteInvertUpDown") is True
            self.ctrl("key_down", 1.5)
            ch_inv_down = self.api_get("/api/diag").get("stream", {}).get("channel")
            assert ch_inv_down != ch1 and ch_inv_down != ch2, (
                f"Inverted DOWN went to {ch_inv_down}, same as normal DOWN {ch2}"
            )
            self.ctrl("key_up", 1.5)
            ch_inv_back = self.api_get("/api/diag").get("stream", {}).get("channel")
            assert ch_inv_back == ch1, f"Inverted UP returned {ch_inv_back}, expected {ch1}"
            self.api_post("/api/remote", {"invertUpDown": False})
            return f"normal={ch1}->{ch2}, last={ch_last}, inv_down={ch_inv_down}"

        self.record_step("Channel zap, Last-Channel & Up/Down inversion", check_zap_and_invert)

        # B6: Numeric Digit OSD Jump (DigitOsdPolicy.TIMEOUT_MS = 3000ms)
        def check_digit_jump() -> str:
            self.api_post("/api/remote", {"digits": "DIRECT"})
            time.sleep(0.3)
            self.keyevent("KEYCODE_2", 3.8)
            ch_after = self.api_get("/api/diag").get("stream", {}).get("channel")
            all_chs = self.api_get("/api/channels?all=1").get("channels", [])
            expected_ch2 = all_chs[1]["title"] if len(all_chs) >= 2 else ""
            assert not expected_ch2 or ch_after == expected_ch2, f"Digit 2 tuned to {ch_after}, expected {expected_ch2}"
            return f"digit '2' -> {ch_after}"

        self.record_step("Numeric Digit OSD auto-jump", check_digit_jump)

        # B7: Channel Drawer + Issue #7 Reopen Focus + 3 EPG Modes + EPG Master Toggle
        def check_drawer_and_epg() -> str:
            playing = self.api_get("/api/diag").get("stream", {}).get("channel", "")
            self.api_post("/api/display", {"epgEnabled": True, "drawerEpgMode": "always"})
            time.sleep(0.4)
            self.ctrl("open_drawer", 1.0)
            for _ in range(4):
                self.ctrl("key_down", 0.3)
            self.ctrl("key_back", 0.8)
            self.ctrl("open_drawer", 1.0)
            t_reopen, _ = self.dump_ui()
            assert any(playing in x for x in t_reopen[:25]), f"Issue #7 reopen missing playing {playing} in {t_reopen[:20]}"
            self.ctrl("key_back", 0.7)

            # on_demand: collapsed -> Right expands
            self.api_post("/api/display", {"epgEnabled": True, "drawerEpgMode": "on_demand"})
            time.sleep(0.4)
            self.ctrl("open_drawer", 1.0)
            t_col, _ = self.dump_ui()
            self.ctrl("key_right", 0.9)
            t_exp, _ = self.dump_ui()
            # Safely close drawer without ever triggering double-Back-to-exit (< 2s)
            self.ctrl("key_back", 0.7)
            t_after_b1, _ = self.dump_ui()
            if t_after_b1:
                self.ctrl("key_back", 0.7)

            # hidden: Right stays quiet
            self.api_post("/api/display", {"epgEnabled": True, "drawerEpgMode": "hidden"})
            time.sleep(0.4)
            self.ctrl("open_drawer", 1.0)
            t_h1, _ = self.dump_ui()
            self.ctrl("key_right", 0.7)
            t_h2, _ = self.dump_ui()
            assert abs(len(t_h2) - len(t_h1)) <= 2, f"HIDDEN mode mutated on Right ({len(t_h1)}->{len(t_h2)})"
            self.ctrl("key_back", 0.7)

            # epgEnabled = false
            self.api_post("/api/display", {"epgEnabled": False})
            time.sleep(0.4)
            assert self.api_get("/api/state").get("epgEnabled") is False
            self.api_post("/api/display", {"epgEnabled": True, "drawerEpgMode": "always"})
            return f"issue7=ok on_demand={len(t_col)}->{len(t_exp)} hidden={len(t_h1)}->{len(t_h2)}"

        self.record_step("Drawer Issue #7 reopen & EPG modes/master switch", check_drawer_and_epg)

        # B8: Info Banner console + Channel Search Dialog
        def check_info_and_search() -> str:
            self.ctrl("open_info", 0.8)
            t_info, _ = self.dump_ui()
            assert len(t_info) > 0, "Info banner rendered empty"
            self.ctrl("key_down", 0.6)
            t_console, _ = self.dump_ui()
            # Guard against InfoCard 7s auto-hide: never fire blind double-Back within 2s
            if t_console:
                self.ctrl("key_back", 0.7)
                t_unfocused, _ = self.dump_ui()
                if t_unfocused:
                    self.ctrl("key_back", 0.7)

            self.ctrl("open_search", 0.9)
            t_search, _ = self.dump_ui()
            assert len(t_search) > 0, "Search dialog rendered empty"
            self.ctrl("key_back", 0.7)
            return f"info_nodes={len(t_info)}->{len(t_console)} search_nodes={len(t_search)}"

        self.record_step("Info Banner console & TV Search Dialog", check_info_and_search)

        # B9: Settings Round-Trip (language, uiScale, playbackBufferMin, epgOffset)
        def check_settings_roundtrip() -> str:
            self.api_post("/api/language", {"language": "en"})
            st_en = self.api_get("/api/state")
            assert st_en.get("language") == "en", "language=en did not persist"
            self.api_post("/api/language", {"language": "zh"})
            assert self.api_get("/api/state").get("language") == "zh", "language=zh restore failed"

            self.api_post("/api/display", {
                "uiScale": "large",
                "playbackBufferMin": 400,
                "epgOffsetMinutes": 60,
                "webViewPlaybackEnabled": False,
                "webQualityPreference": "auto",
            })
            st_d = self.api_get("/api/state")
            assert (
                st_d.get("uiScale") == "large"
                and st_d.get("playbackBufferMin") == 400
                and st_d.get("epgOffsetMinutes") == 60
                and st_d.get("webViewPlaybackEnabled") is False
                and st_d.get("webQualityPreference") == "auto"
            )
            self.api_post("/api/display", {
                "uiScale": orig_state.get("uiScale", "medium"),
                "playbackBufferMin": orig_state.get("playbackBufferMin", 300),
                "epgOffsetMinutes": orig_state.get("epgOffsetMinutes", 0),
                "webViewPlaybackEnabled": orig_state.get("webViewPlaybackEnabled", True),
                "webQualityPreference": orig_state.get("webQualityPreference", "highest"),
            })
            return "lang(en/zh) + uiScale + buffer + epgOffset + webview/quality round-trip ok"

        self.record_step("Display/Language/Buffer/EPG-Offset persistence round-trip", check_settings_roundtrip)

    # ── Phase C: Full All-Channel Sweep ("全部台遍历体检") ──────────────────

    def phase_all_channel_sweep(self, orig_state: Dict[str, Any]) -> None:
        if self.skip_sweep:
            print("[SKIP] Full all-channel sweep skipped by --skip-sweep")
            return

        sources = orig_state.get("sources", [])
        targets = []
        skipped_multicast = []
        for s in sources:
            u = s.get("url", "").lower()
            is_mc = "iptv.laobaitv.net" in u
            if is_mc and not self.include_multicast:
                skipped_multicast.append({"id": s["id"], "name": s["name"], "url": s["url"], "reason": "multicast/LAN source skipped on remote network"})
            elif self.source_filter and not any(f in s.get("name", "").lower() or f in u for f in self.source_filter):
                continue
            else:
                targets.append(s)

        if skipped_multicast:
            print(f"[SWEEP] Skipped LAN/multicast sources (pass --include-multicast on local LAN): {[x['name'] for x in skipped_multicast]}")
            self.metrics["skipped_multicast_sources"] = skipped_multicast

        for src in targets:
            print(f"\n================ ALL-CHANNEL SWEEP: {src['name']} ({src['url']}) ================")
            sw = self.api_post("/api/sources/save", {"activeSourceId": src["id"], "playNow": True}, timeout=40)
            if not sw.get("ok"):
                self.sweep_report.append({
                    "source": src["name"], "url": src["url"], "load_ok": False,
                    "error": sw.get("error", "switch failed"),
                })
                print(f"  [SOURCE LOAD ERROR] {src['name']}: {sw}")
                continue

            time.sleep(2.5)
            ch_resp = self.api_get("/api/channels?all=1", timeout=20)
            channels = ch_resp.get("channels", [])
            if self.max_channels_per_source > 0:
                channels = channels[: self.max_channels_per_source]
            total = len(channels)
            print(f"  Enumerated {total} channels (timeout={self.channel_timeout}s/ch)")

            hw_ok = 0
            sw_ok = 0
            slow_or_audio = []
            source_errors = []
            ttff_samples: List[int] = []

            for idx, ch in enumerate(channels, 1):
                title = ch.get("title", "")
                url = ch.get("url", "")
                t_start = time.monotonic()
                try:
                    play_res = self.api_post("/api/play", {"url": url}, timeout=12)
                    if not play_res.get("ok"):
                        raise RuntimeError(f"/api/play rejected: {play_res}")
                except Exception as e:
                    self.app_defects.append(f"Sweep {src['name']} #{idx} {title}: /api/play exception {e}")
                    print(f"  [APP DEFECT] #{idx}/{total} {title}: {e}")
                    break

                # Give player a short settle before polling so previous channel's resolution doesn't false-match
                time.sleep(0.45)
                deadline = t_start + self.channel_timeout
                status = "SLOW_OR_AUDIO"
                detail = ""
                last_diag_ch = ""
                last_diag_res = ""
                elapsed_ms = 0

                while time.monotonic() < deadline:
                    try:
                        diag = self.api_get("/api/diag", timeout=8)
                    except Exception as e:
                        self.app_defects.append(f"Sweep {src['name']} #{idx} {title}: /api/diag hang/error {e}")
                        status = "APP_DEFECT"
                        detail = str(e)
                        break

                    st = diag.get("stream", {})
                    cur_title = str(st.get("channel", ""))
                    res = str(st.get("resolution", "-"))
                    err = str(st.get("lastError", "-"))
                    hw = bool(st.get("hardware", False))
                    dec = str(st.get("decoder", "-"))
                    last_diag_ch = cur_title
                    last_diag_res = res

                    # Wait until diag reflects the new channel (or error)
                    if cur_title == title or idx == 1:
                        if err and err != "-":
                            status = "SOURCE_ERROR"
                            detail = err
                            elapsed_ms = int((time.monotonic() - t_start) * 1000)
                            break
                        if "x" in res and not res.startswith("0x"):
                            status = "PASS_HW" if hw else "PASS_SW"
                            detail = f"{res} {dec}"
                            elapsed_ms = int((time.monotonic() - t_start) * 1000)
                            ttff_samples.append(elapsed_ms)
                            break
                    time.sleep(0.35)

                if status == "PASS_HW":
                    hw_ok += 1
                elif status == "PASS_SW":
                    sw_ok += 1
                elif status == "SOURCE_ERROR":
                    source_errors.append({"number": ch.get("number", idx), "title": title, "error": detail})
                elif status == "SLOW_OR_AUDIO":
                    slow_or_audio.append({
                        "number": ch.get("number", idx),
                        "title": title,
                        "diag_channel": last_diag_ch,
                        "diag_resolution": last_diag_res,
                    })
                elif status == "APP_DEFECT":
                    break

                # Periodic progress & crash pulse every 15 channels
                if idx % 15 == 0 or idx == total:
                    crashes = self.check_crashes()
                    if crashes:
                        self.app_defects.extend(crashes)
                        print(f"  [APP CRASH DETECTED at #{idx}] {crashes[0]}")
                        break
                    avg_ms = int(sum(ttff_samples) / len(ttff_samples)) if ttff_samples else 0
                    print(
                        f"  [{idx:3d}/{total:3d}] hw={hw_ok} sw={sw_ok} slow={len(slow_or_audio)} "
                        f"src_err={len(source_errors)} avg_ttff={avg_ms}ms"
                    )

            avg_ttff = int(sum(ttff_samples) / len(ttff_samples)) if ttff_samples else 0
            summary = {
                "source": src["name"],
                "url": src["url"],
                "load_ok": True,
                "total_channels": total,
                "hw_ok": hw_ok,
                "sw_ok": sw_ok,
                "playable": hw_ok + sw_ok,
                "playable_pct": round(((hw_ok + sw_ok) / total * 100.0), 1) if total else 0.0,
                "slow_or_audio_count": len(slow_or_audio),
                "source_error_count": len(source_errors),
                "avg_ttff_ms": avg_ttff,
                "slow_or_audio": slow_or_audio,
                "source_errors": source_errors,
            }
            self.sweep_report.append(summary)
            print(
                f"  >>> SUMMARY {src['name']}: playable={summary['playable']}/{total} "
                f"({summary['playable_pct']}%, hw={hw_ok}, sw={sw_ok}), "
                f"slow/audio={len(slow_or_audio)}, source_err={len(source_errors)}, avg_ttff={avg_ttff}ms"
            )

    # ── Top-level orchestration ─────────────────────────────────────────────

    def run(self) -> int:
        orig_state: Optional[Dict[str, Any]] = None
        try:
            orig_state = self.phase_preflight()
            self.phase_features(orig_state)
            self.phase_all_channel_sweep(orig_state)
        except Exception as e:
            self.app_defects.append(f"Fatal harness exception: {e}")
            print(f"[FATAL] {e}")
        finally:
            if orig_state:
                try:
                    self.api_post("/api/language", {"language": orig_state.get("language", "zh")}, timeout=10)
                    self.api_post(
                        "/api/display",
                        {
                            "epgEnabled": orig_state.get("epgEnabled", True),
                            "drawerEpgMode": orig_state.get("drawerEpgMode", "always"),
                            "uiScale": orig_state.get("uiScale", "medium"),
                            "playbackBufferMin": orig_state.get("playbackBufferMin", 300),
                            "epgOffsetMinutes": orig_state.get("epgOffsetMinutes", 0),
                            "webViewPlaybackEnabled": orig_state.get("webViewPlaybackEnabled", True),
                            "webQualityPreference": orig_state.get("webQualityPreference", "highest"),
                        },
                        timeout=10,
                    )
                    self.api_post(
                        "/api/remote",
                        {
                            "invertUpDown": orig_state.get("remoteInvertUpDown", False),
                            "digits": orig_state.get("remoteDigits", "DIRECT"),
                        },
                        timeout=10,
                    )
                    if orig_state.get("activeSourceId"):
                        self.api_post(
                            "/api/sources/save",
                            {"activeSourceId": orig_state["activeSourceId"], "playNow": True},
                            timeout=25,
                        )
                    print("[RESTORE] Original device state restored cleanly")
                except Exception as re_err:
                    print(f"[RESTORE WARN] {re_err}")

        # Phase D: Post-sweep health & memory delta
        self.metrics["pss_after_kb"] = self.read_pss_kb()
        if self.metrics.get("pss_baseline_kb") and self.metrics.get("pss_after_kb"):
            self.metrics["pss_delta_kb"] = self.metrics["pss_after_kb"] - self.metrics["pss_baseline_kb"]
        crashes = self.check_crashes()
        if crashes:
            self.app_defects.extend(crashes)

        failed_steps = [s for s in self.steps if not s.passed]
        report = {
            "device": self.device,
            "package": self.pkg,
            "metrics": self.metrics,
            "feature_steps": [
                {"name": s.name, "passed": s.passed, "elapsed_ms": s.elapsed_ms, "detail": s.detail}
                for s in self.steps
            ],
            "channel_sweep": self.sweep_report,
            "app_defects": self.app_defects,
            "crashes": crashes,
            "verdict": "PASS" if (not failed_steps and not self.app_defects) else "FAIL",
        }
        if self.report_path:
            Path(self.report_path).write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
            print(f"[REPORT] Written to {self.report_path}")

        print("\n==================== GOLD STANDARD VERDICT ====================")
        print(
            f"Verdict: {report['verdict']} | Feature Steps: {len(self.steps) - len(failed_steps)}/{len(self.steps)} | "
            f"App Defects: {len(self.app_defects)} | Crashes/ANRs: {len(crashes)} | "
            f"PSS: {self.metrics.get('pss_baseline_kb')}KB -> {self.metrics.get('pss_after_kb')}KB "
            f"(delta={self.metrics.get('pss_delta_kb')}KB)"
        )
        for sw in self.sweep_report:
            if sw.get("load_ok"):
                print(
                    f"  Sweep [{sw['source']}]: {sw['playable']}/{sw['total_channels']} playable ({sw['playable_pct']}%), "
                    f"slow={sw['slow_or_audio_count']}, src_err={sw['source_error_count']}, avg_ttff={sw['avg_ttff_ms']}ms"
                )
        return 0 if report["verdict"] == "PASS" else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="IQTV Lite Gold-Standard TV Verification Harness")
    parser.add_argument("--device", default="192.168.8.235:5555", help="ADB serial (ip:port)")
    parser.add_argument("--package", default=DEFAULT_PKG, help="Target Android package (default: validation)")
    parser.add_argument("--port", type=int, default=WEBUI_PORT, help="LAN WebUI port (default: 28081)")
    parser.add_argument("--allow-prod", action="store_true", help="Explicitly allow testing prod package")
    parser.add_argument("--channel-timeout", type=float, default=4.5, help="Max wait seconds per channel during sweep")
    parser.add_argument("--max-channels", type=int, default=0, help="Cap channels per source (0 = ALL channels)")
    parser.add_argument("--skip-sweep", action="store_true", help="Run feature matrix only (skip all-channel sweep)")
    parser.add_argument("--include-multicast", action="store_true", help="Also sweep LAN/multicast sources")
    parser.add_argument("--sources", default="", help="Comma-separated source name/url substrings to sweep (empty = all)")
    parser.add_argument("--report", default="", help="Write JSON report to this path")
    args = parser.parse_args()
    return TvGoldRunner(args).run()


if __name__ == "__main__":
    sys.exit(main())
