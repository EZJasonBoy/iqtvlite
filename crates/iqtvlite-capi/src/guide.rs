//! File-based XMLTV bridge. XML and gzip remain outside the Java heap.
use std::collections::BTreeMap;
use std::io::{self, BufRead, BufReader, Read};

const MAX_XML_BYTES: usize = 32 * 1024 * 1024;
const DEFAULT_MISSING_STOP_SECS: i64 = 1800;
const MAX_INFERRED_DURATION_SECS: i64 = 12 * 3600;

struct Budget<R> {
    inner: R,
    remaining: usize,
}
impl<R: BufRead> Read for Budget<R> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        let bytes = self.fill_buf()?;
        let n = bytes.len().min(out.len());
        out[..n].copy_from_slice(&bytes[..n]);
        self.consume(n);
        Ok(n)
    }
}
impl<R: BufRead> BufRead for Budget<R> {
    fn fill_buf(&mut self) -> io::Result<&[u8]> {
        let bytes = self.inner.fill_buf()?;
        if self.remaining == 0 && !bytes.is_empty() {
            return Err(io::Error::other("XMLTV exceeds 32 MiB"));
        }
        Ok(&bytes[..bytes.len().min(self.remaining)])
    }
    fn consume(&mut self, amount: usize) {
        self.remaining = self.remaining.saturating_sub(amount);
        self.inner.consume(amount);
    }
}

use iqtvlite_core::parse::xmltv::parse_reader;
use serde_json::{json, Value};

const MAX_RETAINED_PROGRAMMES: usize = 250_000;

struct RawProg {
    start_ts: i64,
    stop_ts: i64,
    missing_stop: bool,
    title: String,
    source_offset_seconds: Option<i32>,
}

pub(crate) struct ResolvedProg {
    pub(crate) start_ms: i64,
    pub(crate) end_ms: i64,
    pub(crate) title: String,
    pub(crate) source_offset_seconds: Option<i32>,
}

pub(crate) struct ParsedGuide {
    pub(crate) channels: Vec<(String, Vec<String>)>,
    pub(crate) programmes: BTreeMap<String, Vec<ResolvedProg>>,
    pub(crate) retained: usize,
    pub(crate) truncated: bool,
}

fn parse_guide_core<R: BufRead>(reader: R, min_end_ts: Option<i64>) -> Result<ParsedGuide, String> {
    let mut channels = Vec::new();
    let mut raw_programmes: BTreeMap<String, Vec<RawProg>> = BTreeMap::new();
    let mut collected = 0usize;
    let mut truncated = false;
    let result = parse_reader(
        Budget {
            inner: reader,
            remaining: MAX_XML_BYTES,
        },
        |channel| {
            if channels.len() >= 10000 {
                return Err(io::Error::other("too many XMLTV channels").into());
            }
            channels.push((channel.id, channel.display_names));
            Ok(())
        },
        |p| {
            if let Some(title) = p.title.filter(|t| !t.trim().is_empty()) {
                let missing_stop = p.stop_ts == p.start_ts;
                let stop = if p.stop_ts < p.start_ts {
                    p.stop_ts + 86400
                } else {
                    p.stop_ts
                };
                if !missing_stop {
                    if let Some(cutoff) = min_end_ts {
                        if stop < cutoff {
                            return Ok(());
                        }
                    }
                } else if let Some(cutoff) = min_end_ts {
                    // 即使按最大 12 小时推断仍早于 cutoff 的缺 stop 节目可直接剪枝
                    if p.start_ts + MAX_INFERRED_DURATION_SECS < cutoff {
                        return Ok(());
                    }
                }
                if collected < MAX_RETAINED_PROGRAMMES {
                    collected += 1;
                    raw_programmes.entry(p.channel).or_default().push(RawProg {
                        start_ts: p.start_ts,
                        stop_ts: stop,
                        missing_stop,
                        title,
                        source_offset_seconds: p.source_offset_seconds,
                    });
                } else {
                    truncated = true;
                }
            }
            Ok(())
        },
    );
    match result {
        Ok(_stats) => {
            let mut programmes: BTreeMap<String, Vec<ResolvedProg>> = BTreeMap::new();
            let mut retained = 0usize;
            for (ch_id, mut list) in raw_programmes {
                list.sort_by_key(|item| item.start_ts);
                let len = list.len();
                let mut out_rows = Vec::with_capacity(len);
                for i in 0..len {
                    let item = &list[i];
                    let stop = if item.missing_stop {
                        let next_start = list.get(i + 1).map(|n| n.start_ts).filter(|&ns| {
                            ns > item.start_ts && ns - item.start_ts <= MAX_INFERRED_DURATION_SECS
                        });
                        next_start.unwrap_or(item.start_ts + DEFAULT_MISSING_STOP_SECS)
                    } else {
                        item.stop_ts
                    };
                    if stop <= item.start_ts {
                        continue;
                    }
                    if let Some(cutoff) = min_end_ts {
                        if stop < cutoff {
                            continue;
                        }
                    }
                    retained += 1;
                    out_rows.push(ResolvedProg {
                        start_ms: item.start_ts * 1000,
                        end_ms: stop * 1000,
                        title: item.title.clone(),
                        source_offset_seconds: item.source_offset_seconds,
                    });
                }
                if !out_rows.is_empty() {
                    programmes.insert(ch_id, out_rows);
                }
            }
            if programmes.is_empty() {
                Err("XMLTV has no valid programmes".to_string())
            } else {
                Ok(ParsedGuide {
                    channels,
                    programmes,
                    retained,
                    truncated,
                })
            }
        }
        Err(e) => Err(e.to_string()),
    }
}

#[cfg(test)]
pub fn parse_guide<R: BufRead>(reader: R) -> Value {
    parse_guide_since(reader, None)
}

pub fn parse_guide_since<R: BufRead>(reader: R, min_end_ts: Option<i64>) -> Value {
    match parse_guide_core(reader, min_end_ts) {
        Ok(guide) => {
            let channels: Vec<Value> = guide
                .channels
                .into_iter()
                .map(|(id, names)| json!([id, names]))
                .collect();
            let mut programmes: BTreeMap<String, Vec<Value>> = BTreeMap::new();
            for (ch_id, list) in guide.programmes {
                let rows = list
                    .into_iter()
                    .map(|p| json!([p.start_ms, p.end_ms, p.title, p.source_offset_seconds]))
                    .collect();
                programmes.insert(ch_id, rows);
            }
            json!({
                "ok": true,
                "channels": channels,
                "programmes": programmes,
                "count": guide.retained,
                "truncated": guide.truncated
            })
        }
        Err(err) => json!({"ok": false, "error": err}),
    }
}

#[cfg(any(target_os = "android", test))]
pub fn parse_guide_since_bin<R: BufRead>(reader: R, min_end_ts: Option<i64>) -> Vec<u8> {
    match parse_guide_core(reader, min_end_ts) {
        Ok(guide) => crate::bin_codec::encode_guide_bin(&guide),
        Err(err) => crate::bin_codec::encode_epg_error(&err),
    }
}

pub fn parse_file(path: &str) -> Value {
    parse_file_since(path, None)
}

pub fn parse_file_since(path: &str, min_end_ts: Option<i64>) -> Value {
    let Ok(file) = std::fs::File::open(path) else {
        return json!({"ok": false, "error": "cannot open XMLTV cache"});
    };
    let mut reader = BufReader::new(file);
    let gzip = reader
        .fill_buf()
        .map(|b| b.starts_with(&[0x1f, 0x8b]))
        .unwrap_or(false);
    if gzip {
        parse_guide_since(
            BufReader::new(flate2::read::GzDecoder::new(reader)),
            min_end_ts,
        )
    } else {
        parse_guide_since(reader, min_end_ts)
    }
}

#[cfg(any(target_os = "android", test))]
pub fn parse_file_since_bin(path: &str, min_end_ts: Option<i64>) -> Vec<u8> {
    let Ok(file) = std::fs::File::open(path) else {
        return crate::bin_codec::encode_epg_error("cannot open XMLTV cache");
    };
    let mut reader = BufReader::new(file);
    let gzip = reader
        .fill_buf()
        .map(|b| b.starts_with(&[0x1f, 0x8b]))
        .unwrap_or(false);
    if gzip {
        parse_guide_since_bin(
            BufReader::new(flate2::read::GzDecoder::new(reader)),
            min_end_ts,
        )
    } else {
        parse_guide_since_bin(reader, min_end_ts)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    const XML: &str = r#"<tv><channel id="c1"><display-name>中文频道</display-name></channel><programme channel="c1" start="20261118080000 +0800" stop="20261118090000 +0800"><title>早间新闻</title></programme></tv>"#;

    #[test]
    fn guide_retains_utc_offset_and_chinese() {
        let value = parse_guide(XML.as_bytes());
        assert_eq!(value["ok"], true);
        assert_eq!(value["channels"][0][1][0], "中文频道");
        assert_eq!(value["programmes"]["c1"][0][2], "早间新闻");
        assert_eq!(value["programmes"]["c1"][0][3], 28800);
        assert_eq!(
            value["programmes"]["c1"][0][1].as_i64().unwrap()
                - value["programmes"]["c1"][0][0].as_i64().unwrap(),
            3600000
        );
    }

    #[test]
    fn guide_infers_missing_stop_from_next_programme_and_fallback() {
        let xml = r#"<tv>
            <channel id="c1"><display-name>CCTV1</display-name></channel>
            <programme channel="c1" start="20261218080000 +0800"><title>第一档</title></programme>
            <programme channel="c1" start="20261218090000 +0800"><title>第二档</title></programme>
        </tv>"#;
        let value = parse_guide(xml.as_bytes());
        assert_eq!(value["ok"], true);
        assert_eq!(value["count"].as_u64(), Some(2));
        let rows = value["programmes"]["c1"].as_array().unwrap();
        assert_eq!(rows.len(), 2);
        // 第一档由第二档起播时间推断出 1 小时
        assert_eq!(
            rows[0][1].as_i64().unwrap() - rows[0][0].as_i64().unwrap(),
            3_600_000
        );
        // 末档按默认 30 分钟兜底
        assert_eq!(
            rows[1][1].as_i64().unwrap() - rows[1][0].as_i64().unwrap(),
            1_800_000
        );
    }

    #[test]
    fn budget_rejects_expanded_input_and_closes_reader() {
        let mut reader = Budget {
            inner: b"abc".as_slice(),
            remaining: 2,
        };
        let mut bytes = Vec::new();
        assert!(reader.read_to_end(&mut bytes).is_err());
        assert_eq!(bytes, b"ab");
    }

    #[test]
    fn file_bridge_decodes_bare_gzip_and_rejects_bad_xml() {
        let mut gzip = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
        gzip.write_all(XML.as_bytes()).unwrap();
        let bytes = gzip.finish().unwrap();
        let path = std::env::temp_dir().join(format!("iqtv-guide-{}.gz", std::process::id()));
        std::fs::write(&path, bytes).unwrap();
        assert_eq!(parse_file(path.to_str().unwrap())["ok"], true);
        let bin = parse_file_since_bin(path.to_str().unwrap(), None);
        assert_eq!(&bin[0..4], b"IQE1");
        assert_eq!(bin[5], 1);
        std::fs::remove_file(path).unwrap();
        assert_eq!(
            parse_guide(b"<html>not xmltv</html>".as_slice())["ok"],
            false
        );
        let err_bin = parse_guide_since_bin(b"<html>not xmltv</html>".as_slice(), None);
        assert_eq!(&err_bin[0..4], b"IQE1");
        assert_eq!(err_bin[5], 0);
    }

    #[test]
    fn guide_since_filters_expired_and_survives_over_100k_programmes() {
        let mut xml =
            String::from(r#"<tv><channel id="c1"><display-name>C1</display-name></channel>"#);
        // 100_050 expired programmes before cutoff + 2 recent programmes after cutoff
        for _ in 0..100_050 {
            xml.push_str(
                r#"<programme channel="c1" start="20200101000000 +0000" stop="20200101010000 +0000"><title>Old</title></programme>"#,
            );
        }
        xml.push_str(
            r#"<programme channel="c1" start="20261218080000 +0800" stop="20261218090000 +0800"><title>Fresh1</title></programme>"#,
        );
        xml.push_str(
            r#"<programme channel="c1" start="20261218090000 +0800" stop="20261218100000 +0800"><title>Fresh2</title></programme></tv>"#,
        );
        // cutoff = 2026-12-18T00:00:00Z = 1797552000
        let value = parse_guide_since(xml.as_bytes(), Some(1_797_552_000));
        assert_eq!(value["ok"], true);
        assert_eq!(value["count"].as_u64(), Some(2));
        assert_eq!(value["truncated"], false);
        assert_eq!(value["programmes"]["c1"].as_array().unwrap().len(), 2);
        assert_eq!(value["programmes"]["c1"][0][2], "Fresh1");
    }
}
