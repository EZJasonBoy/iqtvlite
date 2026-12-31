//! Xtream Codes JSON → 标准 M3U 转换桥（零网络依赖，复用 `iqtvlite-core::parse::xtream`）。
//!
//! Kotlin 侧并发抓取 `player_api.php`、`get_live_categories`、`get_live_streams` 三个 JSON，
//! 交由本模块一次校验认证、解析分类/直播流并生成带 `x-tvg-url` 与 `catchup="default"` 的 M3U 文本，
//! 后续无缝进入 IQM1 二进制解析与磁盘 `.snap` 快照体系。

use std::collections::HashMap;

use iqtvlite_core::parse::xtream::{
    parse_categories, parse_live_streams, ProfileResponse, XtreamEndpoints,
};

fn sanitize_attr(raw: &str) -> String {
    raw.chars()
        .filter(|&c| c != '\r' && c != '\n')
        .map(|c| if c == '"' { '\'' } else { c })
        .collect::<String>()
        .trim()
        .to_string()
}

fn sanitize_title(raw: &str) -> String {
    raw.chars()
        .filter(|&c| c != '\r' && c != '\n')
        .collect::<String>()
        .trim()
        .to_string()
}

fn has_stream_scheme(url: &str) -> bool {
    let lower = url.to_ascii_lowercase();
    lower.starts_with("http://")
        || lower.starts_with("https://")
        || lower.starts_with("rtsp://")
        || lower.starts_with("rtsps://")
        || lower.starts_with("rtmp://")
}

/// 将 Xtream 面板响应 JSON 转换为标准 `#EXTM3U` 播放列表，返回结构化 JSON 结果。
pub(crate) fn xtream_to_m3u_json(
    server_url: &str,
    username: &str,
    password: &str,
    preferred_ext: &str,
    profile_json: &str,
    categories_json: &str,
    streams_json: &str,
) -> String {
    let base = server_url.trim().trim_end_matches('/');
    if base.is_empty() || username.trim().is_empty() || password.is_empty() {
        return serde_json::json!({
            "ok": false,
            "error": "Xtream 服务器地址、用户名或密码不能为空"
        })
        .to_string();
    }

    let profile: Option<ProfileResponse> = if profile_json.trim().is_empty() {
        None
    } else {
        serde_json::from_str(profile_json).ok()
    };

    if let Some(ref p) = profile {
        let status_lower = p.user_info.status.trim().to_ascii_lowercase();
        if matches!(status_lower.as_str(), "expired" | "disabled" | "banned") {
            return serde_json::json!({
                "ok": false,
                "error": format!("Xtream 账号状态异常：{}", p.user_info.status.trim())
            })
            .to_string();
        }
        if p.user_info.auth == 0 && status_lower != "active" {
            return serde_json::json!({
                "ok": false,
                "error": "Xtream 认证失败（账号或密码错误）"
            })
            .to_string();
        }
    }

    let streams = match parse_live_streams(streams_json) {
        Ok(list) => list,
        Err(e) => {
            return serde_json::json!({
                "ok": false,
                "error": format!("解析 Xtream 直播列表失败: {e}")
            })
            .to_string();
        }
    };

    if streams.is_empty() {
        return serde_json::json!({
            "ok": false,
            "error": "Xtream 面板未返回任何直播频道"
        })
        .to_string();
    }

    let mut cat_map: HashMap<String, String> = HashMap::new();
    if !categories_json.trim().is_empty() {
        if let Ok(cats) = parse_categories(categories_json) {
            for cat in cats {
                if let (Some(id), Some(name)) = (cat.id(), cat.name()) {
                    let clean_id = id.trim();
                    let clean_name = sanitize_attr(&name);
                    if !clean_id.is_empty() && !clean_name.is_empty() {
                        cat_map.insert(clean_id.to_string(), clean_name);
                    }
                }
            }
        }
    }

    let endpoints = XtreamEndpoints::new(base, username, password);
    let pref_ext = match preferred_ext.trim().to_ascii_lowercase().as_str() {
        "m3u8" | "hls" => "m3u8",
        _ => "ts",
    };
    let allowed = profile
        .as_ref()
        .map(|p| p.user_info.allowed_output_formats.as_slice())
        .unwrap_or(&[]);
    let effective_ext = XtreamEndpoints::effective_channel_extension(allowed, pref_ext);
    let xmltv_url = endpoints.xmltv();

    let mut out = String::with_capacity(streams.len().saturating_mul(192).max(256));
    out.push_str("#EXTM3U x-tvg-url=\"");
    out.push_str(&sanitize_attr(&xmltv_url));
    out.push_str("\"\n");

    let mut channel_count: usize = 0;
    for s in &streams {
        let direct = s.direct_source.trim();
        let stream_url = if !direct.is_empty() && has_stream_scheme(direct) {
            direct.to_string()
        } else if s.stream_id > 0 {
            endpoints.live_url(s.stream_id, &effective_ext)
        } else {
            continue;
        };

        let title = {
            let clean = sanitize_title(&s.name);
            if clean.is_empty() {
                format!("Channel {}", s.stream_id)
            } else {
                clean
            }
        };

        let group = cat_map
            .get(s.category_id.trim())
            .or_else(|| s.category_ids.iter().find_map(|id| cat_map.get(id.trim())))
            .map(String::as_str)
            .unwrap_or("Live");

        out.push_str("#EXTINF:-1");
        let epg_id = sanitize_attr(&s.epg_channel_id);
        if !epg_id.is_empty() {
            out.push_str(" tvg-id=\"");
            out.push_str(&epg_id);
            out.push('"');
        }
        out.push_str(" tvg-name=\"");
        out.push_str(&sanitize_attr(&title));
        out.push('"');
        let logo = sanitize_attr(&s.stream_icon);
        if !logo.is_empty() {
            out.push_str(" tvg-logo=\"");
            out.push_str(&logo);
            out.push('"');
        }
        out.push_str(" group-title=\"");
        out.push_str(group);
        out.push('"');

        if s.tv_archive > 0 && s.stream_id > 0 {
            let days = if s.tv_archive_duration > 0 {
                s.tv_archive_duration.min(30)
            } else {
                7
            };
            // 生成 100% 兼容 CatchupHelper.renderTemplate 的标准 Xtream 回看模板：
            // {duration:60} → 分钟数，{utc:yyyy-MM-dd:HH-mm} → YYYY-MM-DD:HH-MM
            let catchup_tpl = endpoints
                .timeshift_url(s.stream_id, "{utc:yyyy-MM-dd:HH-mm}", 0, &effective_ext)
                .replace(
                    "/0/{utc:yyyy-MM-dd:HH-mm}/",
                    "/{duration:60}/{utc:yyyy-MM-dd:HH-mm}/",
                );
            out.push_str(" catchup=\"default\" catchup-days=\"");
            out.push_str(&days.to_string());
            out.push_str("\" catchup-source=\"");
            out.push_str(&sanitize_attr(&catchup_tpl));
            out.push('"');
        }

        out.push(',');
        out.push_str(&title);
        out.push('\n');
        out.push_str(&stream_url);
        out.push('\n');
        channel_count += 1;
    }

    if channel_count == 0 {
        return serde_json::json!({
            "ok": false,
            "error": "Xtream 面板未包含可播放的直播流"
        })
        .to_string();
    }

    let account = profile.map(|p| {
        serde_json::json!({
            "status": p.user_info.status,
            "activeCons": p.user_info.active_cons,
            "maxConnections": p.user_info.max_connections,
            "expDate": p.user_info.exp_date,
        })
    });

    serde_json::json!({
        "ok": true,
        "m3u": out,
        "epgUrl": xmltv_url,
        "channelCount": channel_count,
        "outputExt": effective_ext,
        "account": account,
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_invalid_auth_and_expired_account() {
        let bad_auth = r#"{"user_info":{"auth":0,"status":"Invalid"}}"#;
        let v: serde_json::Value = serde_json::from_str(&xtream_to_m3u_json(
            "http://panel.test:8080",
            "alice",
            "wrong",
            "ts",
            bad_auth,
            "[]",
            "[]",
        ))
        .unwrap();
        assert_eq!(v["ok"], false);
        assert!(v["error"].as_str().unwrap().contains("认证失败"));

        let expired = r#"{"user_info":{"auth":1,"status":"Expired"}}"#;
        let v2: serde_json::Value = serde_json::from_str(&xtream_to_m3u_json(
            "http://panel.test:8080",
            "alice",
            "pw",
            "ts",
            expired,
            "[]",
            "[]",
        ))
        .unwrap();
        assert_eq!(v2["ok"], false);
        assert!(v2["error"].as_str().unwrap().contains("Expired"));
    }

    #[test]
    fn converts_live_streams_categories_catchup_and_direct_source_to_valid_m3u() {
        let profile = r#"{
            "user_info": {
                "username": "alice",
                "auth": "1",
                "status": "Active",
                "exp_date": "1893456000",
                "active_cons": "0",
                "max_connections": "2",
                "allowed_output_formats": ["m3u8", "ts"]
            }
        }"#;
        let categories = r#"[
            {"category_id": "1", "category_name": "央视"},
            ["2", "体育"]
        ]"#;
        let streams = r#"[
            {
                "num": 1,
                "name": "CCTV-1 综合",
                "stream_id": 101,
                "stream_icon": "http://logo.test/cctv1.png",
                "epg_channel_id": "cctv1",
                "category_id": "1",
                "tv_archive": 1,
                "tv_archive_duration": 5,
                "direct_source": null
            },
            {
                "num": 2,
                "name": "Direct Sport",
                "stream_id": 202,
                "stream_icon": null,
                "epg_channel_id": null,
                "category_id": "",
                "category_ids": [2],
                "tv_archive": 0,
                "direct_source": "http://cdn.test/sport/live.m3u8"
            }
        ]"#;

        let raw = xtream_to_m3u_json(
            "http://panel.test:25461/",
            "alice",
            "p@ss/1",
            "ts",
            profile,
            categories,
            streams,
        );
        let v: serde_json::Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(v["ok"], true);
        assert_eq!(v["channelCount"], 2);
        assert_eq!(v["outputExt"], "ts");
        assert_eq!(
            v["epgUrl"],
            "http://panel.test:25461/xmltv.php?username=alice&password=p%40ss%2F1"
        );

        let m3u = v["m3u"].as_str().unwrap();
        assert!(m3u.contains("http://panel.test:25461/live/alice/p%40ss%2F1/101.ts"));
        assert!(m3u.contains("http://cdn.test/sport/live.m3u8"));
        assert!(m3u.contains("catchup=\"default\" catchup-days=\"5\""));
        assert!(m3u.contains(
            "catchup-source=\"http://panel.test:25461/timeshift/alice/p%40ss%2F1/{duration:60}/{utc:yyyy-MM-dd:HH-mm}/101.ts\""
        ));

        // 端到端回归：产出的 M3U 必须能被 M2 二进制解析器完整无损解析
        let parsed_json: serde_json::Value =
            serde_json::from_str(&crate::parse_m3u_json(m3u, 9)).unwrap();
        assert_eq!(parsed_json["ok"], true);
        assert_eq!(parsed_json["channels"].as_array().unwrap().len(), 2);
        assert_eq!(parsed_json["channels"][0]["group"], "央视");
        assert_eq!(parsed_json["channels"][0]["tvgId"], "cctv1");
        assert_eq!(parsed_json["channels"][0]["catchupMode"], "default");
        assert_eq!(parsed_json["channels"][0]["catchup"]["days"], 5);
        assert_eq!(parsed_json["channels"][1]["group"], "体育");
    }
}
