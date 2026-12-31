//! 零 JSON 紧凑二进制编解码（小端字节序），供 JNI `jbyteArray` 直传，彻底消除
//! `serde_json::Value` 构造、JSON 转义与 JVM 侧 `org.json.JSONObject` 堆尖峰。

use iqtvlite_core::id::{global_id, m3u_provider_key, txt_provider_key, SourceId};
use iqtvlite_core::parse::m3u;

use crate::guide::ParsedGuide;

pub const M3U_MAGIC: &[u8; 4] = b"IQM1";
pub const EPG_MAGIC: &[u8; 4] = b"IQE1";
pub const BIN_VERSION: u8 = 1;

pub const FLAG_FROM_TXT: u8 = 1 << 0;
pub const FLAG_RADIO: u8 = 1 << 1;
pub const FLAG_HAS_CATCHUP_DAYS: u8 = 1 << 2;

#[inline]
fn write_u8(buf: &mut Vec<u8>, v: u8) {
    buf.push(v);
}

#[inline]
fn write_u32(buf: &mut Vec<u8>, v: usize) {
    let n = u32::try_from(v).unwrap_or(u32::MAX);
    buf.extend_from_slice(&n.to_le_bytes());
}

#[inline]
fn write_i32(buf: &mut Vec<u8>, v: i32) {
    buf.extend_from_slice(&v.to_le_bytes());
}

#[inline]
fn write_i64(buf: &mut Vec<u8>, v: i64) {
    buf.extend_from_slice(&v.to_le_bytes());
}

#[inline]
fn write_str(buf: &mut Vec<u8>, s: &str) {
    let bytes = s.as_bytes();
    write_u32(buf, bytes.len());
    buf.extend_from_slice(bytes);
}

#[inline]
fn write_opt_str(buf: &mut Vec<u8>, opt: Option<&str>) {
    match opt {
        None => write_i32(buf, -1),
        Some(s) => {
            let bytes = s.as_bytes();
            let len = i32::try_from(bytes.len()).unwrap_or(i32::MAX);
            write_i32(buf, len);
            buf.extend_from_slice(&bytes[..len as usize]);
        }
    }
}

pub(crate) fn encode_m3u_error(msg: &str) -> Vec<u8> {
    let mut buf = Vec::with_capacity(16 + msg.len());
    buf.extend_from_slice(M3U_MAGIC);
    write_u8(&mut buf, BIN_VERSION);
    write_u8(&mut buf, 0);
    write_str(&mut buf, msg);
    buf
}

pub(crate) fn encode_epg_error(msg: &str) -> Vec<u8> {
    let mut buf = Vec::with_capacity(16 + msg.len());
    buf.extend_from_slice(EPG_MAGIC);
    write_u8(&mut buf, BIN_VERSION);
    write_u8(&mut buf, 0);
    write_str(&mut buf, msg);
    buf
}

/// 纯 Rust M3U/TXT 解析 → 紧凑小端二进制帧（`IQM1`）。
pub(crate) fn parse_m3u_bin(text: &str, source_id: i64) -> Vec<u8> {
    let playlist = match m3u::parse(text) {
        Ok(pl) => pl,
        Err(e) => return encode_m3u_error(&e.to_string()),
    };

    let src = SourceId(source_id);
    // 经验容量估算：二进制帧通常接近原文本大小，避免频繁 realloc
    let mut buf = Vec::with_capacity(text.len().clamp(1024, 8 * 1024 * 1024));
    buf.extend_from_slice(M3U_MAGIC);
    write_u8(&mut buf, BIN_VERSION);
    write_u8(&mut buf, 1);

    write_u32(&mut buf, playlist.header.epg_urls.len());
    for u in &playlist.header.epg_urls {
        write_str(&mut buf, u);
    }

    write_u32(&mut buf, playlist.entries.len());
    for e in &playlist.entries {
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
        write_i64(&mut buf, id);

        let catchup_days = e.catchup.as_ref().and_then(|c| c.days);
        let mut flags = 0u8;
        if e.from_txt {
            flags |= FLAG_FROM_TXT;
        }
        if e.radio {
            flags |= FLAG_RADIO;
        }
        if catchup_days.is_some() {
            flags |= FLAG_HAS_CATCHUP_DAYS;
        }
        write_u8(&mut buf, flags);
        write_i32(&mut buf, catchup_days.map(|d| d as i32).unwrap_or(-1));

        let catchup_mode_owned: Option<String> = e
            .catchup_raw
            .clone()
            .or_else(|| e.extras.get("catchup").cloned())
            .or_else(|| {
                e.catchup
                    .as_ref()
                    .map(|c| format!("{:?}", c.catchup_type).to_lowercase())
            });

        write_opt_str(&mut buf, e.name.as_deref());
        write_opt_str(&mut buf, e.tvg_id.as_deref());
        write_opt_str(&mut buf, e.tvg_name.as_deref());
        write_opt_str(&mut buf, e.extras.get("response-time").map(String::as_str));
        write_opt_str(&mut buf, catchup_mode_owned.as_deref());
        write_opt_str(
            &mut buf,
            e.catchup.as_ref().and_then(|c| c.source.as_deref()),
        );
        write_opt_str(&mut buf, e.tvg_logo.as_deref());
        write_opt_str(&mut buf, e.groups.first().map(String::as_str));
        write_opt_str(&mut buf, e.user_agent.as_deref());
        write_opt_str(&mut buf, e.referrer.as_deref());

        write_u32(&mut buf, e.groups.len());
        for g in &e.groups {
            write_str(&mut buf, g);
        }

        write_u32(&mut buf, e.urls.len());
        for u in &e.urls {
            write_str(&mut buf, u);
        }

        write_u32(&mut buf, e.http_headers.len());
        for (k, v) in &e.http_headers {
            write_str(&mut buf, k);
            write_str(&mut buf, v);
        }
    }

    buf
}

/// 纯 Rust XMLTV 解析结果 → 紧凑小端二进制帧（`IQE1`）。
pub(crate) fn encode_guide_bin(guide: &ParsedGuide) -> Vec<u8> {
    let est = 64 + guide.channels.len() * 48 + guide.retained * 40;
    let mut buf = Vec::with_capacity(est.min(16 * 1024 * 1024));
    buf.extend_from_slice(EPG_MAGIC);
    write_u8(&mut buf, BIN_VERSION);
    write_u8(&mut buf, 1);

    write_u32(&mut buf, guide.retained);
    write_u8(&mut buf, if guide.truncated { 1 } else { 0 });

    write_u32(&mut buf, guide.channels.len());
    for (id, names) in &guide.channels {
        write_str(&mut buf, id);
        write_u32(&mut buf, names.len());
        for name in names {
            write_str(&mut buf, name);
        }
    }

    write_u32(&mut buf, guide.programmes.len());
    for (ch_id, progs) in &guide.programmes {
        write_str(&mut buf, ch_id);
        write_u32(&mut buf, progs.len());
        for p in progs {
            write_i64(&mut buf, p.start_ms);
            write_i64(&mut buf, p.end_ms);
            write_i32(&mut buf, p.source_offset_seconds.unwrap_or(i32::MIN));
            write_str(&mut buf, &p.title);
        }
    }

    buf
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Cursor<'a> {
        data: &'a [u8],
        pos: usize,
    }

    impl<'a> Cursor<'a> {
        fn new(data: &'a [u8]) -> Self {
            Self { data, pos: 0 }
        }
        fn u8(&mut self) -> u8 {
            let v = self.data[self.pos];
            self.pos += 1;
            v
        }
        fn u32(&mut self) -> u32 {
            let v = u32::from_le_bytes(self.data[self.pos..self.pos + 4].try_into().unwrap());
            self.pos += 4;
            v
        }
        fn i32(&mut self) -> i32 {
            let v = i32::from_le_bytes(self.data[self.pos..self.pos + 4].try_into().unwrap());
            self.pos += 4;
            v
        }
        fn i64(&mut self) -> i64 {
            let v = i64::from_le_bytes(self.data[self.pos..self.pos + 8].try_into().unwrap());
            self.pos += 8;
            v
        }
        fn str(&mut self) -> String {
            let len = self.u32() as usize;
            let s = std::str::from_utf8(&self.data[self.pos..self.pos + len])
                .unwrap()
                .to_string();
            self.pos += len;
            s
        }
        fn opt_str(&mut self) -> Option<String> {
            let len = self.i32();
            if len < 0 {
                return None;
            }
            let len = len as usize;
            let s = std::str::from_utf8(&self.data[self.pos..self.pos + len])
                .unwrap()
                .to_string();
            self.pos += len;
            Some(s)
        }
    }

    #[test]
    fn parse_m3u_bin_matches_json_fields_and_txt_merge() {
        let input = "#EXTM3U x-tvg-url=\"https://epg.example/e.xml\" catchup=\"append\" catchup-days=\"7\" catchup-source=\"?utc={utc}\"\n\
                     #EXTINF:-1 tvg-id=\"CCTV1\" tvg-name=\"央视综合\" group-title=\"央视;高清\" http-user-agent=\"VLC\" http-referer=\"https://ref.example/\" http-origin=\"https://ori.example\" response-time=\"85ms\" radio=\"true\",CCTV-1\n\
                     http://x/1.m3u8\n";
        let bytes = parse_m3u_bin(input, 99);
        let json: serde_json::Value =
            serde_json::from_str(&crate::parse_m3u_json(input, 99)).unwrap();

        assert_eq!(&bytes[0..4], M3U_MAGIC);
        let mut c = Cursor::new(&bytes[4..]);
        assert_eq!(c.u8(), BIN_VERSION);
        assert_eq!(c.u8(), 1);
        assert_eq!(c.u32(), 1);
        assert_eq!(c.str(), "https://epg.example/e.xml");
        assert_eq!(c.u32(), 1);

        let id = c.i64();
        assert_eq!(id, json["channels"][0]["id"].as_i64().unwrap());
        let flags = c.u8();
        assert_eq!(flags & FLAG_FROM_TXT, 0);
        assert_ne!(flags & FLAG_RADIO, 0);
        assert_ne!(flags & FLAG_HAS_CATCHUP_DAYS, 0);
        assert_eq!(c.i32(), 7);
        assert_eq!(c.opt_str().as_deref(), Some("CCTV-1"));
        assert_eq!(c.opt_str().as_deref(), Some("CCTV1"));
        assert_eq!(c.opt_str().as_deref(), Some("央视综合"));
        assert_eq!(c.opt_str().as_deref(), Some("85ms"));
        assert_eq!(c.opt_str().as_deref(), Some("append"));
        assert_eq!(c.opt_str().as_deref(), Some("?utc={utc}"));
        assert_eq!(c.opt_str(), None); // logo
        assert_eq!(c.opt_str().as_deref(), Some("央视"));
        assert_eq!(c.opt_str().as_deref(), Some("VLC"));
        assert_eq!(c.opt_str().as_deref(), Some("https://ref.example/"));
        assert_eq!(c.u32(), 2);
        assert_eq!(c.str(), "央视");
        assert_eq!(c.str(), "高清");
        assert_eq!(c.u32(), 1);
        assert_eq!(c.str(), "http://x/1.m3u8");
        assert_eq!(c.u32(), 1);
        assert_eq!(c.str(), "Origin");
        assert_eq!(c.str(), "https://ori.example");
        assert_eq!(c.pos, bytes.len() - 4);
    }

    #[test]
    fn parse_guide_bin_roundtrips_channels_and_programmes() {
        let xml = r#"<tv><channel id="c1"><display-name>中文台</display-name><display-name>CCTV1</display-name></channel><programme channel="c1" start="20261118080000 +0800" stop="20261118090000 +0800"><title>早间新闻</title></programme></tv>"#;
        let bytes = crate::guide::parse_guide_since_bin(xml.as_bytes(), None);
        assert_eq!(&bytes[0..4], EPG_MAGIC);
        let mut c = Cursor::new(&bytes[4..]);
        assert_eq!(c.u8(), BIN_VERSION);
        assert_eq!(c.u8(), 1);
        assert_eq!(c.u32(), 1); // retained
        assert_eq!(c.u8(), 0); // truncated
        assert_eq!(c.u32(), 1); // channelCount
        assert_eq!(c.str(), "c1");
        assert_eq!(c.u32(), 2);
        assert_eq!(c.str(), "中文台");
        assert_eq!(c.str(), "CCTV1");
        assert_eq!(c.u32(), 1); // progChannelCount
        assert_eq!(c.str(), "c1");
        assert_eq!(c.u32(), 1); // progCount
        let start = c.i64();
        let end = c.i64();
        assert_eq!(end - start, 3_600_000);
        assert_eq!(c.i32(), 28_800);
        assert_eq!(c.str(), "早间新闻");
        assert_eq!(c.pos, bytes.len() - 4);
    }
}
