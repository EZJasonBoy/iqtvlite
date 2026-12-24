# IQTV Lite 产品需求与工程迭代评估文档（PRD & Dev Requirements）

> **文档状态**：`v0.3.17`（板块 0 全部 4 项体验优化 + 板块 A 全部 6 项核心修补）与 `v0.3.18`（全仓包名统一至 `tv.iqtvlite.app` + 高缩放/双 DPI UI 自适应修复）均已落地验证；板块 B~D 待后续排期评估  
> **代码基线**：`main`（主版 **`v0.3.18`**，`versionCode=318`；Legacy 当前线上 **`v0.3.9-legacy`**）  
> **编写目的**：系统盘点已完成并发布的成果、明确严禁触碰的产品红线，并将尚未实现但经源码级审查确认需要处理的开发要求整理为可评估、可排期、可验收的标准化需求清单，供决策「做 / 延后 / 砍掉」。  
> **关联文档**：[ROADMAP.md](ROADMAP.md) · [DEVICE_HEALTH_PROTOCOL.md](DEVICE_HEALTH_PROTOCOL.md) · [RELEASE_SIGNING.md](RELEASE_SIGNING.md) · [LOGO_WEBP_CRASH_FIX.md](LOGO_WEBP_CRASH_FIX.md)

---

## 一、产品定位与开发红线（不可违背的刚性约束）

### 1.1 产品定位
- **主版（`android/` + `crates/`，`minSdk 24`）**：面向 Android TV 7.0+ 与入门级 512MB–2GB 运营商机顶盒的轻量家庭直播电视（Live TV）播放器。核心护城河为**开机即播、极速换台、低内存稳播、遥控器单手直达、局域网免密配源**。
- **Legacy（`android-legacy/`，`minSdk 17`）**：面向 Android 4.2–6.0 老旧电视盒的纯 Java 轻量版，依赖系统 `MediaPlayer` + 本地 HTTPS 代理，追求在 32–64MB Dalvik 堆环境下不 OOM、不 ANR、基本盘稳定。

### 1.2 假需求与工程红线（严禁实施）

以下方向已被业务明确判定为**假需求 / 事故隐患**，任何后续迭代、安全扫描或重构均**不得**重新引入：

| 红线编号 | 禁止项 | 判定原因与历史记录 |
|---|---|---|
| **RED-01** | **禁止限制局域网配置服务的开放访问** | 本产品是纯本地电视播放器，局域网 WebUI 服务在 App 运行期间默认常驻后台（参见 `REQ-U-04`），方便用户边看电视边用手机遥控或电脑调试。禁止移除 `Access-Control-Allow-Origin: *`，禁止添加 `Origin`/同源 403 拦截、配对码/密码登录鉴权或额外请求体拦截（会破坏第三方控制页、NAS/Home Assistant 面板、局域网反代与大列表上传）。此前误加的同源/体积限制已在提交 `49b54ee` 彻底回退。 |
| **RED-02** | **禁止收紧 Legacy 客户端证书/TLS/主机名校验** | Android 4.2–6.0 老盒子普遍存在系统根证书陈旧缺失，且运营商/自建 IPTV 源广泛使用自签或非标证书。`LegacyHttpClient.get()` 的宽松校验是有意保留的兼容性能力。此前误加的升级严格 TLS 校验 `forUpdates()` 已在提交 `49b54ee` 彻底回退。 |
| **RED-03** | **禁止破坏轻量与遥控优先架构** | 不引入 TMDB 影视海报墙、多用户 Profile / 儿童锁 / PIN 锁、Stalker 门户或常驻第二重型播放内核（详见 [ROADMAP.md](ROADMAP.md)）；保留零拷贝 `PlayerView` + 原生 `RecyclerView` 频道抽屉 + 现有全部静态门禁脚本契约。 |

### 1.3 强制实机 5 源播放验收标准（全部无问题方算合格）

每次发版或主干迭代，除单元测试/Lint/静态门禁外，必须在真机隔离验证包（`tv.iqtvlite.app.validation`）上对以下 **5 个必测播放源**逐一完成拉取、解析与真实出画验收（细则同步维护于 [DEVICE_HEALTH_PROTOCOL.md](DEVICE_HEALTH_PROTOCOL.md) §6）：

1. **本地组播转单播**：`https://iptv.laobaitv.net`
2. **本地仅组播**：`https://iptv.laobaitv.net?mc=1`
3. **公共源 1（APTV M3U）**：`https://ghproxy.net/https://raw.githubusercontent.com/Kimentanm/aptv/master/m3u/iptv.m3u`
4. **公共源 2（TVBox TXT）**：`http://gh-proxy.org/raw.githubusercontent.com/Supprise0901/TVBox_live/main/live.txt`
5. **公共源 3（lbzs）**：`https://lbzs.laobaitv.net`

> 任一源拉取失败、解析异常、无法起播出画或引发崩溃均视为验收不通过，必须定位修复并复验至 5/5 全绿。

---

## 二、已完成并发布的成果清单（`v0.3.15` → `49b54ee` → `v0.3.16`）

以下需求已全部编码落地、通过自动化测试与双真机（Android 14 Google TV + Android 9 ARMv7 机顶盒）验证，并正式随 `v0.3.15` / `v0.3.16` 签发，**不再占用后续排期**。

### 2.1 播放稳定性、流媒体协议与恢复链路

| 编号 | 已落地能力 / 修复项 | 发布版本 | 核心落点 |
|---|---|---|---|
| **DONE-01** | **HTTP-FLV 窗口化直播连续播放引擎**：12 MiB 主动预取队列、复用 CDN 重定向真实节点、断档重试、序列头去重、音视频时间戳重基对齐、IDR 重同步、单 tag 4 MiB 上限；并修复切台关闭/重开连接泄漏、`finally { closeUpstream() }` 与 `transferListeners` 线程安全 | `v0.3.15` + `v0.3.16` | `LiveFlvDataSource.kt` |
| **DONE-02** | **直播容错与卡顿恢复策略加固**：跨主机 302→403 快速重试；HTTP `401/403/404/410/605` 快速失败不盲目退避；陈旧 MIME 缓存回退；12 秒静默冻结看门狗；累计持续播放 30 秒重置恢复预算；`ERROR_CODE_BEHIND_LIVE_WINDOW` 直播边缘有界追赶（最多 3 次，0/400/1000ms 退避） | `v0.3.15` | `LiveSourcePolicy.kt`、`StreamPlayback.kt`、`PlayerActivity.kt` |
| **DONE-03** | **修复多线路末条超时与软解回退阶梯不可达**：新增 `LiveSourcePolicy.Attempts.hasUntriedAlternate`，多线路切到最后一条时不再 6s 提前中断，恢复 8s 硬解重建→软解回退阶梯（`ZapRebuildPolicy`）与 15s 单线宽限 | `v0.3.16` | `LiveSourcePolicy.kt`、`PlayerActivity.kt`、`StreamPlayback.kt` |
| **DONE-04** | **RFC 2326 RTSP MP2T 客户端与回退完善**（GitHub Issue #3）：完整 RTSP TCP 交错 / UDP 传输实现；每次请求按 `(method, uri)` 动态重算 Digest 认证；修复 `openUdpPair()` 重试循环与非 461 错误提前终止及 UDP 模式下排空 TCP 响应；`RtspElementaryFallbackException` 零退避立即回退至 `RtspMediaSource` 并重置启动超时；`M3uParser` / `SourceLatencyProber` 补齐 `rtsps://` 白名单 | `v0.3.15` + `v0.3.16` | `RtspProtocol.kt`、`RtspTsDataSource.kt`、`StreamPlayback.kt`、`M3uParser.kt` |
| **DONE-05** | **回看与时移完整闭环**：扩展回看模板（`CatchupHelper`）、无 EPG 按小时回看兜底、信息卡一键时移、550ms 防抖服务端 `?playseek=` 定位；修复防抖拖播抢占多线路换台（接入 `PlaybackIntent` 票据并在切台/切源/`ON_STOP` 取消）、动态时移 `effectiveEndMs`（修复超 1 分钟后快进踢回直播）、ISO-8601 `'T'`/`'Z'` 转义、`catchup-days="0"` 禁用回看保留 | `v0.3.15` + `v0.3.16` | `CatchupHelper.kt`、`PlayerActivity.kt`、`M3uParser.kt`、`m3u.rs` |
| **DONE-06** | **双栈 IPv6 黑洞回退与组播/播放器初始化修复**：3 秒连接超时、IPv4/IPv6 地址交错、5 分钟 IPv6 不可达惩罚（修复取消的竞速/换台探针误罚 IPv6）；RTP/UDP 环形缓冲按 188 字节对齐并修复 `ff*` 单播域名误判；ExoPlayer 初始监听状态回填与 `ChannelSwitchLoading` 挂载即检；`Metrics.dispose()` 清理协程与可取消 prebuffer 任务 | `v0.3.15` + `v0.3.16` | `NetUtil.kt`、`RtpMulticastDataSource.kt`、`PlayerActivity.kt`、`ChannelSwitchLoading.kt`、`StreamPlayback.kt` |

### 2.2 播放列表、XMLTV、EPG 与多源交互体验

| 编号 | 已落地能力 / 修复项 | 发布版本 | 核心落点 |
|---|---|---|---|
| **DONE-07** | **GitHub / Gitee / GitLab 网页链接自动转 Raw 订阅**：`https://github.com/.../blob/...` 等预览页 URL 自动规范化为直链 raw 下载，解决输入仓库浏览地址报「未找到有效频道信息」 | `v0.3.16` | `PlaylistDownload.kt` |
| **DONE-08** | **DIYP / TVBox `.txt` 播放列表与 M3U 容错解析**：Rust 解析层支持 `#genre#` 分组、`台名,URL#URL2` 多线路与 `$标签` 剥离，统一大小写不敏感的指令/属性键与单 `r` `http-referer`；`HttpStreamAddress` 修复 `;` 截断标准 UA/多 Cookie 与 `URLDecoder` 把 `+` 变空格问题 | `v0.3.16` | `crates/iqtvlite-core/src/parse/m3u.rs`、`HttpStreamAddress.kt` |
| **DONE-09** | **TiviMate 式无感多源浏览切换**：新增 `SourcePlaylistCache` LRU 内存缓存与首帧后后台静默预热；频道抽屉左侧切换源时 **0ms 瞬时浏览目标源频道、不中断当前播放、不强制跳回 0 号频道、有效 EPG 一致时不清空 EPG**，用户选中目标频道确认播放时才原子激活活动源；同时修复 `updateSnapshot` 切组/切源焦点错读新列表下标的问题 | `v0.3.16` | `SourcePlaylistCache.kt`、`PlayerActivity.kt`、`NativeChannelDrawerView.kt` |
| **DONE-10** | **聚焦 EPG 与长名称跑马灯滚动**：原生频道抽屉聚焦行启用 `PerfPolicy.EPG_MARQUEE_ITERATIONS = 2` 有界跑马灯并干净触发选中重播，解决长节目名/频道名被省略号截断无法看全的问题 | `v0.3.16` | `NativeChannelDrawerView.kt` |
| **DONE-11** | **XMLTV 实体与 EPG 准确度/并发修复**：修复 `quick-xml 0.42` `Event::GeneralRef` 导致 `&amp;`/`&quot;`/`&#39;` 被删除的问题与 `guide.rs` 无符号减法保护；修复 `EpgNormalize` 误删「新闻/财经/体育/少儿」导致北京/广东系地方台折叠覆盖；`EpgSqlStore` 开启 SQLite **WAL 并发读写**并支持冷启显示已缓存备用 EPG；共享 `EpgChannelIndex`；后台 EPG 刷新正确透传 `CancellationException` | `v0.3.15` + `v0.3.16` | `xmltv.rs`、`guide.rs`、`EpgNormalize.kt`、`EpgSqlStore.kt`、`EpgChannelIndex.kt`、`BackgroundSourceUpdater.kt` |
| **DONE-12** | **遥控器、台标、偏好与兼容性卫生**：修复抽屉 `MENU` 收藏不可达、多线路收藏状态分裂与星标不刷新；修复长按 `BACK` 被 `ACTION_DOWN` 吞掉；升级自动合并新增 `RemoteAction`；修复 `LogoLoader` 取消误拉黑台标 10 分钟与主线程删文件；同步化 `RecentChannelsCache`；重置设置保留语言、恢复备份推进 `sourceVersion`、修改缓冲档位下次换台生效；`AndroidManifest` 补 `android.hardware.wifi required="false"` 兼容纯网口盒子；Legacy 网页 DOM `textContent` 防特殊字符破坏按钮 & 台标 2 MiB 流式上限 | `v0.3.15` + `v0.3.16` | `PlayerActivity.kt`、`NativeChannelDrawerView.kt`、`RemoteBindings.kt`、`LogoLoader.kt`、`RecentChannelsCache.kt`、`Prefs.kt`、`AndroidManifest.xml`、`LegacyLanServer.java`、`LegacyLogoLoader.java` |
| **DONE-13** | **假需求清理回退与工作区依赖减负**：回退局域网访问限制与 Legacy 严格 TLS 校验（`49b54ee`）；清理 Rust `iqtvlite-capi` 冗余依赖（arm64 依赖树 88→46） | `v0.3.15` + `49b54ee` | `SourceConfigLanServer.kt`、`LegacyHttpClient.java`、`LegacyUpdater.java`、`Cargo.toml` |

### 2.3 当前线上基线质量（`v0.3.16` 实测验收记录）
- **自动化验证**：Rust `cargo test` **164/164** + `clippy -D warnings`；Android JVM 单测 **564/564** + Debug Lint **0 errors**；静态契约脚本、APK/DEX 校验脚本、Wiki 测试全绿；GitHub Actions 3 条工作流全绿。
- **双真机实测**：Android 14 Google TV 与 Android 9 ARMv7 机顶盒上 `androidTest` **14/14** 全过；R8 混淆验证包端到端测试覆盖 RTSP 播放、GitHub `/blob/` 规范化、DIYP `.txt`、聚焦跑马灯、无感切源、多线路故障转移、RTSP Digest、长稳播放（Android 9 稳定 PSS ≈ 57 MiB，0 Fatal）。
- **包体积**：`IQTV-Lite-v0.3.16.apk` = **9.24 MB**（9,241,088 bytes，双 ABI `arm64-v8a` + `armeabi-v7a`）。

---

## 三、待评估开发需求清单（尚未实现，按板块与优先级分级）

> 下面共梳理 **24 项结构化需求（REQ）**，包含用户最新提出的 **4 项高优产品体验优化（板块 0）**，以及代码深度审查梳理的 **20 项工程与架构迭代（板块 A~D）**。每一项均独立可评估、可单独勾选排期。

---

### 板块 0：用户最新提出的高优产品体验优化（`REQ-U-01` ~ `REQ-U-04`，建议最高优落地）

#### `REQ-U-01` [P0] 回看/时移拖拽进度条实时显示具体播放时间戳
- **优先级**：P0（用户体验痛点）｜ **建议版本**：`v0.3.17`（最优先）｜ **工作量**：XS（0.5 天）｜ **风险**：极低
- **现状问题与源码锚点**：
  - `InfoCardPolicy.kt:386-401` 与 `ChannelInfoBanner.kt:411-458`：回看/时移模式下，进度条右上角 `info_card_program_time` 仅静态展示节目起止时段（如 `18:00–19:00`），**不显示当前播放/拖拽的具体时间点**；用户按遥控器左右键快进/快退时只能看细进度条长度凭感觉盲猜，不知道落在了几分几秒。
- **产品与技术开发要求**：
  - **展示位置与格式**：在底部信息卡进度条右上角、原节目时段 `HH:mm–HH:mm` **正前方**，增加当前回看/时移具体时钟时间戳（精确到秒 `HH:mm:ss`），格式如 **`18:24:30 · 18:00–19:00`**（时间点与时段间视觉区分：当前时间戳用高对比主色/亮色，时段用次级灰白）。
  - **实时联动**：按遥控器左/右键拖拽进退时（`PlayerActivity.kt:2608-2665` `handleCatchupSeek` 已同步更新 `catchupPositionMs` 并点亮 `seekOverlayVisible`），右上角 `HH:mm:ss` 必须随每次按键**零延迟即时跳变**（不等 550ms 防抖服务端请求返回），正常播放期间随播放进度每秒平滑更新。
  - **时移兼容**：时移模式（`req.isTimeshift == true`）同步生效，按 `clamp(startMillis + catchupPositionMs, startMillis, effectiveEndMillis)` 渲染真实时钟时间，与左侧 `(-mm:ss)` 落后直播时长互补。
  - **契约约束**：`InfoCardPolicy.kt` 保持纯 Kotlin（无 Android/Compose 依赖），保留旧 `programTimeLine(...)` 重载避免破坏既有单测，遵守 `scripts/check_info_card.py`（不新增禁用修饰符、保留 `info_card_program_time` testTag）。
- **验收标准**：
  - 新增 `InfoCardPolicyTest` 覆盖回看首/中/尾、跨零点节目、时移动态 `effectiveEndMillis` 时间戳格式。
  - 实机进入 CCTV2 等回看节目，连续按左右快进/快退，进度条右上角 `HH:mm:ss` 在时段前实时刷新且与实际落点一致。

#### `REQ-U-02` [P0] 无节目单频道占位名称改为中立的「精彩节目」（消除未来节目误标「回看」）
- **优先级**：P0（逻辑正确性）｜ **建议版本**：`v0.3.17`（最优先）｜ **工作量**：XS（0.25 天）｜ **风险**：极低
- **现状问题与源码锚点**：
  - `CatchupHelper.kt:107-131`：无 EPG 但支持回看的频道会生成当日 24 个整点占位项，标题硬编码为 `"$label 整点回看"` / `"$label Hourly Archive"`（`L117`）。由于包含当前正在播出的时段以及**尚未开播的未来整点时段**，列表里未来节目也全部显示为「`20:00 整点回看`」，明显违背时间逻辑；且 `NativeChannelDrawerView.kt:1859-1875` `ProgramsAdapter` 每一行顶部本就已展示时间段（`15:00 - 16:00`）和精确状态角标（过去显示 `回看`、当前显示 `正在播出`、未来无角标），标题再重复时间与「回看」既冗余又错误。
  - `NativeChannelDrawerView.kt:1294-1295`：副标题显示 `"$dateLabel · 按小时回看"`（`Hourly Archive`），对当日未来时段同样不严谨。
- **产品与技术开发要求**：
  - `CatchupHelper.generateHourlyFallbackPrograms`（`CatchupHelper.kt:117`）将占位节目名统一改为中立文案：**中文 `"精彩节目"` / 英文 `"Featured Program"`**（不再拼 `"整点回看"` 或重复前置 `$label`，由行首时间段与右侧状态角标分别表达时段和是否可回看）。
  - `NativeChannelDrawerView.kt:1294-1295` 副标题改为中立表述（如 `"$dateLabel · 默认节目表"` / `"$dateLabel · Default Schedule"` 或直接 `"$dateLabel"`）。
  - 保持历史已结束时段点击可正常发起按小时回看、当前时段点击回直播、未来时段不可点回看的既有交互不变。
- **验收标准**：
  - 更新并扩展 `CatchupHelperTest` 校验中/英文占位标题为 `"精彩节目"` / `"Featured Program"` 且不含 `"回看"` 字样。
  - 实机查看无 EPG 但支持回看的频道：过去整点显示 `时段 + [回看] + 精彩节目`，当前整点显示 `时段 + [正在播出] + 精彩节目`，未来整点显示 `时段 + 精彩节目`（无回看字样）。

#### `REQ-U-03` [P0] 单一节目源详情页新增「更新此节目列表」按钮（并校准「更新所有节目列表」语义）
- **优先级**：P0（高频管理刚需）｜ **建议版本**：`v0.3.17`（最优先）｜ **工作量**：S–M（0.5–1 天）｜ **风险**：低
- **现状问题与源码锚点**：
  - `SettingsDrawer.kt:1750-1824`（`SettingsSourceDetailView`）：单个播放源详情页只有「切换为此源 / 显示隐藏 / 手动编辑 / 扫码编辑 / 删除」，**缺少单独更新当前选中播放源的手动按钮**。
  - 顺带核查发现：`SettingsDrawer.kt:2763` 一级列表页的 `立即更新所有节目列表`（`settings_refresh_playlist`）实际调用 `AutoUpdateScheduler.refreshNow` → `BackgroundSourceUpdater.refreshPlaylistUrgent`（`AutoUpdateScheduler.kt:125`、`BackgroundSourceUpdater.kt:26-38`），**当前只刷新了活动源一个，并未真正刷新所有远程源**。
- **产品与技术开发要求**：
  - **单源手动更新入口**：在 `SettingsSourceDetailView` 中增加 **「更新此节目列表 / Update This Playlist」** 操作行（置于「在选台列表显示」下方、「手动编辑」上方；对 `local://` 本地导入无远程 URL 的源隐藏或置灰提示「本地文件不支持在线更新」）。
  - **单源刷新执行逻辑**（在 `BackgroundSourceUpdater` 新增 `refreshSingleSource(context, source)`）：
    1. 使用该源自身的 `source.url` + `source.userAgent` + 全局 UA/自定义头通过 `PlaylistDownload.fetch` 下载（自动支持 GitHub/Gitee/GitLab `/blob/` 规范化与 M3U/TXT 解析）。
    2. 校验解析到 ≥1 个有效频道后，写入该源对应的 `PlaylistCache` 并刷新 `SourcePlaylistCache` 内存缓存（确保频道抽屉无感浏览立即可见最新频道）。
    3. 若该源为**当前正在使用的活动源**：走 `SourceStore.commitBackground` 并 emit `_playlistUpdated`，平滑更新当前频道列表与探测到的 EPG，**不中断正在播放的视频**。
    4. 若该源为**非活动源**：仅更新其本地缓存与 `SourcePlaylistCache`，**不切走当前活动源、不打断当前播放**。
    5. 电视端 Toast 明确提示状态：`正在更新「源名」…` → `「源名」已更新（共 N 个频道）` / `「源名」更新失败`。
  - **同步校准「立即更新所有节目列表」**（可选一并修复）：使其真正遍历所有远程源（活动源热更新 + 非活动源静默更新缓存与 `SourcePlaylistCache`），汇总提示如 `已更新 3/3 个节目列表`。
  - **防重入**：同一源更新进行中时防连点重复发请求；遵守 `scripts/check_settings_ia.py` 现有 tag 契约。
- **验收标准**：
  - 新增单测覆盖「刷新活动源 / 刷新非活动源不切当前源 / 刷新本地源跳过 / 刷新失败保留旧缓存」。
  - 实机在多源环境下分别对「非活动源」和「活动源」点击「更新此节目列表」，验证缓存更新、抽屉无感切源即时生效且电视播放零中断。

#### `REQ-U-04` [P0] WebUI 局域网服务随 App 默认后台常驻运行（QR 页退化为纯访问向导 + 手机遥控/电脑调试）
- **优先级**：P0（核心交互架构升级）｜ **建议版本**：`v0.3.17`（最优先）｜ **工作量**：M（1.5–2 天）｜ **风险**：中（需处理多 Activity 生命周期、端口稳定复用与网络变化）
- **现状问题与源码锚点**：
  - `SettingsDrawer.kt:1846-1893`（`SettingsWebQrView`）与 `MainActivity.kt:253-269`：目前 `SourceConfigLanServer` 生命周期硬绑在二维码页面 `DisposableEffect` 内，退出设置二维码页立即 `server.stop()`。用户无法一边全屏看电视、一边用手机遥控换台/调设置或用电脑拉取 `/api/diag` 调试。
  - 同时，`SourceConfigLanServer.kt` 目前仅有配源、设置、诊断和 `/api/play`（点播指定频道 URL），尚缺手机端常用**虚拟遥控器控制接口**（如上下换台、方向/OK/返回、暂停/播放、打开抽屉/信息卡、静音/音量等）。
- **产品与技术开发要求**：
  - **进程级常驻管理器（`LanWebServerManager` 单例）**：
    1. **启动时机**：App 进入前台运行（`MainActivity` 首次配源页 或 `PlayerActivity` 播放页启动时）自动在后台 IO 线程确保服务运行（顺带消除 `MainActivity.kt:253` 主线程同步起服阻塞）。
    2. **无缝跨页与回调热切换**：`MainActivity → PlayerActivity` 切换或打开/关闭设置抽屉期间，**HTTP 端口持续存活不中断**；仅将当前活跃界面的操作代理（`onPush`、`onSwitchAndPlay`、`onPlayChannelUrl`、`onStateChanged`、遥控指令回调）热绑定到单例上。
    3. **二维码页角色重塑**：设置内的「扫码网页配置」页改为纯访问向导——直接读取 `LanWebServerManager` 当前运行状态与 URL 生成二维码（零延迟展示），显示「后台持续运行中」状态提示；**关闭设置/退出二维码页绝不停止 WebUI 服务**。
    4. **可选总开关（默认开启）**：在二维码向导页或通用设置内提供一个轻量的「后台局域网控制（WebUI）」开关（**默认 ON**），允许极少数不需要常驻端口的用户手动关闭，但不改变默认即开的体验；始终坚守 **RED-01**（`Access-Control-Allow-Origin: *`，无鉴权/无同源拦截）。
    5. **后台保活边界（待评估确认）**：
       - **方案 A（推荐，零权限打扰）**：App 处于前台（含看电视、开抽屉/设置、应用内双画面、系统 PiP 小窗）时全程持续运行；仅在 App 完全退后台/进程结束时按系统生命周期释放，切回前台自动秒恢复同一固定端口（`reuseAddress = true`，优先 `18080`）。
       - **方案 B（全天候后台）**：注册 Android `ForegroundService`（常驻通知），连退回电视桌面也不断连（但 Android 14+ 需声明前台服务类型且可能弹通知）。
  - **手机遥控器 & 电脑 Debug 增强（配合常驻 WebUI）**：
    - 在 `SourceConfigLanServer` 增加 `POST /api/control`（遥控动作：`ch_up`、`ch_down`、`play_pause`、`toggle_mute`、`vol_up`、`vol_down`、`back_live`、`open_drawer`、`open_info`、`key_up/down/left/right/ok/back` 等，不依赖遮挡屏幕的设置页即可直接驱动播放页）并扩展 `GET /api/state` / `GET /api/diag` 返回当前在播频道名、源名、回看状态、实时分辨率/帧率/码率。
    - 在 `SourceConfigWebPage.kt` 增加轻量的「遥控器」Tab/面板与实时播放状态栏，手机浏览器打开即当遥控器用，电脑浏览器打开即可实时看诊断信息。
  - **Legacy 协同说明**：若同时排期 `v0.3.10-legacy`，可评估是否同步将 `LegacyPlayerActivity` 的 `inlineLanServer` 改为同款前台常驻模式（可复用 `REQ-L-05` 的启停线程安全改造）。
- **验收标准**：
  - App 启动进入直播全屏后，**无需打开设置页**，电脑/手机直接访问 `http://<TV-IP>:18080/`（验证包 `28081`）即可秒开 WebUI、读取 `/api/diag` 与 `/api/state`、手机遥控切台/调设置、边看电视零遮挡。
  - 反复进出「设置 → 扫码网页配置」二维码页，端口不变、手机已有网页连接不断开；开关后台 WebUI 开关能干净启停不泄漏端口。

---

### 板块 A：主版遗留 P1/P2 真实缺陷修补（建议优先纳入 `v0.3.17`）

#### `REQ-M1-01` 音频延迟/增益修复与缓冲参数防崩溃
- **优先级**：P1 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：S（0.5 天）｜ **风险**：低
- **现状问题与锚点**：
  1. `AudioSyncBoostProcessor.kt:247-256, 285-323` 与 `PlayerActivity.kt:3615-3644`：`updateConfig()` 在主线程读取播放线程写入的非 volatile `inputAudioFormat`；回看/时移模式下跳过 flush 导致调延迟与 150% 增益完全无效；非 seekable 直播流（HTTP-TS/FLV/RTP/RTSP）调用 `seekToDefaultPosition()` 不冲刷 `AudioTrack`，连续调节 `+200ms → +250ms` 会累加到 `+450ms`，归零后旧延迟残留。
  2. `PerfTuning.kt:48-86`：`MIN_BUFFER_RANGE` 允许到 `8000ms`，但默认 `maxBufferMs` 仅 `6000ms`，若单独设置 `iqtv_min_buffer_ms=7000` 会违反 `max >= min` 断言导致 `DefaultLoadControl` 初始化崩溃。
- **开发要求**：
  - 将音频配置改为不可变快照原子发布，延迟变化改为增量/真实 AudioSink 重建，回看/时移模式同步生效。
  - `PerfTuning.maxBufferMs()` 强制 `maxOf(parsedMax, minBufferMs(context))`。
- **验收标准**：
  - 直播（HLS + 非 seekable TS/FLV）与回看/时移下切换 `0ms → +200ms → +250ms → 0ms` 与 `100% → 150%` 均准确生效且不累加；新增 JVM 单测验证 `PerfTuning` 极值不崩。

#### `REQ-M1-02` 多源目录写入原子化与 LAN WebUI 一致性修复
- **优先级**：P1 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：M（1–1.5 天）｜ **风险**：中（需严格保持局域网无访问限制红线 RED-01）
- **现状问题与锚点**：
  1. `SourceConfigLanServer.kt:135, 397, 405, 428`、`PlayerActivity.kt:3262, 3328`、`Prefs.persistDetectedEpgForActiveSource`（`Prefs.kt:458-470`）绕过 `SourceRepository.mutex` 直接写 `SharedPreferences`，并发编辑/自动探测可能丢更新或与后台刷新竞态。
  2. `SourceConfigLanServer.kt:423-437`：`handleSourcesDelete` 删除当前活动源时未同步清理 `KEY_ACTIVE_SOURCE_ID` / `KEY_LIVE_SOURCE`，若随后异步切到备源失败或进程被杀，重启后指向悬空已删源。
  3. `SourceConfigLanServer.kt:471-482` + `SettingsDrawer.kt:1859-1861` + `PlayerActivity.kt:3823-3840`：手机上传文件时先 `activate + onSourceChanged`，又回调 `onSwitchAndPlay` 触发二次读取、二次解析、二次激活和二次 EPG 刷新；且 `onWebPushSource(src.url, src.epgUrl)` 丢弃 `src.id` 与 `src.userAgent`，同 URL 多源时串源。
  4. `SourceConfigLanServer.kt:605-629`：`parsePayload` 读取非 `{` 开头的表单体耗尽 `inputStream` 后又调 `session.parseBody()` 读空流。
  5. `MainActivity.kt:142, 175`、`SourceConfigLanServer.kt:127, 346, 365, 453, 461`、`PlayerActivity.kt:2802-2807, 3829`：未传 `existingIds` 防 32-bit hash 碰撞；新建空 EPG 源误继承上一个源的 `Prefs.getEpgSource()`；切回已缓存远端源未通知 `AutoUpdateScheduler` 评估后台保鲜。
- **开发要求**：
  - 将所有源目录增删改、激活、EPG 自动写回统一收敛到 `SourceRepository.mutex` 下的原子方法。
  - 删除当前源时先原子切换/清空活动源再异步拉流；LAN 上传走单次激活并按 `sourceId`（含 UA）传递回调；修复 `parsePayload` 流复用；所有 `newId()` 传入 `existingIds`；新建空 EPG 源仅使用该源自带 `x-tvg-url` 或默认回退，不跨源继承。
  - **不做**：严禁改动 `Access-Control-Allow-Origin: *` 或增加任何局域网访问限制。
- **验收标准**：
  - 新增并发单测覆盖「A→B→A 切换、删除当前源后强杀重启、LAN 上传单次解析、同 URL 不同 UA 源切换、非 JSON 表单提交」全部通过；实机验证手机推送/上传/删除源无重复刷新且不串源。

#### `REQ-M1-03` `PlayerActivity` 状态同步补齐、单调时钟与冷启偏好一致
- **优先级**：P1 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：S（0.5 天）｜ **风险**：低
- **现状问题与锚点**：
  1. `PlayerActivity.kt:3719-3766`（`onWebStateSynced`）漏同步 8 个状态（`logoPrefetchEnabled`、`logoLoadEnabled`、`autoCheckUpdate`、`zapPreconnectEnabled`、`multicastPrewarmEnabled`、`jingcaiExperiment`、`videoAspectMode`、`perfHudEnabled`），导致手机端改台标开关后电视设置抽屉显示陈旧状态。
  2. `PlayerActivity.kt:3767-3822`（`onResetAllSettings`）漏重置 `perfHudEnabled`，且解码/直通设置恢复默认后未重建播放器。
  3. `PlayerActivity.kt:1529` 每次 `ON_RESUME` 调用 `onBindingsChanged` 无条件回写 `remoteBindings` 到磁盘。
  4. `PlayerActivity.kt:324, 340, 1179` 抽屉自动关闭、信息卡隐藏与睡眠定时器使用墙钟 `System.currentTimeMillis()`，冷启 NTP 对时跳变会误触发。
  5. `LanguageSelectActivity.kt:75-92` 选完语言进入播放页时未读取 `Prefs.isResumeLastChannel()`。
- **开发要求**：
  - 补齐 `onWebStateSynced` 与 `onResetAllSettings` 全部遗漏项，必要时触发播放器重建；去掉 `ON_RESUME` 无意义的 `remoteBindings` 磁盘回写；3 处计时器改为单调时钟 `SystemClock.elapsedRealtime()`；对齐 `LanguageSelectActivity` 续播策略。
- **验收标准**：
  - 手机端切换任意开关后电视设置页即时同步；重置设置后 HUD 关闭且解码配置即时生效；NTP 改系统时间不误触发睡眠定时或关闭浮层。

#### `REQ-M1-04` 频道抽屉、设置抽屉与搜索弹窗焦点交互细节修复
- **优先级**：P1 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：M（1 天）｜ **风险**：低
- **现状问题与锚点**：
  1. `NativeChannelDrawerView.kt:560-562, 1187-1265`：后台 EPG 刷新完成时，若用户正在浏览历史日期或某个节目，强行重置 `selectedDate` 回今天并把焦点跳回直播项。
  2. `NativeChannelDrawerView.kt:673`：`jumpToPlayingChannel()` 漏调 `listener?.onFocusedChannelChanged(...)`；`L365-373` `onDetachedFromWindow` 永久取消协程 `scope` 未在 `onAttachedToWindow` 重建；`PlayerActivity.kt:2937-2955` 同步 `updateSnapshot` 的 `LaunchedEffect` 漏了 `selectedDrawerChannelKey` 和 `epgSourceConfigured` 键。
  3. `SettingsDrawer.kt:360-374`：`rootSummaries` `remember` 漏 5 个依赖键（`homePipEnabled`、`sources`、`epgRetentionDays`、`uiTransparencyPct`、`rebuildOn4kZap`），改完后一级摘要不刷新。
  4. `SettingsDrawer.kt:300, 326-333, 427-452, 1508-1520`：30+ 个 Picker 共用同一个 `pickerScroll` 且始终聚焦第 0 项而非当前已选值；手动分组排序按索引绑 `FocusRequester`，移动分组后焦点掉到被交换的邻居项上。
  5. `ChannelSearchDialog.kt:386-424`：焦点在结果列表时按遥控数字/退格键将结果缩减到 0 条，列表移除后界面失去焦点。
- **开发要求**：
  - 当用户停留在 `Programs`/`Dates` 列时，后台 EPG 更新仅静默更新数据、保持当前日期与节目锚点；补发聚焦回调、可恢复 `scope` 与缺失同步键。
  - 补全 `rootSummaries` 键；按 `pickerId` 隔离滚动并默认聚焦当前选中值；手动分组排序改为按组名绑定焦点；搜索结果归零时自动将焦点归还虚拟键盘。
- **验收标准**：
  - 实机遥控验证：翻看历史回看日时触发 EPG 刷新焦点不跳；打开任意设置项 Picker 直接高亮当前值；连续按 `←/→` 调整分组顺序焦点始终跟随同一分组；搜索删字归零后按方向键可继续输入不失焦。

#### `REQ-M1-05` EPG 单飞合并、SQLite 跨界清理与别名匹配精度加固
- **优先级**：P1 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：M（1 天）｜ **风险**：低
- **现状问题与锚点**：
  1. `EpgRepository.kt:41-47`：`inFlight` 仅按 `source` 键合并，手动 `forceRefresh = true` 若撞上正在跑本地迁移的 `forceRefresh = false` 任务会被合并，未实际发起网络刷新。
  2. `EpgSqlStore.kt:95, 111-126`：同源刷新 `DELETE FROM programs WHERE channel_id = ? AND start_ms >= ?` 不清理跨越 `minStart` 边界的旧节目（造成重叠行）；`DELETE FROM aliases` 会把仅存在于保留历史回看日的频道别名抹掉。
  3. `EpgChannelIndex.kt:26-43` & `XmlTvParser.kt:14-21`：未剥离 `@HD`/`@SD` 后缀（与 `ChannelGrouper` 不一致），且未把规范化后的 `<channel id>` 编入别名索引，导致非 CCTV 频道出现大小写或 `@画质` 失配。
  4. `crates/iqtvlite-capi/src/guide.rs:53-56`：100,000 条节目硬上限会直接报错截断 600 台 × 7 天的常规大型中文 XMLTV 源。
- **开发要求**：
  - `inFlight` 区分强制网络刷新与缓存优先任务（或强制刷新等待后独立请求）。
  - 同源刷新改为删除 `end_ms > minStart` 的重叠行，且仅覆盖新导入频道的别名、保留仍有历史节目的旧频道别名。
  - `EpgChannelIndex` 与 `XmlTvParser` 补齐 `@...` 剥离与规范化 `<channel id>` 索引。
  - 将 `epgRetentionDays` 时间窗口传入 Rust 解析层，在解析阶段提前丢弃窗口外节目再计数（彻底解除 10 万条误杀）。
- **验收标准**：
  - 补充 JVM + Rust 单测：测试跨界节目无重叠、`tvg-id="BTV1@HD"` 精准命中、15 万条含 14 天历史的 XMLTV 按 3 天保留窗口成功导入且零报错。

#### `REQ-M1-06` 播放引擎与网络层遗留并发/体验隐患修复
- **优先级**：P1/P2 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：M（1.5 天）｜ **风险**：中
- **现状问题与锚点**：
  1. **并发与内存泄漏（`StreamPlayback.kt:37-48, 417-450, 841-934`, `PlaybackDiagCenter.kt:140-164`）**：`JingcaiTsPipeline` 与 2MB `probeBuf` 在 HLS/DASH 多并发 Loader 下共享同一实例存在越界/花屏风险；`WeakHashMap<ExoPlayer, Metrics>` 值强引用键导致未显式 `release` 时永不 GC；切台未清零 `Metrics.loaderBytes` / `PlaybackDiagCenter` 解码器名；Release 关闭实验开关时实时字节统计为 0。
  2. **DoH 串行慢查询（`DohDns.kt:217-240`）**：`AAAA` 与 `A` 串行发请求（最长 5s），且前者超时直接丢弃后者。
  3. **RTSP 阻塞不可中断（`RtspTsDataSource.kt:300, 329, 384, 533`）**：切离死流时 `Socket.connect/read` 不响应 `Thread.interrupt()` 阻塞 8–10s，且 `TEARDOWN` 无写超时。
  4. **DNS / IPv6 惩罚旁路（`RtspTsDataSource.kt:375`、`RtpMulticastDataSource.kt:820`、`SourceLatencyProber.kt:78,93`、`ZapPreconnect.kt:90`）**：直调 `InetAddress.getAllByName` 绕过 DoH 与 IPv6 黑洞惩罚。
  5. **预热竞态（`MulticastPrewarm.kt:35-36, 142-148`, `ZapPreconnect.kt:35-36, 112-116`）**：`cancel()` 先关 socket 致 `leaveMulticastInterfaces()` 无法发 IGMP Leave，且与新任务竞态改写 `running`。
  6. **帧率匹配 25Hz vs 50Hz（`FrameRateMatcher.kt:41-44`）**：25fps 直播优先选 25Hz 而非 50Hz，拖慢 TV 抽屉 UI 动画。
  7. **画中画同台重复拉流（`PlayerActivity.kt:2178-2215`）**：开画中画立刻对同一正在播的频道开第二条连接，易触发单连接账号 `max_connections=1` 403 或抢占单播 UDP 端口。
- **开发要求**：
  - `JingcaiTsPipeline` 改为按 DataSource 独立实例化；`WeakHashMap` 改为显式生命周期表或 `WeakReference<ExoPlayer>`；切台清零全部诊断计数；提供轻量只读字节计数供 Release 诊断页使用。
  - `DohDns` 并行发起 `A` + `AAAA` 查询，任一成功即返回。
  - `RtspTsDataSource` 在 `close()` 主动关闭底层 Socket 打断阻塞读，并为 `TEARDOWN` 设置短超时（如 1s）；非 HTTP 路径统一走 `NetUtil.dualStackDns`。
  - 修复 `MulticastPrewarm`/`ZapPreconnect` 取消序，先 Leave 再 Close。
  - `FrameRateMatcher` 在 25/30fps 时优先匹配 2× 倍频（50/60Hz）再降级 1×。
  - 画中画进入时默认选择「上一个/相邻不同频道」或先弹选台，避免对同一单连接 URL 重复拉流。
- **验收标准**：
  - 新增 `DohDns` 并行、`FrameRateMatcher` 25fps→50Hz、`PlaybackDiagCenter` 切台清零单测；真机测死 RTSP 切台 < 1s 退出、单连接源开 PiP 不触发 403。

---

### 板块 B：Legacy（Android 4.2–6.0）稳定性、防 OOM 与体验升级（候选版本：`v0.3.10-legacy`）

> 严格遵守 **RED-01 / RED-02**：不收紧任何 TLS 证书/主机名校验，不增加局域网访问限制。

#### `REQ-L-01` [P0] Legacy 自更新 API 17–23 安装失败与旧包永久残留修复
- **优先级**：P0 ｜ **建议版本**：`v0.3.10-legacy` ｜ **工作量**：XS（0.25 天）｜ **风险**：极低
- **现状问题与锚点**：`LegacyUpdater.java:209-266` 创建 `cache/updates/` 默认权限 `0700` 无 `o+x`，API 17–23 系统安装器通过 `file://` 报 `EACCES`「解析安装包时出现问题」；失败不删 `.tmp` 且不校验空文件；`LegacySplashActivity.java:47-59` 扫描根目录 `update_*.apk`，与实际路径 `cache/updates/iqtvlite-legacy-update.apk` 不匹配。
- **开发要求**：
  - 对 `cacheDir` 与 `cache/updates/` 设置 `setExecutable(true, false)`（及目录可读），下载校验有效字节与 ZIP 魔数 `PK`，异常时删除 `.tmp`。
  - 对齐 `LegacySplashActivity.cleanOldApkFiles()` 清理 `cache/updates/` 下全部历史 `.apk` / `.tmp`。
- **验收标准**：补充 `LegacyUpdater` 单元测试验证目录权限、失败清理与启动清理；Android 4.2–6.0 实机/模拟器完成一次完整在线更新安装无解析包错误。

#### `REQ-L-02` [P0] `LegacyStreamProxy` 稳定性与 HLS 兼容性重构
- **优先级**：P0 ｜ **建议版本**：`v0.3.10-legacy` ｜ **工作量**：M（1.5 天）｜ **风险**：中
- **现状问题与锚点**：`LegacyStreamProxy.java:29-232`、`LegacyPlayerActivity.java:2800-2804`：
  1. 256 条 LRU 无 URL 去重，长 HLS/DVR（>256 分片）重写未返回就逐出前段，且分片注册会逐出根 `.m3u8` token 致直播中途 404。
  2. `.php` 无后缀 HLS 清单不被重写，且未把上游 `Set-Cookie` 传给子分片致带签 CDN 403；代理链接缺 `.m3u8`/`.ts` 后缀导致部分 Amlogic/Rockchip ROM 无法识别格式；`URI_ATTR_PATTERN` 仅认大写双引号。
  3. 首次代理在主线程绑定端口、无 `stop()` 方法、快速切台不取消旧上游 OkHttp 请求；`http://` 清单内嵌 `https://` 子分片绕过代理在老 OpenSSL 下必挂。
- **开发要求**：
  - 分离「清单映射」与「分片映射」，按 `(url, headers)` 去重并扩容至合理上限（如清单 256 + 分片 1024），保护活跃清单不被分片逐出。
  - 支持对非二进制响应前段嗅探 `#EXTM3U` 触发重写；支持大小写/单引号 `URI=`；将上游 `Set-Cookie` 合并到子请求头；代理路径附 `.m3u8` / `.ts` 后缀提示；对带自定义头或含 `https://` 跳转的 `http://` HLS 也走本地代理。
  - 将代理绑定移出主线程，提供 `stop()`，并用有界线程池与活动 `Call` 登记在切台时取消废弃上游请求。
- **验收标准**：新增 `LegacyStreamProxyTest` 覆盖 >300 分片不 404、`.php` `#EXTM3U` 嗅探、`Set-Cookie` 透传、`.m3u8`/`.ts` 路径及 `stop()` 释放端口。

#### `REQ-L-03` [P0] `MediaPlayer` 断流恢复、防 ANR、连接泄漏与 TLS 回退修复
- **优先级**：P0 ｜ **建议版本**：`v0.3.10-legacy` ｜ **工作量**：M（1.5 天）｜ **风险**：中
- **现状问题与锚点**：`LegacyPlayerActivity.java:277-284, 2395, 2737-2897, 3516`、`LegacySetupActivity.java:387`、`LegacyRedirectResolver.java:39-140`、`LegacyHttpClient.java:69-100`：
  1. 缺少 `OnCompletionListener` 与首帧/prepare 超时重试看门狗（12s 仅隐藏转圈），断流或黑屏后永久定格无提示。
  2. 主线程同步调 `MediaPlayer.stop()/release()` 在卡死流上阻塞 2–10s 触发 ANR；`onPause`/`onStop` 未停后台时钟/内联服务与释放音频焦点。
  3. `startMediaPlayer` `catch` 漏调 `fallbackToNextSourceOrFail()`；`onError` 无重定向时用 `"DIRECT_ERR"` 覆盖真实 `(what, extra)`；切备线提示立刻被 `"加载中…"` 冲掉。
  4. 3 处 `OkHttp Response` 未 `close()` 泄漏连接；手动源提交漏 `globalCustomHeaders`；非 ASCII 头值在 OkHttp 3.12 抛异常。
  5. `LegacyRedirectResolver` 对无后缀直链发 `GET` 耗尽一次性 token / 触发 `max_connections=1` 403，且每次换台开裸线程不取消旧请求、忽略 `rtsp://` 重定向。
  6. `LegacyHttpClient` 非 Conscrypt 回退时仍锁死 `TLS_1_2`，在 API 17–18 系统 OpenSSL 下异常。
- **开发要求**：
  - 补 `OnCompletionListener` 与代际首帧/prepare 看门狗（失败自动重试或切备线再报错）；`MediaPlayer.release()` 迁至单后台串行线程；补 `onPause`/`onStop` 与音频焦点管理。
  - 修复 `catch` 备线回退、保留真实错误码与切线提示；3 处 `Response` 加 `try/finally { close() }`；统一头清洗与全局头透传。
  - 优化 `LegacyRedirectResolver`：共享 `OkHttpClient`、切台取消前次调用、兼容非 HTTP 重定向，且不针对终态 200 直链重复消耗一次性拉流连接。
  - `LegacyHttpClient` 非 Conscrypt 回退放开 `TLS_1_2 / TLS_1_1 / TLS_1_0`（保持宽松证书信任，严守 RED-02）。
- **验收标准**：新增 `LegacyRedirectResolverTest` & `LegacyHttpClientTest`；老盒子实机验证模拟断流自动恢复、连续 20 次快切 0 ANR、单连接直链不 403。

#### `REQ-L-04` [P1] Legacy 512MB 低内存防 OOM 与主线程卡顿治理
- **优先级**：P1 ｜ **建议版本**：`v0.3.10-legacy` ｜ **工作量**：M（1.5 天）｜ **风险**：低
- **现状问题与锚点**：
  1. `LegacyEpgStore.java:164-357`：每条节目 new 2× `SimpleDateFormat`（25 万条 ≈ 50 万次分配）且全量常驻 Dalvik 堆；GZIP 2 字节检测可能只读 1 字节；强制 `InputStreamReader(UTF8)` 遇 BOM 易在 API 17–19 抛异常；拒收 `+08:00` 时区；TSV 未清洗 `\r`/`\t`。
  2. `brand_wordmark_white.png`（1290×860 ≈ 4.23 MB 堆）、`splash_mark.png`（1024×576 ≈ 2.25 MB 堆）与 `LegacyQr` 480px ARGB_8888 浪费 ~7.4 MB 宝贵 Dalvik 堆。
  3. `LegacyLogoLoader.java:37-281`：`inFlight` 竞态丢并发回调、非原子写产生半截文件、磁盘无上限、`failedUrls` 无过期且 `clearCache()` 不清、缺 `OutOfMemoryError` 保护、`shutdown()` 漏清 `mainHandler` 与 `memCache` 引发 Activity 泄漏。
  4. 冷启动、切源、打开抽屉、读取有效 EPG 均在主线程重复读盘并全量解析 M3U；`/api/upload` 三倍缓冲 JSON 字符串（5MB M3U 瞬时占 35–40MB 堆）。
- **开发要求**：
  - `LegacyEpgStore` 改为纯整数时间解析（0 `SimpleDateFormat` 分配）+ 仅保留当前播放列表匹配的频道 + 修复 GZIP 读满 2 字节、改 raw `InputSource`、支持 `+08:00` 与 TSV 转义。
  - 缩放 Legacy 图标/启动图与二维码（240px `RGB_565`），释放 ~7 MB 常驻堆。
  - 加固 `LegacyLogoLoader`（等待队列通知、`.tmp` 原子重命名、磁盘 16–32 MB 上限、10 分钟 TTL 失败缓存、捕获 `OutOfMemoryError`、安全 `shutdown()`）。
  - 消除冷启/切源/抽屉主线程重复解析，流式处理 `/api/upload`。
- **验收标准**：25 万条 XMLTV 解析分配降至零 `SimpleDateFormat` 且堆驻留仅含列表内频道；Legacy `brand_wordmark`/`splash_mark` 解码堆降 >80%；5MB M3U 上传在 64MB 堆不 OOM。

#### `REQ-L-05` [P1] Legacy M3U 解析、多源一致性与遥控器体验修复
- **优先级**：P1 ｜ **建议版本**：`v0.3.10-legacy` ｜ **工作量**：M（1.5 天）｜ **风险**：低
- **现状问题与锚点**：
  1. `LegacyM3uParser.java:22-340`：未去 UTF-8 BOM、`group-title` 跨频道泄漏、`lastIndexOf(',')` 截断含逗号台名、`[&;]` 拆碎 `Cookie`、`URLDecoder` 破坏 `+`、大小写敏感且缺 `$label` 剥离。
  2. `LegacyPrefs.java` / `LegacyLanServer.java` / `LegacySetupActivity.java` / `LegacyPlayerActivity.java`：删末源留僵尸 `legacy_playlist.m3u`、切新源残留旧 `KEY_EPG_URL`、刷新三次 `fsync` 写盘、`"local://legacy".equals(...)` 前缀判断失效、删当前源不通知播放、不缓存源切源后不自动起播、未过滤 `tun0`/`169.254` 网卡、`inlineLanServer` 启停竞态、后台线程读 `epgInput` 与缺 `isFinishing()` 保护、`info_ok_direct` 绕过重置。
  3. 遥控体验：搜索提示“拼音首字母”但仅支持 ASCII；收藏/最近按 `title` 键入致同名台冲突；搜索/最近点击在后台刷新后失效；`BACK` 未判 `repeatCount == 0` 轻长按误退；睡眠定时器用墙钟；`closeOverlays()` 未隐 `infoCard`；缺 `KEYCODE_NUMPAD_0..9`；分组收起焦点脱节；设置页底部键提示与实际相反。
- **开发要求**：
  - 同步主版解析规范修复 `LegacyM3uParser`；修补上述全部多源/持久化/线程安全问题；移植 GB2312 拼音首字母搜索与单调时钟；修复全部 8 项遥控器与焦点问题。
- **验收标准**：新增 `LegacyM3uParserTest`（BOM/串组/逗号/Cookie/`+`）与 `LegacyChannelGroupTest`（中文拼音搜 `BJWS`/`HNWS`）；实机验证删末源、换未缓存源、长按返回、小键盘选台与收藏同名台均符合预期。

#### `REQ-L-06` [P2] Legacy 模块化拆分、死代码清理与 Lint/单测兜底
- **优先级**：P2 ｜ **建议版本**：`v0.3.10-legacy` 或后续 ｜ **工作量**：L（2–3 天）｜ **风险**：中
- **现状问题与锚点**：`LegacyPlayerActivity.java` 单文件 4,837 行（占全 Legacy 代码 54%）；存在 6 处死代码与 `LegacyLanServer.java:278` CSS 颜色笔误 `#1E2F6BFF`；`android-legacy/app/build.gradle:56-59` 设置 `lint { abortOnError false }` 放行 `NewApi`；单测仅 3 个文件。
- **开发要求**：
  - 渐进拆出 `LegacyPlaybackController`、`LegacyDrawerController`、`LegacySettingsController`；清理 6 处死代码与 CSS 笔误。
  - 开启 `lint { abortOnError true }`（至少对 `NewApi` 报错），补齐核心单测。
- **验收标准**：`LegacyPlayerActivity.java` 缩减至 2,000 行以内，Legacy Lint `abortOnError true` 0 Error，单测覆盖率覆盖代理/偏好/局域网/恢复状态机。

---

### 板块 C：主版解析单轨化、JNI 加固、包体瘦身与 CI/测试基建（候选版本：`v0.3.17`）

#### `REQ-C-01` [P1] M3U 解析彻底单轨化（消除 Rust+Kotlin 双遍扫描与错位隐患）
- **优先级**：P1 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：M（1.5 天）｜ **风险**：中
- **现状问题与锚点**：
  - `M3uParser.kt:16-55` + `HttpStreamAddress.kt:161-264` + `crates/iqtvlite-core/src/parse/m3u.rs` + `crates/iqtvlite-capi/src/lib.rs:78-134`：
  - 每次加载列表均由 Rust 与 Kotlin 各扫描一遍再按 `rawStreamIdx` 下标拼接，存在指令/引号分歧导致请求头/分组错贴隐患；Kotlin 复用 `m3uExtras.headerEpgUrl` 忽略 Rust `epgUrls`；重复台在循环里逐条跨 JNI 调 `stableId`；Rust `m3u.rs:297-305` 每行 `Vec::new()`、`lib.rs:117` 分组 O(N×G) 去重、`#EXTM3U` 误匹配 `#EXTM3U-URL`；`header.catchup_enable`/`timeshift`/`entry.tvg_rec` 解析后未生效。
- **开发要求**：
  - Rust `m3u.rs` 补全 `#EXTHTTP:{json}`、`#KODIPROP`、完整自定义头提取、单次 `IdUniquifier` 唯一 ID 生成，修复 `#EXTM3U` 边界、行缓冲复用、O(1) `HashSet` 分组去重以及 `catchup_enable`/`timeshift`/`tvg_rec` 生效。
  - Kotlin `M3uParser` 直接消费 Rust 返回的完整结构与 `epgUrls`，彻底删除 `HttpStreamAddress.extractM3uExtras` 二次正则扫描。
- **验收标准**：全部现有 M3U/TXT/Header/Catchup 测试通过，新增混合大小写、单引号、`#EXTHTTP:{json}`、10 万行性能基准测试（内存峰值与耗时下降 ≥30%）。

#### `REQ-C-02` [P1] JNI 桥接现代化、防 `SIGABRT` 加固与 `xmltv.rs` 边角修复
- **优先级**：P1 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：M（1–1.5 天）｜ **风险**：中
- **现状问题与锚点**：
  1. `crates/iqtvlite-capi/src/jni_bridge.rs`：`JNIEnv` 与 `env.get_string` 在 Android 编译产生 21 条废弃告警；每次调用经过 4 次 `CString`/`CStr` 拷贝与 NUL 扫描，遇单个 `\0` 静默把整份输入清空；错误返回 `NULL` 给 Kotlin 非空 `String` 引发 NPE；暴露危险未用的 `freeString(ptr: Long)`；引入无 subscriber 的 `tracing`。
  2. `Cargo.toml:62` `panic = "abort"` 使 `EnvUnowned::with_env` 的 `catch_unwind` 形同虚设（`lib.rs:99` `&e.urls[1..]`、`lib.rs:453` `.unwrap()` 等一旦 panic 直接 `SIGABRT`）。
  3. `xmltv.rs:120-124, 246-265, 304-310, 375-378`：每条节目重复解析 `start_raw` 两次且前导空格失效；`<credits>` 空标签输出非法 `<tag>/>`；缺 `stop` 的节目被 `guide.rs` 静默丢弃；多语言 `<title>` 后覆盖前。
- **开发要求**：
  - `jni_bridge.rs` 直连纯 Rust `&str -> String`（跳过 C-ABI `CString` 往返，支持含 `\0` 安全清洗而非整份清空），输出改用 `#[derive(Serialize)]` 结构体直序列化。
  - 升级 `EnvUnowned` + `JString::to_string`/`mutf8_chars` 清零 21 条 Android 告警；删除 `freeString` 与无用 `tracing`；任何失败路径一律返回标准 JSON `{"ok":false,"error":"..."}` 绝不返 `NULL`；消除所有潜在 panic 切片/`unwrap`（并评估是否保留 `panic="abort"` + 零 panic 静态约束，或改为 `panic="unwind"` 配合 `catch_unwind`）。
  - 修复 `xmltv.rs` `ParsedTime` 携带 `offset_secs`、`<credits>` 空标签、缺 `stop` 按同台下条节目推算、多语言 `<title>` 优先匹配首选语言/保留首条。
- **验收标准**：`cargo clippy --target aarch64-linux-android -p iqtvlite-capi -- -D warnings` 0 告警；补齐 NUL 字节、畸形输入、缺 `stop`、多语言 `<title>` Rust 单测与实机 `NativeBoundaryTest`。

#### `REQ-C-03` [P1] Rust 工作区与 APK 包体瘦身（目标 `9.24 MB → ~6.5–7.0 MB`）
- **优先级**：P1 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：M（1–2 天）｜ **风险**：低–中（主题替换需全界面视觉核验）
- **现状问题与锚点**：
  - Rust：4 个零线上引用 crate（`iqtvlite-net`、`iqtvlite-store`、`iqtvlite-player`、`iqtvlite-tvfocus`）让 CI 每次从源码编译 `rusqlite bundled`/`ring`/`reqwest`/`tokio`；`libiqtvlite_capi.so`（2.03 MB）因死导出拖入 `iqtvlite-epg`（Unicode 规范化表）与 `jiff` 并含 213 KB unwind 表；`RustBridge.kt:53-149` 留有死方法。
  - Android：3 个零引用依赖（`ui-tooling-preview`、`material-icons-core`、`tv-foundation`）；缺 `resourceConfigurations = ["zh", "en"]` 打包 80+ 国家语言资源；4 个 Activity 均继承 `ComponentActivity` 却仅为主题拉入 `appcompat` + `material`（~1 MB 资源+DEX）；`brand_wordmark_white.png` 占 316 KB、`ic_launcher_round.png` 5 份字节重复；`proguard-rules.pro` 仍 keep 已废弃的 `EpgData`/`EpgProgram` 并整类 keep `RustBridge`。
- **开发要求**：
  - 将 4 个骨架死 crate 移出默认 workspace 成员或归档；清除 `iqtvlite-capi` 未调用的 `#[no_mangle]` 死导出并断开 `iqtvlite-epg`；将 `xmltv.rs` 纯 UTC 解析替换为 ~40 行无依赖整数日历算法断开 `jiff`；按 `REQ-C-02` 策略移除无效 unwind 表。
  - 删除 3 个零引用 Android 依赖；添加 `resourceConfigurations += listOf("zh", "en")`；优化压缩品牌 PNG 并去重圆图标；清理废弃 `EpgData`/`EpgProgram` ProGuard 规则、`Serializable` 与 `verify_apk.py` 对应旧检查，收窄 `RustBridge` keep 至 `native <methods>`。
  - **可选项（需评估确认）**：用系统原生暗色主题替代 `Theme.Material3.Dark.NoActionBar`/`Theme.AppCompat.NoActionBar` 移除 `appcompat` + `material`（额外省 ~1 MB，需双机全屏+弹窗+状态栏视觉验收）。
- **验收标准**：通用双 ABI 正式 APK 降至 **≤ 7.5 MB**（若含主题去重降至 **≤ 6.8 MB**）；`verify_apk.py` 与双机 UI 视觉零退化。

#### `REQ-C-04` [P1] CI 提速与测试/静态检查盲区补齐
- **优先级**：P1 ｜ **建议版本**：`v0.3.17` ｜ **工作量**：M（1 天）｜ **风险**：低
- **现状问题与锚点**：
  1. `.github/workflows/apk.yml:84-100` 覆盖 `CARGO_TARGET_DIR` 导致 `Swatinem/rust-cache@v2` **0% 命中**，且与 `ci.yml` 重复跑 `cargo test --workspace`，每次从源码编译 `cargo-ndk`/`cargo-deny`。
  2. `apk.yml:430-436` & `ffmpeg-audio.yml:29-37` 缓存恢复在 `git clone media3` 之前，命中缓存即报错；`ffmpeg-audio.yml:49` 漏 `buildout/outputs/aar/*.aar`；`apk.yml:37-39` PR 并发不取消；`apk-legacy.yml:3-4` 顶层授予 `contents: write`。
  3. 盲区：CI 未对 Android 目标跑 Rust `clippy -D warnings`；`M3uParser`/`XmlTvParser` 在 JVM 单测覆盖率为 **0%**；`AvcTsTrackOutputTest.kt` 无 Android 依赖却放在 `androidTest/` 从未在 CI 执行；`check_player_threading.py` 正则漏检 `withContext(Dispatchers.IO)`；`check_brand_assets.py` 永远 SKIP；`debug` 开启 R8 拖慢本地开发；Android Lint 无基线（169 条警告掩盖真实问题）。
- **开发要求**：
  - 修复 `apk.yml` Rust 缓存、去重 `cargo test`、预编译安装 `cargo-ndk`/`cargo-deny`、修复 FFmpeg workflow 克隆顺序与 glob、收窄 PR 权限并开启取消并发、加 Android 目标 `clippy -D warnings`。
  - 修复 `check_player_threading.py` 正则，清理或补齐 `check_brand_assets.py`、`size-gate.sh` 与过期脚本注释；`verify_apk.py` 补 `libffmpegJNI.so` ELF 校验。
  - 为 `M3uParser`/`XmlTvParser` 增加可注入桥接接口（或 JVM 加载宿主机 Rust 库）使其纳入 `testDebugUnitTest`；将 `AvcTsTrackOutputTest.kt` 迁入 `src/test/`；拆分未混淆快速 `debug` 与混淆 `validation` buildType；在 `build.gradle.kts` 建立 `lint` baseline 防止新严重告警混入。
- **验收标准**：CI 缓存命中后主工作流总时长下降 ≥ 3 分钟；`M3uParser`、`XmlTvParser`、`AvcTsTrackOutputTest` 在 CI JVM 单测实际执行；Android Clippy 与 Lint Baseline 成为 CI 门禁。

---

### 板块 D：主版架构重构、极致性能与高价值功能迭代（候选版本：`v0.4.0` 及后续）

#### `REQ-A-01` [P1] 四大巨石类渐进式拆解与主版死代码清理
- **优先级**：P1 ｜ **建议版本**：`v0.4.0` ｜ **工作量**：XL（5–7 天，分 4 个独立 PR 落地）｜ **风险**：中高
- **现状问题与锚点**：
  - `PlayerActivity.kt`（4,400+ 行，单个 `VideoPlayerScreen` 占 3,175+ 行，含 80+ `mutableStateOf`、3 份漂移的 Prefs 同步与 13 个 lambda 桥接）、`SettingsDrawer.kt`（4,073 行）、`NativeChannelDrawerView.kt`（1,986 行）高度耦合，是新需求频出竞态（如监听挂接竞态、设置同步漂移）的根因。
  - 9 处已确认死代码：`DrawerUiPolicy.kt`、`DrawerKeys.kt`、`EpgSourceCache`、`EpgCache` 废弃读写、`PlaylistCache.write`、`PerfPolicy.kt:47-295` 旧 Compose 逻辑、`RemoteBindings.resolve`/`RemoteHabits` 旧接口、`AutoUpdateConfig.STARTUP_DELAY_MS`、`NetUtil.ipv4FirstDns`、`InfoCardPolicy` 旧版 V2–V4 函数。
- **开发要求**（严格按 4 刀渐进拆分，每刀独立发 PR 并保持零拷贝 `PlayerView` + 原生抽屉 + 遥控键位完全不变）：
  1. **清理死代码** + 抽 **`PlayerSettingsStore`**（单一 `StateFlow<AppSettings>` + 缓存 JSON 映射，彻底消灭 3 份重复 Prefs 同步）。
  2. 抽 **`PlaybackCoordinator` + `CatchupSessionController` + `InAppPipController`** 到 Activity 作用域（彻底将 ExoPlayer 创建/同步监听绑定/重建/容错/时移移出 Compose）。
  3. 按 7 个业务分区将 `SettingsDrawer.kt` 拆入 `settings/` 子包并拆分每页 UI 状态。
  4. 将 `NativeChannelDrawerView.kt` 拆为列 Adapter、纯 Kotlin 可单测的 `DrawerKeyRouter` 与状态 diff 适配器。
- **验收标准**：每刀 PR 保持全部 JVM 单测、静态脚本（含 `check_settings_ia.py`/`check_info_card.py`）与双机 `androidTest` + R8 E2E 100% 通过；`PlayerActivity.kt` 缩至 <1,500 行，单文件无超 1,500 行巨石类。

#### `REQ-A-02` [P1] 冷启提速、零无谓重组与 EPG 流式低内存演进
- **优先级**：P1 ｜ **建议版本**：`v0.4.0` ｜ **工作量**：L（3–4 天）｜ **风险**：中
- **现状问题与锚点**：
  1. 冷启：`SplashActivity.kt:13-44` 固定睡 260ms 且主线程删旧包；`MainActivity.kt:252-268` 主线程启局域网服务；首次配置 `MainActivity→PlayerActivity` 与 LAN `GET /api/channels` 重复读盘解析 M3U。
  2. 播放期重组：`VideoPlayerScreen` 因 400ms `inferredFrameRate`、500ms `catchupPositionMs`、15s `sleepTimerRemainingMs` 以最高 2.5Hz 全树重组（含隐藏态 `SettingsDrawer`）；`ChannelInfoBanner.kt:1040-1072` `OkPeekCue` 跑 60fps 无限动画；`NativeChannelDrawerView` 切台全表 `notifyItemRangeChanged`、`setOpen(true)` 三列全刷、主线程对全部 EPG 重复做 `Instant→LocalDate`。
  3. 峰值内存与 OOM 防护：XMLTV 经巨型 JSON 字符串 → `org.json` DOM → `EpgData` 写入 SQLite，32 MiB 源在 1–2GB 盒上瞬时堆峰达 100–250 MB；`Prefs.getChannelAspectMode`/`getSourceGroupConfig` 每次无缓存解析 JSON；`LogoLoader` `ByteArrayOutputStream.toByteArray()` 双倍缓冲；`DefaultLoadControl` 未设 `targetBufferBytes` 上限（坏 PTS 流有 OOM 风险）且直播/回看共用 `backBuffer=0`（回看后退 10 秒需重新拉流）。
- **开发要求**：
  - 移除 260ms 人工闪屏等待，旧 APK 清理延至首帧后 IO；`MainActivity` 局域网启动移入 IO；`MainActivity→PlayerActivity` 与 `/api/channels` 直接复用 `SourcePlaylistCache` 内存快照。
  - 将高频状态隔离至各自叶子浮层，不可见 `SettingsDrawer` 不参与组合；移除 `OkPeekCue` 60fps 无限动画；抽屉切台仅刷新旧/新 2 行，EPG 按日分组迁入 `Dispatchers.IO`。
  - XMLTV 改为 Rust 保留窗口流式分批写入 SQLite（或分块流式回调），压低峰值堆至 **< 10 MB**；缓存 `Prefs` JSON 映射；`DefaultLoadControl` 增设 `targetBufferBytes`（如 32–48 MB）并为回看/时移配置 15–30s `backBufferMs` + 15–20s `maxBufferMs`。
- **验收标准**：冷启到首帧中位数缩短 ≥ 250ms；稳态播放期无关浮层重组次数为 0；32 MiB XMLTV 后台刷新期间 JVM 堆增量 < 15 MB 且不掉帧；回看按 `-10s` 瞬时回退无重新建连。

#### `REQ-A-03` [P1/P2] 高价值播放协议与音视频兼容增强
- **优先级**：P1/P2（可按子项独立勾选）｜ **建议版本**：`v0.3.17` / `v0.4.0` ｜ **工作量**：M–L（2–3 天）｜ **风险**：中
- **子项明细**：
  1. **HLS 接入 `ResyncingAc3Reader`**（`AvcTsHlsExtractorFactory.kt:21`）：对齐 `ProgressiveTsExtractors`，消除 HLS Dolby AC-3 / E-AC-3 坏帧导致 `ArrayIndexOutOfBoundsException` 崩溃。
  2. **裸流 RTSP `461` 自动 TCP→UDP 回退**（`StreamPlayback.kt:314-318`）：`RtspMediaSource` 遇 `461 Unsupported Transport` 时自动切 `setForceUseRtpTcp(false)` 并接入 `NetUtil.dualStackDns`。
  3. **FLV 魔数嗅探与画中画支持**（`LiveFlvDataSource.kt:54, 152-169`、`StreamPlayback.kt:206-217`）：对无后缀跳转流嗅探前 4 字节 `FLV\x01` 自动启用窗口预取，并将 `LiveFlvDataSource` 接入画中画辅播放器。
  4. **Flussonic 已完结节目有界点播回看**（`CatchupHelper.kt:322-335`）：对已结束节目输出 `archive-$ts-$duration.m3u8`（支持原生精准拖拽），仅实时时移使用 `timeshift_abs-$ts`。
  5. **EPG / 台标透传全局请求头 + 兜底台标预取**（`EpgRepository.kt:93`、`LogoLoader.kt:515, 791`、`NativeChannelDrawerView.kt:1297`）：解决私有源防盗链导致 EPG / 台标 403，且为无显式 `tvg-logo` 频道预取默认兜底台标。
  6. **多线路全员失败容错补强**（`LiveSourcePolicy.kt:96-110`）：跨全部失败线路记录 `sawAuthOrExpired`（避免末线超时吞掉主线 401/403 致不触发自动刷新列表），且全线路瞬时错误时允许重载一次。
  7. **DASH / HLS DRM 与 `#KODIPROP` 扩展**（`StreamPlayback.kt` + `m3u.rs`）：解析 `#KODIPROP:inputstream.adaptive.license_type`/`license_key`/`manifest_headers`，接入 Media3 `DrmConfiguration` 支持 ClearKey / Widevine 直播源。
- **验收标准**：各子项均配对应 JVM 单测（HLS AC-3 坏帧、Flussonic VOD URL、FLV 魔数、多线路 401+超时、DRM 配置解析），实机抽测验证无回归。

#### `REQ-A-04` [P2] 高价值体验迭代与远期路线图衔接
- **优先级**：P2 ｜ **建议版本**：`v0.4.0+` ｜ **工作量**：M–XL（按子项裁剪）｜ **风险**：低–中
- **子项明细**：
  1. **多源 EPG 隔离 + 单频道 `tvg-shift`**：`EpgSqlStore` 按 `source_id` 隔离并至少保留最近 2 个 EPG 源（切不同 EPG 源不再互抹）；启用 Rust 已解析的 `tvg-shift` 单频道时差偏移。
  2. **搜索体验增强**（`ChannelSearchEngine.kt`、`ChannelSearchDialog.kt`）：补全港澳台繁体常用汉字拼音首字母（`臺/灣/衛/視/鳳/凰/緯/來/龍/華/民/公...`），索引全部分组与 `tvg-name`，可选检索「当前正在播出的节目名」。
  3. **衔接 [ROADMAP.md](ROADMAP.md) 远期候选**（当前均未启动，按需单独立项）：
     - `AndroidX Baseline Profile`（进一步降低低端盒子冷启与 Compose 抽屉首开掉帧）；
     - 轻量 Xtream Codes Live 接入 & 机顶盒 U 盘本地文件导入 M3U；
     - 高性能机型可选 3–4 路多画面同看与 MPEG-TS 直存录制；
     - 仅在遇到 ExoPlayer + FFmpeg 软音仍无法解码的强诉求格式时，在 ABI 分包前提下评估可选 `libmpv` 扩展。
- **验收标准**：按最终批准的子项分别定义单测与实机验收用例。

---

## 四、立项评估决策总表（供逐项勾选拍板）

> 请在审阅后直接按编号回复决策即可（例如：**「做 A 全部 + B1~B5 + C1~C4，C3 主题去重暂缓，D 留到下一轮」**）。

| 需求编号 | 所属板块 | 需求摘要 | 优先级 | 建议版本 | 工作量 | 回归风险 | 建议结论 | 评估决策 |
|---|---|---|---|---|---|---|---|---|
| **REQ-U-01** | **用户新提** | 回看/时移进度条右上角时段前实时显示 `HH:mm:ss` 具体时间戳 | **P0** | `v0.3.17` | XS | 极低 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-U-02** | **用户新提** | 无 EPG 整点占位文案改中立「精彩节目」（消除未来时段误标回看） | **P0** | `v0.3.17` | XS | 极低 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-U-03** | **用户新提** | 单源详情页新增「更新此节目列表」按钮 + 校准「更新所有节目列表」 | **P0** | `v0.3.17` | S–M | 低 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-U-04** | **用户新提** | WebUI 随 App 默认后台常驻运行（QR 退化为向导 + 手机遥控/电脑调试） | **P0** | `v0.3.17` | M | 中 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-M1-01** | 主版修补 | 音频延迟/增益回看及非 seek 直播修复 + `PerfTuning` 崩溃防护 | P1 | `v0.3.17` | S | 低 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-M1-02** | 主版修补 | 多源写入统一加锁、删当前源悬空修复、LAN 上传去重与串源修复 | P1 | `v0.3.17` | M | 中 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-M1-03** | 主版修补 | `onWebStateSynced`/重置同步补齐、单调时钟、语言页续播一致 | P1 | `v0.3.17` | S | 低 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-M1-04** | 主版修补 | 抽屉/设置/搜索焦点修复（EPG 刷新保焦点、Picker 选中项、分组排序跟焦） | P1 | `v0.3.17` | M | 低 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-M1-05** | 主版修补 | EPG `inFlight` 强制刷新、SQLite 重叠行/别名修复、`@HD` 匹配、解除 100k 截断 | P1 | `v0.3.17` | M | 低 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-M1-06** | 主版修补 | `JingcaiTsPipeline` 并发、DoH 并行、RTSP 快退、IGMP Leave、25fps→50Hz、PiP 重复拉流 | P1/P2 | `v0.3.17` | M | 中 | ✅ 已交付（`v0.3.17`） | `[x] 已交付` |
| **REQ-L-01** | Legacy | API 17–23 自更新安装权限 `+x` 与旧包清理路径修复 | **P0** | `v0.3.10-legacy` | XS | 极低 | ⭐ 强烈建议做 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-L-02** | Legacy | `LegacyStreamProxy` LRU 防 404、`.php` 嗅探、`Set-Cookie` 透传与生命周期 | **P0** | `v0.3.10-legacy` | M | 中 | ⭐ 强烈建议做 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-L-03** | Legacy | `MediaPlayer` 断流看门狗、异步 `release()` 防 ANR、连接泄漏与非 Conscrypt TLS 回退 | **P0** | `v0.3.10-legacy` | M | 中 | ⭐ 强烈建议做 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-L-04** | Legacy | 512MB 低内存防 OOM（EPG 零 `SimpleDateFormat`、图标降采样、LogoLoader、流式上传） | P1 | `v0.3.10-legacy` | M | 低 | ✅ 建议做 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-L-05** | Legacy | Legacy M3U 解析、多源一致性、GB2312 拼音搜索与遥控器 8 项修复 | P1 | `v0.3.10-legacy` | M | 低 | ✅ 建议做 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-L-06** | Legacy | 拆 4,837L `LegacyPlayerActivity`、清死代码、开 Lint `abortOnError` 与补单测 | P2 | 后续 | L | 中 | ⏸ 可延后 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-C-01** | 主版核心 | M3U 解析单轨化（Rust 输出完整头/ID，`#EXTHTTP`，删 Kotlin 二次正则扫描） | P1 | `v0.3.17` | M | 中 | ✅ 建议做 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-C-02** | 主版核心 | JNI 去 `CString` 往返、升级 `EnvUnowned` 清 21 告警、防 `NULL`/panic、`xmltv.rs` 边角修复 | P1 | `v0.3.17` | M | 中 | ✅ 建议做 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-C-03** | 包体瘦身 | 清理死 crate/死导出/`jiff`/无用依赖/80+ 语言包/PNG（`9.24MB → ~6.5–7.0MB`） | P1 | `v0.3.17` | M | 低–中 | ✅ 建议做（去主题可选） | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-C-04** | CI 与测试 | 修 Rust 缓存 0% 命中、FFmpeg workflow 报错、加 Android Clippy/JVM 解析单测/Lint 基线 | P1 | `v0.3.17` | M | 低 | ✅ 建议做 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-A-01** | 架构重构 | 四大巨石类渐进拆解（`PlayerSettingsStore`→`PlaybackCoordinator`→`SettingsDrawer`→抽屉）+ 死代码清理 | P1 | `v0.4.0` | XL | 中高 | ⏸ 评估后分批做 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-A-02** | 性能与内存 | 去 260ms 闪屏、消 2.5Hz 重组、XMLTV 流式低堆写入 SQLite、双 `LoadControl` 防 OOM | P1 | `v0.4.0` | L | 中 | ⏸ 评估后排期 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-A-03** | 协议增强 | HLS AC-3 防崩、RTSP 461 UDP、FLV 魔数/PiP、Flussonic VOD、EPG/Logo 全局头、DRM | P1/P2 | `v0.3.17`/`v0.4.0` | M–L | 中 | 🔎 建议按子项挑拣 | `[ ] 做 / [ ] 延后 / [ ] 砍` |
| **REQ-A-04** | 体验与远期 | 多源 EPG 隔离、`tvg-shift`、繁体搜索/搜在播节目、`BaselineProfile`/Xtream/多画面/录制 | P2 | `v0.4.0+` | M–XL | 低–中 | ⏸ 远期按需立项 | `[ ] 做 / [ ] 延后 / [ ] 砍` |

---

## 五、后续版本统一验收与发布门禁（防止恶性回归）

无论最终批准哪批需求，任何合入 `main` 并发布的新版本均须满足以下 4 条门禁：

1. **红线自检**：确认零新增局域网访问限制（`Access-Control-Allow-Origin: *` 不变），确认 Legacy 网络继续统一使用 `LegacyHttpClient.get()` 不收紧证书/TLS 校验。
2. **全量自动化门禁**：Rust `cargo test` + `clippy -D warnings`（含 Android 目标）、Android JVM 全量单测、Lint 0 Error、仓库全部静态契约脚本（`verify_apk.py`、`verify_instrumentation_pair.py`、`check_perf_policy.py`、`check_settings_ia.py`、`check_info_card.py`、`check_player_threading.py` 等）全绿。
3. **双真机 R8 验证包回归**：在独立验证包（不污染正式包）上跑完 `androidTest` 全套仪器化测试 + 覆盖「冷启首帧、多源无感切换、直播 20 次快切、RTSP/FLV/HLS/组播、回看与时移、EPG 聚焦跑马灯、手机扫码推送与备份恢复、30 分钟长稳与 PSS 监控」端到端验收。
4. **签名一致性核验**：Release APK 签名指纹与前序正式版完全一致，确保用户无缝覆盖升级不丢数据。
