# IQTV Lite 测试金标准（Gold Standard）

> **目标**：建立一套**高效、可复现、高可信、低误报、不破坏用户正式数据**的分层测试与验收体系，覆盖日常提交、大版本架构重构以及发版前真机全量验证。
> **自动化底座**：[tv_gold_test.py](file:///c:/Users/qzhuang/Documents/iqtvlite/scripts/tv_gold_test.py)（一键执行真机全功能矩阵 + 全频道遍历 + 内存/崩溃守卫 + JSON 报告）。

---

## 一、五条核心铁律（零例外）

1. **隔离包保护铁律**：一切自动化/研发真机测试默认仅操作隔离验证包 `tv.iqtvlite.app.validation`（`-PISOLATED_TEST_PACKAGE=true`），绝不覆盖或清空用户日常使用的正式包 `tv.iqtvlite.app`（脚本内置安全锁，未显式传 `--allow-prod` 直接拒绝）。
2. **状态无污染铁律**：任何修改语言、缩放、缓冲、EPG 模式、遥控方向或播放源的实机测试，必须在 `try ... finally` 中自动还原设备原始配置与原活动源，测完即恢复原样。
3. **源端异常与客户端缺陷严格分离铁律**：
   - **源端异常（仅记录，不判客户端失败、不擅改源）**：公网失效 URL（HTTP 403/404/5xx）、上游断流、海外流超过快扫窗口、异地组网下的内网组播源超时；
   - **客户端缺陷（一票否决，必须修复再放行）**：任何 `FATAL EXCEPTION` / `ANR` / 原生崩溃、WebUI 假死或返回错误、切台错台/无响应、焦点死锁、设置不持久化、明显内存泄漏、文案/术语/底层键码漏出。
4. **先门禁后真机、先小闭环后大遍历**：静态门禁（<5s）→ JVM/Rust 单测（<90s）→ 真机功能矩阵（~2.5min）→ 全频道全量遍历（按发版节点执行），避免把低级编译或 UI 问题带进漫长遍历。
5. **量化留痕铁律**：每次发版前测试必须产出结构化指标（APK 体积、冷启耗时、各源可播率、硬解占比、平均首帧 TTFF、扫描前后 PSS 内存增量、0 崩溃日志），跨版本可横向对比。

---

## 二、四层测试金字塔（Tier 0 – Tier 3）

### Tier 0 · 静态架构门禁与契约校验（耗时 < 5 秒，每次改动必跑）

| 检查项 | 命令 | 守护内容 |
| :--- | :--- | :--- |
| 9 项静态架构门禁 | `scripts/check_*.py` | 设置 IA 与零丢失、信息卡契约、性能策略（原生 RecyclerView / 无 `Int.MAX_VALUE` 跑马灯 / 无主线程阻塞测速）、单路径 EPG 刷新、线程安全、台标写入格式、睛彩 TS 策略 |
| DEX 契约单测 | `python scripts/test_dex_contract.py` | 保证 R8 混淆后核心反射/桥接类完好 |
| 双语 Wiki 校验 | `node scripts/test_wiki.cjs` | 14 页双语文档锚点与链接完整性 |
| Rust Clippy 零告警 | `cargo clippy --workspace --all-targets -- -D warnings` | Rust 核心无未用代码与隐患告警 |

### Tier 1 · 全量单元与构建产物验证（耗时 ~3 分钟，每次提交/合入必跑）

| 检查项 | 命令 | 通过标准 |
| :--- | :--- | :--- |
| Rust 全工作区测试 | `cargo test --workspace` | 100% 通过（当前 173 passed，0 failed） |
| Android 主版单测 + Lint | `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug "-PISOLATED_TEST_PACKAGE=true"` | 0 Test Failure，0 Lint Error |
| Android Legacy 单测 | `.\gradlew.bat :app:testDebugUnitTest`（`android-legacy/`） | 100% 通过，且严守 Legacy Android 4.2+ SSL 兼容不倒退 |
| Release 产物 & 合约校验 | `.\gradlew.bat :app:lintVitalRelease :app:assembleRelease "-PISOLATED_TEST_PACKAGE=false" "-PENABLE_ABI_SPLITS=false"` + `python scripts/verify_apk.py ...` | `lintVitalRelease` 通过；`armeabi-v7a` 与 `arm64-v8a` 双 ABI `.so`、JNI 符号、DEX 必需类齐全，包体无异常膨胀 |

### Tier 2 · 真机全功能矩阵遍历（耗时 ~2.5 分钟，每次功能迭代/重构必跑）

一键执行（仅功能矩阵，跳过全台遍历）：
```bash
python -u scripts/tv_gold_test.py --device <TV_IP>:5555 --skip-sweep --report feature_report.json
```

覆盖的 9 大核心验收维度：

| 编号 | 测试模块 | 验证手段与通过红线 |
| :---: | :--- | :--- |
| **F1** | **WebUI 文案与接口契约** | `GET /`、`GET /api/ping`、`GET /api/state`、`GET /api/backup` 均 200 OK；HTML 无旧术语与底层路径漏出（如 `/api/diag`、`166/167`、`台标预取`、`选台列表`） |
| **F2** | **多源一键批量体检** | `POST /api/sources/probe` 正常返回全部配置源状态与耗时，不卡死、不串源 |
| **F3** | **频道全量枚举与搜索** | `GET /api/channels?all=1` 返回全量频道；`?q=CCTV`、数字 `?q=1` 均准确命中 |
| **F4** | **电视端全部 7 个设置页与关键选择器** | 实机 `uiautomator` 逐页巡检设置首页 + 全部 7 个二级页（通用 / 播放源 / 节目单 / 外观 / 播放解码 / 遥控设置 / 关于与更新）+「右侧节目单」三档选择器（`展开/默认`、`收起/按右键呼出`、`隐藏/保留频道名下节目`）+「按键自定义」（`CH+`/`搜索键`/`OK / Enter`，严禁出现 `166`/`167`/`键84`/`OK / Enter / Enter`） |
| **F5** | **换台、上次频道与上下键换台反转** | 正常 `DOWN` 步进至下一台；`RIGHT` 准确回到上一观看频道；开启 `invertUpDown=true` 后 `DOWN` 与正常方向严格相反且 `UP` 准确回原台 |
| **F6** | **数字键 OSD 自动跳台** | `DIRECT` 模式下发送 `KEYCODE_2`，超过 `DigitOsdPolicy.TIMEOUT_MS`（3000ms）后自动切至第 2 台 |
| **F7** | **频道列表 Issue #7 & EPG 三档模式与总开关** | 浏览跨行未按 OK 返回后重开焦点回播中台（Issue #7）；`on_demand` 默认收起、按右键展开节目单列；`hidden` 按右键静默不打扰且保留频道名下小字；`epgEnabled=false` 完整关闭并可无损恢复 |
| **F8** | **底部信息卡控制台 & 电视端搜台弹窗** | `open_info` 展示信息卡、`DOWN` 聚焦底部快捷控制台、`BACK` 分层退焦再关闭；`open_search` 打开搜台页并正常关闭 |
| **F9** | **多设置持久化往返** | `language`（`en`↔`zh`）、`uiScale`、`playbackBufferMin`、`epgOffsetMinutes` 写入后 `/api/state` 一致且可干净还原 |

### Tier 3 · 全频道全量遍历体检（耗时按频道总量约 5–20 分钟，发版/播放器内核改动必跑）

一键执行（含全部公共源 100% 频道遍历）：
```bash
# 异地组网 / 公网环境（自动跳过本地组播源，记录跳过清单）
python -u scripts/tv_gold_test.py --device <TV_IP>:5555 --channel-timeout 4.5 --report full_report.json

# 家庭本地局域网环境（包含本地组播与组播转单播 5 源全矩阵）
python -u scripts/tv_gold_test.py --device <TV_IP>:5555 --include-multicast --channel-timeout 4.5 --report full_lan_report.json

# 针对单一源快速定向全台复测
python -u scripts/tv_gold_test.py --device <TV_IP>:5555 --sources LBZS --channel-timeout 4.5 --report lbzs_report.json
```

#### 标准测试源矩阵（5 源验收口径）

| 类型 | 测试源 | 预期验收口径 |
| :--- | :--- | :--- |
| 本地组播转单播 | `https://iptv.laobaitv.net` | 本地局域网全通，异地组网按网络条件记录 |
| 本地仅组播 | `https://iptv.laobaitv.net?mc=1` | 本地局域网 RTP/UDP 硬解直播，异地组网跳过并记录 |
| 公共源 1（M3U） | `https://ghproxy.net/https://raw.githubusercontent.com/Kimentanm/aptv/master/m3u/iptv.m3u` | 全台遍历 0 崩溃，源端失效台仅记录 |
| 公共源 2（TXT 多源合并） | `http://gh-proxy.org/raw.githubusercontent.com/Supprise0901/TVBox_live/main/live.txt` | 同名多源聚合（`源 X/Y`）无闪烁、全台遍历 0 崩溃 |
| 公共源 3（动态 Token M3U） | `https://lbzs.laobaitv.net` | 后台刷新轮换 Token 后 WebUI / 恢复上次台仍精准命中，全台遍历 0 崩溃 |

#### 每台分级判定规则
- **`PASS_HW`**：在 `channel_timeout` 内收到目标频道有效分辨率（`W×H`）且 `lastError == "-"`、硬件解码器生效；
- **`PASS_SW`**：同上，回退软件解码器（记录占比，监控硬解回归）；
- **`SOURCE_ERROR`**：收到明确上游错误码（如 `ERROR_CODE_IO_BAD_HTTP_STATUS` / `PARSING_MANIFEST_MALFORMED`），**立即提前结束等待并仅记录源端问题**；
- **`SLOW_OR_AUDIO`**：超时窗口内无报错但未出视频首帧（多为海外慢源或纯音频台），记录 `diag_channel` 与 `diag_resolution` 供排查区分「真慢源」还是「切台未命中」；
- **`APP_DEFECT`**：任何 `/api/play` 或 `/api/diag` 无响应、进程崩溃或 ANR，**立即中断并判 `FAIL`**。

---

## 三、本轮真机实测参考基线（Google TV · Android 14）

> 设备：`192.168.8.235:5555`（Amlogic 平台，测试包 `tv.iqtvlite.app.validation`），异地组网跳过 2 个内网组播源。

| 指标 | 实测结果 | 备注 |
| :--- | :--- | :--- |
| **冷启至 WebUI 就绪** | `4.78 s – 5.36 s` | 含 `SplashActivity` + 列表加载 + 首台开播 |
| **全功能矩阵（F1–F9）** | **9 / 9 PASS** | 覆盖 7 设置页、选择器、遥控自定义、Issue #7、EPG 三档、反转换台、数字跳台、信息卡、搜台 |
| **`Supprise0901-TXT`（全量 277 台）** | **256 / 277 可播（92.4%，100% 硬解）** | 均首帧 `1,811 ms`，14 慢/音频，7 源端 HTTP 错误，**0 崩溃** |
| **`APTV-Public`（全量 121 台）** | **74 / 121 可播（61.2%，100% 硬解）** | 均首帧 `2,914 ms`，11 慢/音频，36 源端失效，**0 崩溃** |
| **`LBZS-Public`（全量 95 台）** | **78 / 95 可播（82.1%，100% 硬解）** | 前 60 台国内电视 **59/60（98.3%）**，均首帧 `1,829 ms`，14 海外/斗鱼慢台，3 源端错误，**0 崩溃** |
| **全量 493 台连续切台稳定性** | **0 Crash / 0 ANR** | PSS 内存 `75 MB → 116 MB`（连续切换 493 台并加载台标/EPG 后保持稳定，无失控泄漏） |
| **全频道遍历直接挖出的真实 Bug** | **动态 Token 轮换导致 `/api/play` 匹配失效** | 此前 `LBZS` 后台刷新轮换 `auth_key`/`msisdn` 后，旧 URL 精确匹配失败仅 21/95 可命中；在 `ChannelGrouper.findGroupIndexByUrl` 补齐「唯一去参数路径兜底匹配」后立刻恢复至 78/95（98.3% 电视直播台命中） |

---

## 四、提升未来测试效率与可信度的最佳实践

1. **按场景选对档位**：
   - 改文案/UI/设置：Tier 0 + Tier 1 + Tier 2（`--skip-sweep`），全程 **< 6 分钟**；
   - 改解析/切源/换台/解码/大重构：Tier 0 + Tier 1 + Tier 2 + Tier 3（全频道遍历）；
   - 发正式版（`v0.4.0+`）：加测本地局域网 `--include-multicast` 与 ARMv7 弱机（TR100-G9）双机复验。
2. **用 `diag_channel` 区分「源慢」和「App 没切台」**：每次超时记录当前播放器真实频道名，能一秒揪出类似「动态 Token 失配」的静默失败（本次正是靠该诊断抓出真实 Bug）。
3. **测试严格匹配策略时间常量与状态守卫**：数字跳台等待 > `DigitOsdPolicy.TIMEOUT_MS`（3s）；上次频道验证先确保前一台已入最近观看队列；关闭浮层**严禁在 2 秒内盲发双 `BACK`**（防止信息卡 7s 自动隐藏后误触发「双击返回退出应用」），每次发送第二个 `BACK` 前必须先确认浮层仍在屏。
4. **JSON 报告留档比对**：每次发版保留 `--report` 输出，直接比对 `avg_ttff_ms`、`playable_pct`、`pss_delta_kb` 与 `app_defects`，防止性能回退悄无声息溜进正式版。
