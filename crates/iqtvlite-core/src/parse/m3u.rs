//! M3U / M3U+ 解析器。
//!
//! # 设计要点（全部来自 `docs/09-protocols.md` §1 的实证结论）
//!
//! 1. **显示名 = 最后一个逗号之后**。
//!    按第一个逗号切分会破坏 `tvg-name="Harbour News, Coast"`。
//! 2. **逗号必须在引号外找**。属性值内部可以含逗号。
//! 3. **属性值支持三种引号形态**：`"..."` → `'...'` → 裸值。
//! 4. **`group-title` 是权威分类**，可多组（`;` 分隔）。
//! 5. **`#EXTGRP:` 是「开始指令」**（Kodi 语义）：为后续条目设置默认分组，
//!    直到下一个 `#EXTGRP:` 或条目自带 `group-title`。
//! 6. **`#EXTINF` 可省略**（裸 URL 列表）。
//! 7. **未知属性必须保留**在 `extras` 里 —— 供应商生态的私有属性太多，丢了就再也拿不回来。
//! 8. `tvg-shift` 是 **EPG 时间偏移**，不是归档窗口。
//! 9. `#EXTVLCOPT:` / `#EXTHTTP:` 里的 UA / Referer 要提升为真实 HTTP 头。
//!
//! # 性能
//!
//! 15 万频道的播放列表必须在 30 秒内导入完成 → 解析器是**逐行流式**的，
//! 不在内存里保留原始文本。调用方用 [`parse_reader`] 边读边消费。

use std::collections::HashMap;
use std::io::BufRead;

use crate::error::{IptvError, ParseErrorKind, Result};
use crate::model::catchup::{CatchupConfig, CatchupType};

/// `#EXTM3U` 头部的属性。
#[derive(Debug, Clone, Default)]
pub struct M3uHeader {
    /// EPG 源地址。`url-tvg` 与 `x-tvg-url` 是同义词，都读。
    /// 多个地址可用 `,` 或 `;` 分隔。
    pub epg_urls: Vec<String>,
    /// 头部的默认 catch-up 配置（频道可覆盖）
    pub catchup_type: Option<CatchupType>,
    /// 头部原始 `catchup` 属性值（无损透传给播放器侧自定义策略）
    pub catchup_raw: Option<String>,
    pub catchup_source: Option<String>,
    pub catchup_days: Option<u32>,
    pub catchup_time: Option<u32>,
    pub catchup_correction: Option<f64>,
    pub catchup_enable: Option<bool>,
    pub timeshift: Option<String>,
    /// EPG 时间偏移（小时）
    pub tvg_shift: Option<f64>,
    pub user_agent: Option<String>,
    pub referrer: Option<String>,
    /// 其他未识别的头部属性
    pub extras: HashMap<String, String>,
}

/// 一条 M3U 条目。
#[derive(Debug, Clone, Default)]
pub struct M3uEntry {
    /// 流地址。第一个是主地址，其余是备用线路。
    pub urls: Vec<String>,
    /// 显示名
    pub name: Option<String>,
    /// `#EXTINF` 的时长（秒）。直播通常是 `-1`。
    pub duration: Option<f64>,
    pub tvg_id: Option<String>,
    pub tvg_name: Option<String>,
    pub tvg_logo: Option<String>,
    pub tvg_language: Option<String>,
    pub tvg_country: Option<String>,
    pub tvg_url: Option<String>,
    pub tvg_chno: Option<String>,
    /// `tvg-rec`：`1` = 有归档；> 1 = 天数
    pub tvg_rec: Option<i64>,
    /// `tvg-shift` —— EPG 时间偏移（小时）
    pub tvg_shift: Option<f64>,
    /// `group-title` 原始值
    pub group_title: Option<String>,
    /// 展开后的分组列表（`;` 分隔）
    pub groups: Vec<String>,
    pub radio: bool,
    pub adult: bool,
    /// `audio-track`，形如 `"eng,rus"`，首个为默认
    pub audio_track: Option<String>,
    /// 归档配置
    pub catchup: Option<CatchupConfig>,
    /// 条目/头部继承的原始 `catchup` 字符串
    pub catchup_raw: Option<String>,
    /// `user-agent` / `http-user-agent`
    pub user_agent: Option<String>,
    /// `referrer` / `referer` / `http-referrer` / `http-referer`
    pub referrer: Option<String>,
    /// 统一归一化后的附加 HTTP 请求头（`Origin`、`Cookie`、APTV `http-header`、`#KODIPROP`、`#EXTHTTP` 等）
    pub http_headers: HashMap<String, String>,
    /// `#KODIPROP:` 属性
    pub kodi_props: HashMap<String, String>,
    /// `#EXTVLCOPT:` 属性
    pub vlc_options: HashMap<String, String>,
    /// 未识别的属性 —— **必须保留**
    pub extras: HashMap<String, String>,
    /// 该条目是否来自 DIYP / TVBox `.txt` 格式（`频道名,URL`）。
    ///
    /// 与 M3U `#EXTINF`（每个条目独立成台）区分：`.txt` 格式下同分组内完全同名的多行会聚合为同一频道的多条线路。
    pub from_txt: bool,
}

impl M3uEntry {
    /// 主地址。
    pub fn primary_url(&self) -> Option<&str> {
        self.urls.first().map(String::as_str)
    }
}

/// 解析统计。
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct M3uStats {
    pub entries: usize,
    /// 被跳过的行（有 `#EXTINF` 但没有 URL）
    pub skipped: usize,
    /// 未识别的 `#EXTINF` 以外的可疑行
    pub malformed: usize,
}

/// 解析结果。
#[derive(Debug, Clone, Default)]
pub struct M3uPlaylist {
    pub header: M3uHeader,
    pub entries: Vec<M3uEntry>,
    pub stats: M3uStats,
}

/// 解析整个播放列表文本。
pub fn parse(input: &str) -> Result<M3uPlaylist> {
    let input = input.strip_prefix('\u{feff}').unwrap_or(input);
    let mut entries = Vec::new();
    let (header, stats) = parse_reader(input.as_bytes(), |entry| {
        entries.push(entry);
        Ok(())
    })?;
    Ok(M3uPlaylist {
        header,
        entries,
        stats,
    })
}

/// 流式解析：逐条产出条目。
///
/// 这是导入 15 万频道播放列表的入口 —— 内存占用与播放列表大小无关。
///
/// 返回 `(头部, 统计)`。
pub fn parse_reader<R: BufRead, F>(reader: R, mut on_entry: F) -> Result<(M3uHeader, M3uStats)>
where
    F: FnMut(M3uEntry) -> Result<()>,
{
    let mut stats = M3uStats::default();
    let mut header = M3uHeader::default();

    // 待处理的条目状态 + 在 `#EXTINF` 创建时捕获的 `#EXTGRP:` 快照
    let mut pending: Option<(M3uEntry, Option<String>)> = None;
    // 当前条目是否来自 `#EXTINF` —— 决定后续的裸 URL 是「备用线路」还是「独立条目」
    let mut pending_from_extinf = false;
    // `#EXTGRP:` / `.txt` `#genre#` 指令设置的默认分组
    let mut extgrp_group: Option<String> = None;
    // DIYP / TVBox `.txt` 同分组完全同名频道聚合缓冲（仅处理 `.txt` 行；纯 M3U 路径零额外内存开销）
    let mut txt_pending: Vec<M3uEntry> = Vec::new();
    let mut txt_index: HashMap<(Option<String>, String), usize> = HashMap::new();
    let mut seen_txt_genre = false;
    let mut is_first_line = true;

    let mut line = String::new();
    let mut reader = reader;
    loop {
        line.clear();
        let n = read_line(&mut reader, &mut line)?;
        if n == 0 {
            break;
        }
        let raw_line = if is_first_line {
            is_first_line = false;
            line.strip_prefix('\u{feff}').unwrap_or(line.as_str())
        } else {
            line.as_str()
        };
        let trimmed = raw_line.trim_end_matches(['\r', '\n']).trim();
        if trimmed.is_empty() {
            continue;
        }

        if let Some(rest) = strip_ascii_prefix_ci(trimmed, "#EXTM3U") {
            if rest.is_empty() || rest.starts_with(|c: char| c.is_ascii_whitespace()) {
                parse_header_attrs(rest, &mut header);
                continue;
            }
        }
        if let Some(rest) = strip_ascii_prefix_ci(trimmed, "#EXTINF:") {
            flush_txt_entries(&mut txt_pending, &mut txt_index, &mut stats, &mut on_entry)?;
            let (duration, attrs, name) = parse_extinf(rest);
            let mut entry = M3uEntry {
                duration,
                name,
                ..Default::default()
            };
            apply_entry_attrs(&attrs, &mut entry);
            // 上一条条目在此结束（使用它自身快照的 extgrp，不被后续 #EXTGRP 覆盖）
            if let Some((mut prev, prev_extgrp)) = pending.take() {
                if prev.urls.is_empty() {
                    // 有 #EXTINF 但没有 URL → 跳过（孤儿条目）
                    stats.skipped += 1;
                } else {
                    finalize_entry(&mut prev, &header, prev_extgrp.as_deref());
                    stats.entries += 1;
                    on_entry(prev)?;
                }
            }
            pending = Some((entry, extgrp_group.clone()));
            pending_from_extinf = true;
            continue;
        }
        if let Some(rest) = strip_ascii_prefix_ci(trimmed, "#EXTGRP:") {
            let grp = Some(rest.trim().to_string());
            // 兼容两种常见写法：#EXTGRP 在 #EXTINF 之前作为块默认，或在 #EXTINF 与 URL 之间覆盖当前条目（已有 URL 则说明属于下一条）
            if let Some((ref entry, ref mut cur_extgrp)) = pending.as_mut() {
                if entry.urls.is_empty() {
                    *cur_extgrp = grp.clone();
                }
            }
            extgrp_group = grp;
            continue;
        }
        if let Some(rest) = strip_ascii_prefix_ci(trimmed, "#EXTVLCOPT:") {
            if let Some((k, v)) = rest.split_once('=') {
                let key = k.trim().to_ascii_lowercase();
                let value = strip_outer_quotes(v.trim()).to_string();
                if !value.is_empty() {
                    if let Some((entry, _)) = pending.as_mut() {
                        match key.as_str() {
                            "http-user-agent" | "user-agent" => {
                                entry.user_agent = Some(value);
                            }
                            "http-referrer" | "http-referer" | "referrer" | "referer" => {
                                entry.referrer = Some(value);
                            }
                            "http-origin" | "origin" => {
                                entry.http_headers.insert("Origin".to_string(), value);
                            }
                            "http-cookie" | "cookie" => {
                                entry.http_headers.insert("Cookie".to_string(), value);
                            }
                            _ => {
                                entry.vlc_options.insert(key, value);
                            }
                        }
                    }
                }
            }
            continue;
        }
        if let Some(rest) = strip_ascii_prefix_ci(trimmed, "#EXTHTTP:") {
            let body = rest.trim();
            if let Some((entry, _)) = pending.as_mut() {
                if body.starts_with('{') {
                    if let Ok(serde_json::Value::Object(map)) = serde_json::from_str(body) {
                        for (k, v) in map {
                            let val = match v {
                                serde_json::Value::String(s) => s,
                                other => other.to_string(),
                            };
                            apply_single_http_header(entry, &k, &val, false);
                        }
                    }
                } else if let Some((k, v)) = body.split_once('=') {
                    let key = k.trim().to_ascii_lowercase();
                    let value = strip_outer_quotes(v.trim()).to_string();
                    if !value.is_empty() {
                        match key.as_str() {
                            "user-agent" | "http-user-agent" => entry.user_agent = Some(value),
                            "referrer" | "referer" | "http-referrer" | "http-referer" => {
                                entry.referrer = Some(value)
                            }
                            "origin" | "http-origin" => {
                                entry.http_headers.insert("Origin".to_string(), value);
                            }
                            "cookie" | "http-cookie" => {
                                entry.http_headers.insert("Cookie".to_string(), value);
                            }
                            _ => {
                                entry.vlc_options.insert(key, value);
                            }
                        }
                    }
                }
            }
            continue;
        }
        if let Some(rest) = strip_ascii_prefix_ci(trimmed, "#KODIPROP:") {
            if let Some((k, v)) = rest.split_once('=') {
                if let Some((entry, _)) = pending.as_mut() {
                    let key = k.trim();
                    let val = v.trim();
                    entry.kodi_props.insert(key.to_string(), val.to_string());
                    if key.eq_ignore_ascii_case("inputstream.adaptive.stream_headers") {
                        parse_http_header_blob(entry, val);
                    }
                }
            }
            continue;
        }
        if trimmed.starts_with('#') {
            // 其他指令（#EXTM3U-URL、#PLAYLIST 等）—— 忽略
            continue;
        }

        // DIYP / TVBox `.txt` 分组行：`央视,#genre#`（无有效流地址会以 `,#genre#` 结尾，
        // 放在 `pending_from_extinf` 之前以便混排列表可从 `#EXTINF` 干净切回 `.txt` 模式）
        if let Some(genre_name) = parse_txt_genre(trimmed) {
            if let Some((mut prev, prev_extgrp)) = pending.take() {
                if prev.urls.is_empty() {
                    stats.skipped += 1;
                } else {
                    finalize_entry(&mut prev, &header, prev_extgrp.as_deref());
                    stats.entries += 1;
                    on_entry(prev)?;
                }
            }
            pending_from_extinf = false;
            seen_txt_genre = true;
            extgrp_group = if genre_name.is_empty() {
                None
            } else {
                Some(genre_name.to_string())
            };
            continue;
        }

        // ---- 这是一个 URL 行（或 DIYP/TVBox .txt 频道行） ----
        if pending_from_extinf {
            // 来自 #EXTINF 的条目：连续的 URL 是**同一频道的备用线路**
            if let Some((entry, _)) = pending.as_mut() {
                entry.urls.push(trimmed.to_string());
            }
            continue;
        }

        // DIYP / TVBox `.txt` 频道行：`CCTV-1,http://a.m3u8#http://b.m3u8`
        // 同分组内完全同名的多行（如多行 `CCTV5+,http://...`）聚合为一个频道的多条备用线路，
        // 按首次出现顺序保留频道与线路，并去除同频道内的完全重复 URL。
        if let Some((name, urls)) = parse_txt_channel(trimmed) {
            if let Some((mut prev, prev_extgrp)) = pending.take() {
                finalize_entry(&mut prev, &header, prev_extgrp.as_deref());
                stats.entries += 1;
                on_entry(prev)?;
            }
            let key = (extgrp_group.clone(), name.clone());
            if let Some(&idx) = txt_index.get(&key) {
                let existing = &mut txt_pending[idx];
                for url in urls {
                    if !existing.urls.iter().any(|u| u == &url) {
                        existing.urls.push(url);
                    }
                }
            } else {
                let mut entry = M3uEntry {
                    name: Some(name),
                    urls,
                    from_txt: true,
                    ..Default::default()
                };
                finalize_entry(&mut entry, &header, extgrp_group.as_deref());
                let idx = txt_pending.len();
                txt_pending.push(entry);
                txt_index.insert(key, idx);
            }
            continue;
        }

        // `.txt` 播放列表中的非流媒体说明/公告/空地址行：记为 malformed 并忽略，不打断同名多源聚合
        if !starts_with_stream_scheme(trimmed) && (seen_txt_genre || !txt_pending.is_empty()) {
            stats.malformed += 1;
            continue;
        }

        // 裸 URL 列表（无 #EXTINF）→ 每行一个独立条目
        flush_txt_entries(&mut txt_pending, &mut txt_index, &mut stats, &mut on_entry)?;
        if let Some((mut prev, prev_extgrp)) = pending.take() {
            finalize_entry(&mut prev, &header, prev_extgrp.as_deref());
            stats.entries += 1;
            on_entry(prev)?;
        }
        let mut entry = M3uEntry {
            urls: vec![trimmed.to_string()],
            ..Default::default()
        };
        finalize_entry(&mut entry, &header, extgrp_group.as_deref());
        stats.entries += 1;
        on_entry(entry)?;
    }

    // 末尾残留的 `.txt` 聚合条目
    flush_txt_entries(&mut txt_pending, &mut txt_index, &mut stats, &mut on_entry)?;

    // 末尾残留的条目
    if let Some((mut entry, entry_extgrp)) = pending.take() {
        if entry.urls.is_empty() {
            // 有 #EXTINF 但没有有效 URL（例如老白直播里用 `#http://...` 注释掉的失效频道）
            stats.skipped += 1;
        } else {
            finalize_entry(&mut entry, &header, entry_extgrp.as_deref());
            stats.entries += 1;
            on_entry(entry)?;
        }
    }

    Ok((header, stats))
}

/// 读取一行（处理 UTF-8 与 \r\n）。
fn read_line<R: BufRead>(reader: &mut R, buf: &mut String) -> Result<usize> {
    let mut raw = Vec::new();
    let n = reader.read_until(b'\n', &mut raw)?;
    if n == 0 {
        return Ok(0);
    }
    buf.push_str(&String::from_utf8_lossy(&raw));
    Ok(n)
}

/// 解析 `#EXTM3U` 头部属性。
fn parse_header_attrs(rest: &str, header: &mut M3uHeader) {
    for (key, value) in parse_attrs(rest) {
        match key.as_str() {
            "url-tvg" | "x-tvg-url" => {
                for url in value.split([';', ',']) {
                    let url = url.trim();
                    if !url.is_empty() && !header.epg_urls.iter().any(|u| u == url) {
                        header.epg_urls.push(url.to_string());
                    }
                }
            }
            "catchup" | "catchup-type" => {
                if !value.is_empty() && header.catchup_raw.is_none() {
                    header.catchup_raw = Some(value.clone());
                }
                header.catchup_type = CatchupType::from_attr(&value).or(header.catchup_type)
            }
            "catchup-source" => header.catchup_source = Some(value),
            "catchup-days" => header.catchup_days = value.parse().ok(),
            "catchup-time" => header.catchup_time = value.parse().ok(),
            "catchup-correction" => header.catchup_correction = value.parse().ok(),
            "catchup-enable" => header.catchup_enable = parse_bool(&value),
            "timeshift" => header.timeshift = Some(value),
            "tvg-shift" => header.tvg_shift = value.parse().ok(),
            "user-agent" | "http-user-agent" => header.user_agent = Some(value),
            "referrer" | "http-referrer" => header.referrer = Some(value),
            _ => {
                header.extras.insert(key, value);
            }
        }
    }
}

/// 解析 `#EXTINF:` 剩余部分。
///
/// 返回 `(时长, 属性列表, 显示名)`。
fn parse_extinf(rest: &str) -> (Option<f64>, Vec<(String, String)>, Option<String>) {
    // 找到**引号外**的第一个逗号 —— 显示名是它之后的部分
    let split = find_unquoted(rest, b',').unwrap_or(rest.len());
    let (left, right) = rest.split_at(split);
    let name = right.get(1..).map(str::trim).filter(|s| !s.is_empty());

    // left = "<duration> <attrs...>"
    let left = left.trim();
    let (duration_str, attrs_str) = match left.find(char::is_whitespace) {
        Some(idx) => (&left[..idx], &left[idx..]),
        None => (left, ""),
    };
    let duration = duration_str.trim().parse::<f64>().ok();
    let attrs = parse_attrs(attrs_str);
    (duration, attrs, name.map(str::to_string))
}

/// 把条目属性应用到条目上。
fn apply_entry_attrs(attrs: &[(String, String)], entry: &mut M3uEntry) {
    for (key, value) in attrs {
        match key.as_str() {
            "tvg-id" => entry.tvg_id = Some(value.clone()),
            "tvg-name" => entry.tvg_name = Some(value.clone()),
            "tvg-logo" | "logo" | "tvg-icon" => entry.tvg_logo = Some(value.clone()),
            "tvg-language" => entry.tvg_language = Some(value.clone()),
            "tvg-country" => entry.tvg_country = Some(value.clone()),
            "tvg-url" => entry.tvg_url = Some(value.clone()),
            "tvg-chno" | "ch-number" | "tvg-ch" | "channel-id" | "tvh-chnum" => {
                entry.tvg_chno = Some(value.clone())
            }
            "tvg-rec" => entry.tvg_rec = value.parse().ok(),
            "tvg-shift" => entry.tvg_shift = value.parse().ok(),
            "group-title" => entry.group_title = Some(value.clone()),
            "radio" => entry.radio = parse_bool(value).unwrap_or(false),
            "adult" | "parent-code" => entry.adult = parse_bool(value).unwrap_or(false),
            "audio-track" => entry.audio_track = Some(value.clone()),
            "catchup" | "catchup-type" | "catchup-mode" => {
                if !value.is_empty() {
                    entry.catchup_raw = Some(value.clone());
                }
                let cfg = entry.catchup.get_or_insert_with(Default::default);
                cfg.catchup_type = CatchupType::from_attr(value).unwrap_or_default();
            }
            "catchup-source" | "catchup-url" => {
                let cfg = entry.catchup.get_or_insert_with(Default::default);
                cfg.source = Some(value.clone());
            }
            "catchup-days" | "catchup-days-max" | "catchup-range" => {
                let cfg = entry.catchup.get_or_insert_with(Default::default);
                cfg.days = value.parse().ok();
            }
            "catchup-time" => {
                let cfg = entry.catchup.get_or_insert_with(Default::default);
                cfg.time_secs = value.parse().ok();
            }
            "catchup-correction" => {
                let cfg = entry.catchup.get_or_insert_with(Default::default);
                cfg.correction_hours = value.parse().ok();
            }
            "catchup-enable" => {
                let cfg = entry.catchup.get_or_insert_with(Default::default);
                cfg.catchup_type = if parse_bool(value) == Some(false) {
                    CatchupType::Disabled
                } else {
                    cfg.catchup_type
                };
            }
            "timeshift" => {
                let cfg = entry.catchup.get_or_insert_with(Default::default);
                cfg.tvg_rec = value.parse().ok();
            }
            "user-agent" | "http-user-agent" => {
                let v = strip_outer_quotes(value.trim());
                if !v.is_empty() {
                    entry.user_agent = Some(v.to_string());
                }
            }
            "referrer" | "http-referrer" | "referer" | "http-referer" => {
                let v = strip_outer_quotes(value.trim());
                if !v.is_empty() {
                    entry.referrer = Some(v.to_string());
                }
            }
            "http-origin" | "origin" => {
                let v = strip_outer_quotes(value.trim());
                if !v.is_empty() {
                    entry
                        .http_headers
                        .insert("Origin".to_string(), v.to_string());
                }
            }
            "http-cookie" | "cookie" => {
                let v = strip_outer_quotes(value.trim());
                if !v.is_empty() {
                    entry
                        .http_headers
                        .insert("Cookie".to_string(), v.to_string());
                }
            }
            "http-header" | "http-headers" => {
                parse_http_header_blob(entry, value);
            }
            _ => {
                entry.extras.insert(key.clone(), value.clone());
            }
        }
    }
}

/// 补全条目的派生字段：分组、catch-up 继承。
fn finalize_entry(entry: &mut M3uEntry, header: &M3uHeader, extgrp_group: Option<&str>) {
    // 分组：`group-title` 权威；否则用 `#EXTGRP` 指令的默认值
    if let Some(gt) = &entry.group_title {
        entry.groups = gt
            .split(';')
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .collect();
    } else if let Some(g) = extgrp_group {
        if !g.is_empty() {
            entry.groups = vec![g.to_string()];
        }
    }

    // catch-up 继承头部配置
    if entry.catchup_raw.is_none() {
        entry.catchup_raw = header.catchup_raw.clone();
    }
    if entry.catchup.is_none() {
        if header.catchup_type.is_some()
            || header.catchup_source.is_some()
            || header.catchup_days.is_some()
            || header.timeshift.is_some()
        {
            entry.catchup = Some(CatchupConfig {
                catchup_type: header.catchup_type.unwrap_or_default(),
                days: header.catchup_days,
                time_secs: header.catchup_time,
                source: header.catchup_source.clone(),
                correction_hours: header.catchup_correction,
                tvg_rec: None,
            });
        }
    } else if let Some(cfg) = entry.catchup.as_mut() {
        // 频道未声明的字段从头部继承
        if cfg.days.is_none() {
            cfg.days = header.catchup_days;
        }
        if cfg.time_secs.is_none() {
            cfg.time_secs = header.catchup_time;
        }
        if cfg.source.is_none() {
            cfg.source = header.catchup_source.clone();
        }
        if cfg.correction_hours.is_none() {
            cfg.correction_hours = header.catchup_correction;
        }
    }

    // UA / Referer 继承
    if entry.user_agent.is_none() {
        entry.user_agent = header.user_agent.clone();
    }
    if entry.referrer.is_none() {
        entry.referrer = header.referrer.clone();
    }
    if entry.tvg_shift.is_none() {
        entry.tvg_shift = header.tvg_shift;
    }
}

/// 解析布尔属性：`1`/`true`/`yes` 为真。
fn parse_bool(value: &str) -> Option<bool> {
    match value.trim().to_ascii_lowercase().as_str() {
        "1" | "true" | "yes" | "y" => Some(true),
        "0" | "false" | "no" | "n" => Some(false),
        _ => None,
    }
}

/// 在字符串中找到**引号外**的第一个目标字节。
fn find_unquoted(s: &str, target: u8) -> Option<usize> {
    let b = s.as_bytes();
    let mut i = 0;
    let mut quote: Option<u8> = None;
    while i < b.len() {
        let c = b[i];
        match quote {
            Some(q) => {
                if c == q {
                    quote = None;
                }
            }
            None => {
                if c == b'"' || c == b'\'' {
                    quote = Some(c);
                } else if c == target {
                    return Some(i);
                }
            }
        }
        i += 1;
    }
    None
}

/// 解析属性列表。
///
/// 支持 `key="value"`、`key='value'`、`key=value` 三种形态。
fn parse_attrs(input: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    let b = input.as_bytes();
    let mut i = 0;
    let mut key_start = 0;

    while i < b.len() {
        let c = b[i];
        if c == b'"' || c == b'\'' {
            // 跳过引号内容
            let q = c;
            i += 1;
            while i < b.len() && b[i] != q {
                i += 1;
            }
            i = i.saturating_add(1);
            continue;
        }
        if c == b'=' {
            let key = input[key_start..i].trim();
            if !key.is_empty() && !key.contains(char::is_whitespace) {
                // 解析值
                let mut j = i + 1;
                while j < b.len() && (b[j] == b' ' || b[j] == b'\t') {
                    j += 1;
                }
                let value = if j < b.len() && (b[j] == b'"' || b[j] == b'\'') {
                    let q = b[j];
                    j += 1;
                    let start = j;
                    while j < b.len() && b[j] != q {
                        j += 1;
                    }
                    let v = input[start..j.min(input.len())].to_string();
                    j = j.saturating_add(1);
                    v
                } else {
                    let start = j;
                    while j < b.len() && b[j] != b' ' && b[j] != b'\t' {
                        j += 1;
                    }
                    input[start..j].to_string()
                };
                out.push((key.to_ascii_lowercase(), value));
                i = j;
                key_start = j;
                continue;
            }
            // 无效的 key（可能含空格）→ 跳过这个 '='
            i += 1;
            key_start = i;
            continue;
        }
        i += 1;
    }
    out
}

/// 便捷转换：把错误包成 `IptvError`。
pub fn parse_error(context: impl Into<String>, kind: ParseErrorKind) -> IptvError {
    IptvError::Parse {
        kind,
        context: context.into(),
    }
}

fn strip_ascii_prefix_ci<'a>(s: &'a str, prefix: &str) -> Option<&'a str> {
    let head = s.get(..prefix.len())?;
    if head.eq_ignore_ascii_case(prefix) {
        s.get(prefix.len()..)
    } else {
        None
    }
}

fn starts_with_stream_scheme(s: &str) -> bool {
    const SCHEMES: &[&str] = &[
        "http://",
        "https://",
        "rtsp://",
        "rtsps://",
        "rtp://",
        "udp://",
        "webview://",
    ];
    SCHEMES
        .iter()
        .any(|p| strip_ascii_prefix_ci(s, p).is_some())
}

fn parse_txt_genre(trimmed: &str) -> Option<&str> {
    let (left, right) = trimmed.rsplit_once(',')?;
    if right.trim().eq_ignore_ascii_case("#genre#") {
        Some(left.trim())
    } else {
        None
    }
}

fn flush_txt_entries<F>(
    txt_pending: &mut Vec<M3uEntry>,
    txt_index: &mut HashMap<(Option<String>, String), usize>,
    stats: &mut M3uStats,
    on_entry: &mut F,
) -> Result<()>
where
    F: FnMut(M3uEntry) -> Result<()>,
{
    if txt_pending.is_empty() {
        return Ok(());
    }
    txt_index.clear();
    for entry in txt_pending.drain(..) {
        stats.entries += 1;
        on_entry(entry)?;
    }
    Ok(())
}

fn parse_txt_channel(trimmed: &str) -> Option<(String, Vec<String>)> {
    if starts_with_stream_scheme(trimmed) {
        return None;
    }
    let (name, rhs) = trimmed.match_indices(',').find_map(|(idx, _)| {
        let candidate_rhs = trimmed[idx + 1..].trim();
        if starts_with_stream_scheme(candidate_rhs) {
            let candidate_name = trimmed[..idx].trim();
            if !candidate_name.is_empty() {
                return Some((candidate_name, candidate_rhs));
            }
        }
        None
    })?;
    let mut urls: Vec<String> = Vec::new();
    let mut start = 0usize;
    for (idx, _) in rhs.match_indices('#') {
        let after = rhs[idx + 1..].trim_start();
        if starts_with_stream_scheme(after) {
            let chunk = clean_txt_url(rhs[start..idx].trim());
            if !chunk.is_empty() && !urls.iter().any(|u| u == &chunk) {
                urls.push(chunk);
            }
            start = idx + 1;
        }
    }
    let tail = clean_txt_url(rhs[start..].trim());
    if !tail.is_empty() && !urls.iter().any(|u| u == &tail) {
        urls.push(tail);
    }
    if urls.is_empty() {
        None
    } else {
        Some((name.to_string(), urls))
    }
}

fn clean_txt_url(raw: &str) -> String {
    // DIYP/TVBox `.txt` 常见 `http://host/live.m3u8$超清` 后缀标注；仅在不含 `?` 时剥离 `$` 标注。
    let s = raw.trim();
    if let Some(dollar) = s.rfind('$') {
        if !s[..dollar].contains('?') {
            return s[..dollar].trim().to_string();
        }
    }
    s.to_string()
}

fn strip_outer_quotes(raw: &str) -> &str {
    let s = raw.trim();
    if s.len() >= 2
        && ((s.starts_with('"') && s.ends_with('"')) || (s.starts_with('\'') && s.ends_with('\'')))
    {
        s[1..s.len() - 1].trim()
    } else {
        s
    }
}

fn canonical_header_name(raw: &str) -> String {
    let k = raw.trim();
    match k.to_ascii_lowercase().as_str() {
        "user-agent" | "http-user-agent" | "ua" => "User-Agent".to_string(),
        "referer" | "referrer" | "http-referer" | "http-referrer" => "Referer".to_string(),
        "origin" | "http-origin" => "Origin".to_string(),
        "cookie" | "http-cookie" => "Cookie".to_string(),
        "authorization" => "Authorization".to_string(),
        "accept" => "Accept".to_string(),
        "accept-language" => "Accept-Language".to_string(),
        "x-forwarded-for" => "X-Forwarded-For".to_string(),
        _ => k.to_string(),
    }
}

/// RFC 3986 仅百分号 UTF-8 解码（不把 `+` 转空格）。
fn decode_percent(raw: &str) -> String {
    if !raw.contains('%') {
        return raw.to_string();
    }
    let bytes = raw.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push((hi << 4) | lo);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn apply_single_http_header(entry: &mut M3uEntry, raw_key: &str, raw_val: &str, percent: bool) {
    let canonical = canonical_header_name(raw_key);
    if canonical.is_empty() {
        return;
    }
    let decoded = if percent {
        decode_percent(raw_val)
    } else {
        raw_val.to_string()
    };
    let clean = strip_outer_quotes(&decoded);
    if clean.is_empty() {
        return;
    }
    match canonical.as_str() {
        "User-Agent" => entry.user_agent = Some(clean.to_string()),
        "Referer" => entry.referrer = Some(clean.to_string()),
        _ => {
            entry.http_headers.insert(canonical, clean.to_string());
        }
    }
}

/// 解析 APTV `http-header="Referer=...&Origin=..."` 或 `#KODIPROP:inputstream.adaptive.stream_headers=...`。
fn parse_http_header_blob(entry: &mut M3uEntry, raw: &str) {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return;
    }
    for segment in trimmed.split(['&', '\n']) {
        let part = segment.trim();
        if part.is_empty() {
            continue;
        }
        let eq_idx = part.find('=');
        let colon_idx = part.find(':');
        let sep_idx = match (eq_idx, colon_idx) {
            (Some(e), Some(c)) if e > 0 && (c == 0 || e < c) => Some(e),
            (Some(e), None) if e > 0 => Some(e),
            (_, Some(c)) if c > 0 => Some(c),
            _ => None,
        };
        if let Some(sep) = sep_idx {
            let k = &part[..sep];
            let v = &part[sep + 1..];
            apply_single_http_header(entry, k, v, true);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_basic_playlist() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1 tvg-id=\"ch1\" group-title=\"News\",CNN\n\
                     http://example.com/cnn\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 1);
        let e = &p.entries[0];
        assert_eq!(e.name.as_deref(), Some("CNN"));
        assert_eq!(e.tvg_id.as_deref(), Some("ch1"));
        assert_eq!(e.groups, vec!["News".to_string()]);
        assert_eq!(e.primary_url(), Some("http://example.com/cnn"));
        assert_eq!(e.duration, Some(-1.0));
    }

    #[test]
    fn display_name_uses_last_comma() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1 tvg-name=\"Harbour News, Coast\",Harbour News\n\
                     http://x/y\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries[0].name.as_deref(), Some("Harbour News"));
        assert_eq!(
            p.entries[0].tvg_name.as_deref(),
            Some("Harbour News, Coast")
        );
    }

    #[test]
    fn comma_inside_quotes_does_not_split_name() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1 tvg-name=\"A, B, C\",Real Name\n\
                     http://x/y\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries[0].name.as_deref(), Some("Real Name"));
        assert_eq!(p.entries[0].tvg_name.as_deref(), Some("A, B, C"));
    }

    #[test]
    fn supports_three_quote_styles() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1 tvg-id=\"dq\" tvg-name='sq' tvg-logo=bare,Chan\n\
                     http://x/y\n";
        let p = parse(input).unwrap();
        let e = &p.entries[0];
        assert_eq!(e.tvg_id.as_deref(), Some("dq"));
        assert_eq!(e.tvg_name.as_deref(), Some("sq"));
        assert_eq!(e.tvg_logo.as_deref(), Some("bare"));
    }

    #[test]
    fn extgrp_is_a_begin_directive() {
        let input = "#EXTM3U\n\
                     #EXTGRP:Sports\n\
                     #EXTINF:-1,ESPN\n\
                     http://x/espn\n\
                     #EXTINF:-1,CNN\n\
                     http://x/cnn\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries[0].groups, vec!["Sports".to_string()]);
        // 没有 EXTGRP 之后的第二条 → 仍是 Sports（指令持续生效）
        assert_eq!(p.entries[1].groups, vec!["Sports".to_string()]);
    }

    #[test]
    fn group_title_overrides_extgrp() {
        let input = "#EXTM3U\n\
                     #EXTGRP:Sports\n\
                     #EXTINF:-1 group-title=\"News\",CNN\n\
                     http://x/cnn\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries[0].groups, vec!["News".to_string()]);
    }

    #[test]
    fn multi_group_semicolon_separated() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1 group-title=\"Sports;HD;4K\",ESPN\n\
                     http://x/espn\n";
        let p = parse(input).unwrap();
        assert_eq!(
            p.entries[0].groups,
            vec!["Sports".to_string(), "HD".to_string(), "4K".to_string()]
        );
    }

    #[test]
    fn header_epg_urls_support_both_names_and_separators() {
        let input = "#EXTM3U url-tvg=\"http://a/xml;http://b/xml\" x-tvg-url=\"http://c/xml\"\n";
        let p = parse(input).unwrap();
        assert_eq!(p.header.epg_urls.len(), 3);
        assert!(p.header.epg_urls.contains(&"http://c/xml".to_string()));
    }

    #[test]
    fn catchup_config_from_channel_overrides_header() {
        let input = "#EXTM3U catchup=\"shift\" catchup-days=\"7\"\n\
                     #EXTINF:-1 catchup=\"append\" catchup-source=\"?utc={utc}\",A\n\
                     http://x/a\n";
        let p = parse(input).unwrap();
        let cfg = p.entries[0].catchup.as_ref().unwrap();
        assert_eq!(cfg.catchup_type, CatchupType::Append);
        assert_eq!(cfg.source.as_deref(), Some("?utc={utc}"));
        // 未声明的天数从头部继承
        assert_eq!(cfg.days, Some(7));
    }

    #[test]
    fn catchup_inherited_from_header_when_absent() {
        let input = "#EXTM3U catchup=\"shift\" catchup-days=\"3\"\n\
                     #EXTINF:-1,A\nhttp://x/a\n";
        let p = parse(input).unwrap();
        let cfg = p.entries[0].catchup.as_ref().unwrap();
        assert_eq!(cfg.catchup_type, CatchupType::Shift);
        assert_eq!(cfg.days, Some(3));
    }

    #[test]
    fn catchup_attribute_after_source_preserves_source_and_days() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1 catchup-source=\"rtsp://1.2.3.4/TVOD/ch.smil?playseek=${(b)yyyyMMddHHmmss}-${(e)yyyyMMddHHmmss}\" catchup-days=\"7\" catchup=\"default\",CCTV1\n\
                     rtsp://1.2.3.4/PLTV/ch.smil\n";
        let p = parse(input).unwrap();
        let cfg = p.entries[0].catchup.as_ref().unwrap();
        assert_eq!(cfg.catchup_type, CatchupType::Default);
        assert_eq!(cfg.days, Some(7));
        assert!(cfg.source.as_deref().unwrap().contains("playseek="));
    }

    #[test]
    fn extvlcopt_becomes_real_headers() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1,A\n\
                     #EXTVLCOPT:http-user-agent=MyUA/1.0\n\
                     #EXTVLCOPT:http-referrer=http://ref/\n\
                     http://x/a\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries[0].user_agent.as_deref(), Some("MyUA/1.0"));
        assert_eq!(p.entries[0].referrer.as_deref(), Some("http://ref/"));
    }

    #[test]
    fn unknown_attributes_are_preserved() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1 x-custom-thing=\"hello\" another=1,A\n\
                     http://x/a\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries[0].extras.get("x-custom-thing").unwrap(), "hello");
        assert_eq!(p.entries[0].extras.get("another").unwrap(), "1");
    }

    #[test]
    fn bare_url_list_is_accepted() {
        let input = "#EXTM3U\nhttp://x/a\nhttp://x/b\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 2);
        assert_eq!(p.entries[0].primary_url(), Some("http://x/a"));
    }

    #[test]
    fn extinf_without_url_is_skipped() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1,Orphan\n\
                     #EXTINF:-1,Good\n\
                     http://x/good\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 1);
        assert_eq!(p.entries[0].name.as_deref(), Some("Good"));
    }

    #[test]
    fn tvg_shift_is_epg_offset_not_archive() {
        let input = "#EXTM3U\n#EXTINF:-1 tvg-shift=\"2.5\",A\nhttp://x/a\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries[0].tvg_shift, Some(2.5));
    }

    #[test]
    fn bom_is_stripped() {
        let input = "\u{feff}#EXTM3U\n#EXTINF:-1,A\nhttp://x/a\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 1);
    }

    #[test]
    fn crlf_line_endings() {
        let input = "#EXTM3U\r\n#EXTINF:-1,A\r\nhttp://x/a\r\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 1);
        assert_eq!(p.entries[0].name.as_deref(), Some("A"));
    }

    #[test]
    fn multiple_urls_are_kept_in_order() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1,A\n\
                     http://x/primary\n\
                     http://x/backup\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries[0].urls.len(), 2);
        assert_eq!(p.entries[0].primary_url(), Some("http://x/primary"));
    }

    #[test]
    fn extgrp_switch_does_not_overwrite_previous_entry() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1,A\n\
                     http://x/a\n\
                     #EXTGRP:News\n\
                     #EXTINF:-1,B\n\
                     http://x/b\n";
        let p = parse(input).unwrap();
        assert!(p.entries[0].groups.is_empty());
        assert_eq!(p.entries[1].groups, vec!["News".to_string()]);
    }

    #[test]
    fn semicolon_group_title_expands_into_all_groups() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1 group-title=\"[高清]北京;[高清]卫视;4K\",BRTV北京卫视[81][4K SDR]\n\
                     rtp://239.3.1.22:8001\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 1);
        assert_eq!(
            p.entries[0].groups,
            vec![
                "[高清]北京".to_string(),
                "[高清]卫视".to_string(),
                "4K".to_string()
            ]
        );
    }

    #[test]
    fn parses_diyp_txt_genre_and_multi_url_lines() {
        let input = "\u{feff}央视,#genre#\n\
                     CCTV-1高清,http://a.example/1.m3u8$超清#rtsp://b.example/1.smil\n\
                     卫视,#GENRE#\n\
                     BRTV北京卫视,https://c.example/bj.m3u8?auth=$token#frag\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 2);
        assert_eq!(p.entries[0].name.as_deref(), Some("CCTV-1高清"));
        assert_eq!(p.entries[0].groups, vec!["央视".to_string()]);
        assert_eq!(
            p.entries[0].urls,
            vec![
                "http://a.example/1.m3u8".to_string(),
                "rtsp://b.example/1.smil".to_string()
            ]
        );
        assert_eq!(p.entries[1].groups, vec!["卫视".to_string()]);
        assert_eq!(
            p.entries[1].urls,
            vec!["https://c.example/bj.m3u8?auth=$token#frag".to_string()]
        );
    }

    #[test]
    fn parses_case_insensitive_directives_attrs_and_rtsp_smil() {
        let input = "#extm3u name=\"bj-unicom-iptv\"\n\
                     #EXTM3U-URL:http://ignored.example/x\n\
                     #extinf:-1 TVG-ID=\"cctv1\" Group-Title=\"央视\" tvg-chno=\"1\", CCTV-1高清\n\
                     #extvlcopt:http-referer=https://ref.example/\n\
                     rtsp://61.135.88.136/PLTV/88888892/224/3221225880/10000100000000060000000000025506_0.smil\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 1);
        assert!(!p.entries[0].from_txt);
        assert_eq!(p.entries[0].tvg_id.as_deref(), Some("cctv1"));
        assert_eq!(p.entries[0].groups, vec!["央视".to_string()]);
        assert_eq!(p.entries[0].name.as_deref(), Some("CCTV-1高清"));
        assert_eq!(
            p.entries[0].referrer.as_deref(),
            Some("https://ref.example/")
        );
    }

    #[test]
    fn merges_tvbox_txt_same_name_rows_within_group_into_multi_source_channel() {
        let input = "\u{feff}央视频道,#genre#\n\
                     CCTV5+,http://8.138.7.223/so/tool/live/20261201111447_00004.m3u8\n\
                     CCTV5+,http://219.147.245.238:25480/newlive/live/hls/6/live.m3u8\n\
                     CCTV5+,http://223.112.114.228:50080/newlive/live/hls/180/live.m3u8\n\
                     CCTV5+,http://173.208.234.146/live/cctv5p.m3u8\n\
                     CCTV5+,http://38.75.136.137:98/gslb/dsdqbv/cctv5p.m3u8?auth=test20251009\n\
                     CCTV5+,http://206.187.210.30/sf/yt.php?l=1&type=play&id=cctv5p\n\
                     CCTV5+,http://45.192.97.170:8880/play/1837.m3u8\n\
                     CCTV5+,http://63.141.230.178:82/gslb/zbdq5.m3u8?id=cctv5p\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 1);
        assert_eq!(p.stats.entries, 1);
        let ch = &p.entries[0];
        assert!(ch.from_txt);
        assert_eq!(ch.name.as_deref(), Some("CCTV5+"));
        assert_eq!(ch.groups, vec!["央视频道".to_string()]);
        assert_eq!(ch.urls.len(), 8);
        assert_eq!(
            ch.urls[0],
            "http://8.138.7.223/so/tool/live/20261201111447_00004.m3u8"
        );
        assert_eq!(
            ch.urls[7],
            "http://63.141.230.178:82/gslb/zbdq5.m3u8?id=cctv5p"
        );
    }

    #[test]
    fn txt_merge_handles_non_consecutive_dedup_exact_name_and_group_isolation() {
        let input = "央视频道,#genre#\n\
                     CCTV5,http://a.example/5_1.m3u8\n\
                     CCTV5+,http://a.example/5p_1.m3u8$超清#http://a.example/5p_2.m3u8\n\
                     公告,本源仅供测试\n\
                     CCTV5+,http://a.example/5p_1.m3u8$标清\n\
                     CCTV5+,http://a.example/5p_3.m3u8|User-Agent=VLC\n\
                     CCTV5+,http://a.example/5p_3.m3u8|User-Agent=Custom\n\
                     CCTV5+ 4K,http://a.example/5p_4k.m3u8\n\
                     体育频道,#genre#\n\
                     CCTV5+,http://b.example/sport_5p_1.m3u8\n\
                     CCTV5+,http://b.example/sport_5p_2.m3u8\n\
                     央视频道,#genre#\n\
                     CCTV5,http://a.example/5_2.m3u8\n";
        let p = parse(input).unwrap();
        // 4 个独立频道：央视频道(CCTV5, CCTV5+, CCTV5+ 4K) + 体育频道(CCTV5+)
        assert_eq!(p.entries.len(), 4);
        assert_eq!(p.stats.entries, 4);
        assert_eq!(p.stats.malformed, 1);

        // 1. 央视频道 CCTV5 跨重复 #genre# 聚合
        assert_eq!(p.entries[0].name.as_deref(), Some("CCTV5"));
        assert_eq!(p.entries[0].groups, vec!["央视频道".to_string()]);
        assert_eq!(
            p.entries[0].urls,
            vec![
                "http://a.example/5_1.m3u8".to_string(),
                "http://a.example/5_2.m3u8".to_string(),
            ]
        );

        // 2. 央视频道 CCTV5+ 混合 # 与多行聚合，剥离 $ 后去重但保留不同 |Header
        assert_eq!(p.entries[1].name.as_deref(), Some("CCTV5+"));
        assert_eq!(
            p.entries[1].urls,
            vec![
                "http://a.example/5p_1.m3u8".to_string(),
                "http://a.example/5p_2.m3u8".to_string(),
                "http://a.example/5p_3.m3u8|User-Agent=VLC".to_string(),
                "http://a.example/5p_3.m3u8|User-Agent=Custom".to_string(),
            ]
        );

        // 3. 非完全同名（CCTV5+ 4K）不与 CCTV5+ 合并
        assert_eq!(p.entries[2].name.as_deref(), Some("CCTV5+ 4K"));
        assert_eq!(p.entries[2].urls.len(), 1);

        // 4. 不同分组（体育频道）的 CCTV5+ 保持独立，不串组
        assert_eq!(p.entries[3].name.as_deref(), Some("CCTV5+"));
        assert_eq!(p.entries[3].groups, vec!["体育频道".to_string()]);
        assert_eq!(
            p.entries[3].urls,
            vec![
                "http://b.example/sport_5p_1.m3u8".to_string(),
                "http://b.example/sport_5p_2.m3u8".to_string(),
            ]
        );
    }

    #[test]
    fn m3u_distinct_extinf_with_same_name_stays_independent_and_hybrid_preserves_order() {
        let input = "#EXTM3U\n\
                     #EXTINF:-1 group-title=\"央视\",CCTV5+\n\
                     http://m3u.example/1.m3u8\n\
                     http://m3u.example/1_bak.m3u8\n\
                     #EXTINF:-1 group-title=\"央视\",CCTV5+\n\
                     http://m3u.example/2.m3u8\n\
                     TXT分组,#genre#\n\
                     CCTV5+,http://txt.example/1.m3u8\n\
                     CCTV5+,http://txt.example/2.m3u8\n\
                     #EXTINF:-1 group-title=\"卫视\",北京卫视\n\
                     http://m3u.example/bj.m3u8\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 4);
        assert!(!p.entries[0].from_txt);
        assert_eq!(p.entries[0].urls.len(), 2);
        assert!(!p.entries[1].from_txt);
        assert_eq!(p.entries[1].urls.len(), 1);
        assert!(p.entries[2].from_txt);
        assert_eq!(p.entries[2].groups, vec!["TXT分组".to_string()]);
        assert_eq!(p.entries[2].urls.len(), 2);
        assert!(!p.entries[3].from_txt);
        assert_eq!(p.entries[3].name.as_deref(), Some("北京卫视"));
    }

    #[test]
    fn parses_extended_http_headers_single_r_referer_aptv_kodiprop_exthttp_json_and_header_catchup()
    {
        let input = "#EXTM3U x-tvg-url=\"https://epg.aptv.app/pp.xml.gz\" catchup=\"append\" catchup-source=\"?playseek=${(b)yyyyMMddHHmmss}-${(e)yyyyMMddHHmmss}\"\n\
                     #EXTINF:-1 tvg-id=\"wxty\" http-user-agent=\"iPhone\" http-referer=\"https://ref1.example/\" http-origin=\"https://ori1.example\" http-cookie=\"sid=1\" http-header=\"X-Custom=foo+bar%20baz\",五星体育\n\
                     http://101.35.240.114:88/live.php?id=1\n\
                     #EXTINF:-1,KodiChannel\n\
                     #EXTVLCOPT:http-origin=https://vlc-ori.example\n\
                     #EXTVLCOPT:http-cookie=k=v\n\
                     #KODIPROP:inputstream.adaptive.stream_headers=User-Agent=KodiUA%2F2.0&Referer=https%3A%2F%2Fkodi-ref.example%2F&X-Token=a+b\n\
                     http://example.com/kodi.m3u8\n\
                     #EXTINF:-1,ExtHttpJson\n\
                     #EXTHTTP:{\"User-Agent\":\"JsonUA/1\",\"Referer\":\"https://json.example/\",\"Origin\":\"https://json.example\",\"Cookie\":\"c=2\"}\n\
                     http://example.com/json.m3u8\n";
        let p = parse(input).unwrap();
        assert_eq!(p.entries.len(), 3);
        assert_eq!(
            p.header.epg_urls,
            vec!["https://epg.aptv.app/pp.xml.gz".to_string()]
        );

        let e0 = &p.entries[0];
        assert_eq!(e0.user_agent.as_deref(), Some("iPhone"));
        assert_eq!(e0.referrer.as_deref(), Some("https://ref1.example/"));
        assert_eq!(
            e0.http_headers.get("Origin").map(String::as_str),
            Some("https://ori1.example")
        );
        assert_eq!(
            e0.http_headers.get("Cookie").map(String::as_str),
            Some("sid=1")
        );
        assert_eq!(
            e0.http_headers.get("X-Custom").map(String::as_str),
            Some("foo+bar baz")
        );
        assert_eq!(e0.catchup_raw.as_deref(), Some("append"));
        assert_eq!(
            e0.catchup.as_ref().and_then(|c| c.source.as_deref()),
            Some("?playseek=${(b)yyyyMMddHHmmss}-${(e)yyyyMMddHHmmss}")
        );

        let e1 = &p.entries[1];
        assert_eq!(e1.user_agent.as_deref(), Some("KodiUA/2.0"));
        assert_eq!(e1.referrer.as_deref(), Some("https://kodi-ref.example/"));
        assert_eq!(
            e1.http_headers.get("Origin").map(String::as_str),
            Some("https://vlc-ori.example")
        );
        assert_eq!(
            e1.http_headers.get("Cookie").map(String::as_str),
            Some("k=v")
        );
        assert_eq!(
            e1.http_headers.get("X-Token").map(String::as_str),
            Some("a+b")
        );

        let e2 = &p.entries[2];
        assert_eq!(e2.user_agent.as_deref(), Some("JsonUA/1"));
        assert_eq!(e2.referrer.as_deref(), Some("https://json.example/"));
        assert_eq!(
            e2.http_headers.get("Origin").map(String::as_str),
            Some("https://json.example")
        );
        assert_eq!(
            e2.http_headers.get("Cookie").map(String::as_str),
            Some("c=2")
        );
    }

    #[test]
    fn parses_webview_scheme_in_m3u_and_txt_with_multi_source_and_merge() {
        let m3u = "#EXTM3U\n\
                   #EXTINF:-1 group-title=\"官媒\",CCTV-1\n\
                   webview://https://tv.cctv.com/live/cctv1/\n";
        let pm = parse(m3u).unwrap();
        assert_eq!(pm.entries.len(), 1);
        assert_eq!(pm.entries[0].name.as_deref(), Some("CCTV-1"));
        assert_eq!(
            pm.entries[0].urls,
            vec!["webview://https://tv.cctv.com/live/cctv1/".to_string()]
        );

        let txt = "官媒,#genre#\n\
                   CCTV-1,webview://https://tv.cctv.com/live/cctv1/#webview://https://www.yangshipin.cn/tv/home?pid=600001859\n\
                   CCTV-1,https://tv.cctv.com/live/cctv1/#webview\n";
        let pt = parse(txt).unwrap();
        assert_eq!(pt.entries.len(), 1);
        assert_eq!(pt.entries[0].name.as_deref(), Some("CCTV-1"));
        assert_eq!(
            pt.entries[0].urls,
            vec![
                "webview://https://tv.cctv.com/live/cctv1/".to_string(),
                "webview://https://www.yangshipin.cn/tv/home?pid=600001859".to_string(),
                "https://tv.cctv.com/live/cctv1/#webview".to_string(),
            ]
        );
    }
}
