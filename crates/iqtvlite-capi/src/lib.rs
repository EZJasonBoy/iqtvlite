// FFI 边界：extern "C" 函数必须 unsafe（指针有效性由调用方保证），
// 安全契约在模块文档里统一说明，不再逐个写 `# Safety`。
#![allow(clippy::missing_safety_doc)]

//! iqtvlite C-ABI / JNI 桥。
//!
//! Android 端仅通过 `jni_bridge` 直接调用纯 Rust 函数（零 `CString` 拷贝、不遇 NUL 截断），
//! 宿主机单测与可选 C 消费者继续保留最小 C-ABI 入口（`iqt_version` / `iqt_parse_m3u` /
//! `iqt_parse_xmltv_file` / `iqt_stable_id` / `iqt_free_string`）。

#[cfg(any(target_os = "android", test))]
mod bin_codec;
mod guide;
#[cfg(target_os = "android")]
mod jni_bridge;
#[cfg(any(target_os = "android", test))]
mod xtream_bridge;

use std::ffi::{CStr, CString};
use std::os::raw::c_char;

use iqtvlite_core::id::{global_id, m3u_provider_key, txt_provider_key, SourceId};
use iqtvlite_core::parse::m3u;

#[cfg(target_os = "android")]
pub(crate) const VERSION_STR: &str = env!("CARGO_PKG_VERSION");

/// 把 Rust String 转成 C 字符串（调用方必须用 `iqt_free_string` 释放）。
fn to_c(s: String) -> *mut c_char {
    CString::new(s)
        .unwrap_or_else(|_| CString::new("{\"ok\":false,\"error\":\"NUL in string\"}").unwrap())
        .into_raw()
}

/// 把 C 字符串转成 Rust &str。
unsafe fn from_c<'a>(p: *const c_char) -> &'a str {
    if p.is_null() {
        return "";
    }
    CStr::from_ptr(p).to_str().unwrap_or("")
}

/// 纯 Rust 稳定 ID 计算（供 JNI 与 C-ABI 共用，零 CString 拷贝）。
pub(crate) fn stable_id_rust(source_id: i64, key: &str) -> i64 {
    global_id(SourceId(source_id), key).as_sqlite_int()
}

/// 纯 Rust M3U/TXT 解析 → JSON（供 JNI 与 C-ABI 共用，不因 NUL 字节清空内容）。
pub(crate) fn parse_m3u_json(text: &str, source_id: i64) -> String {
    let result = match m3u::parse(text) {
        Ok(playlist) => {
            let src = SourceId(source_id);
            let channels: Vec<serde_json::Value> = playlist
                .entries
                .iter()
                .map(|e| {
                    let key = if e.from_txt {
                        txt_provider_key(
                            e.groups.first().map(String::as_str),
                            e.name.as_deref(),
                            e.primary_url(),
                        )
                    } else {
                        m3u_provider_key(e.tvg_id.as_deref(), e.primary_url(), e.name.as_deref())
                    };
                    let id = global_id(src, &key).as_sqlite_int();
                    let group = e.groups.first().cloned().unwrap_or_default();
                    let catchup_mode = e
                        .catchup_raw
                        .clone()
                        .or_else(|| e.extras.get("catchup").cloned())
                        .or_else(|| {
                            e.catchup
                                .as_ref()
                                .map(|c| format!("{:?}", c.catchup_type).to_lowercase())
                        });
                    serde_json::json!({
                        "id": id,
                        "providerId": key,
                        "name": e.name,
                        "tvgId": e.tvg_id,
                        "tvgName": e.tvg_name,
                        "responseTime": e.extras.get("response-time"),
                        "catchupMode": catchup_mode,
                        "catchupSource": e.catchup.as_ref().and_then(|c| c.source.as_ref()),
                        "logo": e.tvg_logo,
                        "group": group,
                        "groups": e.groups,
                        "url": e.primary_url(),
                        "altUrls": e.urls.get(1..).unwrap_or(&[]),
                        "fromTxt": e.from_txt,
                        "radio": e.radio,
                        "userAgent": e.user_agent,
                        "referrer": e.referrer,
                        "headers": e.http_headers,
                        "tvgShift": e.tvg_shift,
                        "catchup": e.catchup.as_ref().map(|c| serde_json::json!({
                            "type": format!("{:?}", c.catchup_type),
                            "days": c.days,
                            "source": c.source,
                            "hasArchive": c.has_archive(),
                        })),
                    })
                })
                .collect();
            let groups: Vec<String> = {
                let mut g: Vec<String> = Vec::new();
                for e in &playlist.entries {
                    for name in &e.groups {
                        if !g.contains(name) {
                            g.push(name.clone());
                        }
                    }
                }
                g.sort();
                g
            };
            serde_json::json!({
                "ok": true,
                "epgUrls": playlist.header.epg_urls,
                "channels": channels,
                "groups": groups,
                "stats": {
                    "entries": playlist.stats.entries,
                    "skipped": playlist.stats.skipped,
                },
            })
        }
        Err(e) => serde_json::json!({ "ok": false, "error": e.to_string() }),
    };
    result.to_string()
}

/// 释放由本库 C-ABI 返回的字符串。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn iqt_free_string(p: *mut c_char) {
    if !p.is_null() {
        unsafe {
            drop(CString::from_raw(p));
        }
    }
}

/// 返回库版本。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn iqt_version() -> *const c_char {
    concat!(env!("CARGO_PKG_VERSION"), "\0").as_ptr() as *const c_char
}

/// 解析 M3U/TXT 播放列表文本，返回 JSON。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn iqt_parse_m3u(content: *const c_char, source_id: i64) -> *mut c_char {
    let text = unsafe { from_c(content) };
    to_c(parse_m3u_json(text, source_id))
}

/// Read an app-private XMLTV cache without copying XML across FFI.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn iqt_parse_xmltv_file(path: *const c_char) -> *mut c_char {
    let value = guide::parse_file(unsafe { from_c(path) });
    to_c(value.to_string())
}

/// 生成稳定 ID。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn iqt_stable_id(source_id: i64, provider_key: *const c_char) -> i64 {
    let key = unsafe { from_c(provider_key) };
    stable_id_rust(source_id, key)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::ffi::CString;

    #[test]
    fn parse_m3u_returns_json_with_headers_and_single_r_referer() {
        let input = "#EXTM3U x-tvg-url=\"https://epg.example/e.xml\" catchup=\"append\" catchup-source=\"?utc={utc}\"\n\
                     #EXTINF:-1 tvg-id=\"CCTV1\" group-title=\"央视\" http-referer=\"https://ref.example/\" http-origin=\"https://ori.example\" http-cookie=\"a=1\",CCTV-1 综合\n\
                     http://x/y.m3u8\n";
        let s = parse_m3u_json(input, 1);
        let v: serde_json::Value = serde_json::from_str(&s).unwrap();
        assert_eq!(v["ok"], true);
        assert_eq!(v["epgUrls"][0], "https://epg.example/e.xml");
        assert_eq!(v["channels"][0]["tvgId"], "CCTV1");
        assert_eq!(v["channels"][0]["group"], "央视");
        assert_eq!(v["channels"][0]["referrer"], "https://ref.example/");
        assert_eq!(v["channels"][0]["headers"]["Origin"], "https://ori.example");
        assert_eq!(v["channels"][0]["headers"]["Cookie"], "a=1");
        assert_eq!(v["channels"][0]["catchupMode"], "append");
        assert_eq!(v["channels"][0]["catchupSource"], "?utc={utc}");
    }

    #[test]
    fn parse_m3u_json_survives_embedded_nul_bytes() {
        let input =
            "#EXTM3U\n#EXTINF:-1,CCTV1\nhttp://x/1.m3u8\n\0#EXTINF:-1,CCTV2\nhttp://x/2.m3u8\n";
        let v: serde_json::Value = serde_json::from_str(&parse_m3u_json(input, 1)).unwrap();
        assert_eq!(v["ok"], true);
        assert!(!v["channels"].as_array().unwrap().is_empty());
    }

    #[test]
    fn m3u_adapter_fields_utf8_long_title_and_duplicate_urls() {
        let title = "中文超长标题".repeat(4096);
        let input = CString::new(format!("#EXTM3U\n#EXTINF:-1 tvg-id=\"id1\" tvg-name=\"央视综合\" group-title=\"\" http-user-agent=\"VLC\" http-referrer=\"https://ref.example\" catchup=\"append\" catchup-source=\"?utc={{utc}}\" response-time=\"120ms\",{title}\nhttp://example/live.ts\n#EXTINF:-1,另一频道\nhttp://example/live.ts\n")).unwrap();
        let ptr = unsafe { iqt_parse_m3u(input.as_ptr(), 42) };
        let value: serde_json::Value =
            serde_json::from_str(unsafe { CStr::from_ptr(ptr).to_str().unwrap() }).unwrap();
        unsafe { iqt_free_string(ptr) };
        let rows = value["channels"].as_array().unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0]["name"], title);
        assert_eq!(rows[0]["tvgName"], "央视综合");
        assert_eq!(rows[0]["group"], "");
        assert_eq!(rows[0]["userAgent"], "VLC");
        assert_eq!(rows[0]["referrer"], "https://ref.example");
        assert_eq!(rows[0]["catchupMode"], "append");
        assert_eq!(rows[0]["catchupSource"], "?utc={utc}");
        assert_eq!(rows[0]["responseTime"], "120ms");
        assert_eq!(rows[0]["url"], rows[1]["url"]);
        let ptr2 = unsafe { iqt_parse_m3u(input.as_ptr(), 43) };
        let other: serde_json::Value =
            serde_json::from_str(unsafe { CStr::from_ptr(ptr2).to_str().unwrap() }).unwrap();
        unsafe { iqt_free_string(ptr2) };
        assert_ne!(rows[0]["id"], other["channels"][0]["id"]);
    }

    #[test]
    fn parse_m3u_merges_txt_same_name_lines_with_stable_id_and_preserves_m3u_contract() {
        let txt_v1 = "央视频道,#genre#\n\
             CCTV5+,http://a.example/1.m3u8\n\
             CCTV5+,http://b.example/2.m3u8\n\
             CCTV5+,http://c.example/3.m3u8\n\
             体育频道,#genre#\n\
             CCTV5+,http://d.example/4.m3u8\n";
        let txt_v2 = "央视频道,#genre#\n\
             CCTV5+,http://c.example/3.m3u8\n\
             CCTV5+,http://new.example/9.m3u8\n\
             体育频道,#genre#\n\
             CCTV5+,http://d.example/4.m3u8\n";

        let v1: serde_json::Value = serde_json::from_str(&parse_m3u_json(txt_v1, 7)).unwrap();
        let v2: serde_json::Value = serde_json::from_str(&parse_m3u_json(txt_v2, 7)).unwrap();

        let rows1 = v1["channels"].as_array().unwrap();
        let rows2 = v2["channels"].as_array().unwrap();
        assert_eq!(rows1.len(), 2);
        assert_eq!(rows1[0]["name"], "CCTV5+");
        assert_eq!(rows1[0]["group"], "央视频道");
        assert_eq!(rows1[0]["fromTxt"], true);
        assert_eq!(rows1[0]["url"], "http://a.example/1.m3u8");
        assert_eq!(
            rows1[0]["altUrls"],
            serde_json::json!(["http://b.example/2.m3u8", "http://c.example/3.m3u8"])
        );
        assert_eq!(
            rows1[0]["id"], rows2[0]["id"],
            "TXT 刷新重排或替换首条线路后稳定 ID 不应变化"
        );
        assert_ne!(
            rows1[0]["id"], rows1[1]["id"],
            "不同 #genre# 分组下的同名频道应保持独立 ID"
        );

        // M3U 契约回归：两个独立 #EXTINF 同名条目仍各自独立成台且 fromTxt=false
        let m3u = "#EXTM3U\n\
             #EXTINF:-1 group-title=\"央视频道\",CCTV5+\nhttp://a.example/1.m3u8\n\
             #EXTINF:-1 group-title=\"央视频道\",CCTV5+\nhttp://b.example/2.m3u8\n";
        let vm: serde_json::Value = serde_json::from_str(&parse_m3u_json(m3u, 7)).unwrap();
        let mrows = vm["channels"].as_array().unwrap();
        assert_eq!(mrows.len(), 2);
        assert_eq!(mrows[0]["fromTxt"], false);
        assert_eq!(mrows[1]["fromTxt"], false);
    }
}
