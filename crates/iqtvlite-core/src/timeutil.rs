//! 时间处理工具：XMLTV 时间解析、固定时区偏移换算、格式化。
//!
//! 零外部依赖，采用 Howard Hinnant 的公历算法（`civil_from_days` / `days_from_civil`），
//! 避免在 Android 动态库里拖入未打包 tzdb 的大型日期/过程宏依赖。

/// 一个「带偏移量的民用时间」。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LocalDateTime {
    pub year: i16,
    pub month: i8,
    pub day: i8,
    pub hour: i8,
    pub minute: i8,
    pub second: i8,
}

/// Howard Hinnant 算法：自 1970-01-01 起的整天数 → `(year, month, day)`。
fn civil_from_days(days: i64) -> (i64, u8, u8) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64; // [0, 146096]
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365; // [0, 399]
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100); // [0, 365]
    let mp = (5 * doy + 2) / 153; // [0, 11]
    let d = doy - (153 * mp + 2) / 5 + 1; // [1, 31]
    let m = if mp < 10 { mp + 3 } else { mp - 9 }; // [1, 12]
    let y = y + if m <= 2 { 1 } else { 0 };
    (y, m as u8, d as u8)
}

/// Howard Hinnant 算法：`(year, month, day)` → 自 1970-01-01 起的整天数。
fn days_from_civil(year: i64, month: u8, day: u8) -> i64 {
    let y = year - if month <= 2 { 1 } else { 0 };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = (y - era * 400) as u64; // [0, 399]
    let m = u64::from(month);
    let d = u64::from(day);
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + d - 1; // [0, 365]
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy; // [0, 146096]
    era * 146_097 + doe as i64 - 719_468
}

fn is_leap_year(year: i32) -> bool {
    (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)
}

fn days_in_month(year: i32, month: u8) -> u8 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 => {
            if is_leap_year(year) {
                29
            } else {
                28
            }
        }
        _ => 0,
    }
}

/// 把 Unix 秒 + 固定偏移量转成民用时间。
pub fn from_unix(ts: i64, offset_secs: i32) -> LocalDateTime {
    let Some(total) = ts.checked_add(i64::from(offset_secs)) else {
        return LocalDateTime {
            year: 1970,
            month: 1,
            day: 1,
            hour: 0,
            minute: 0,
            second: 0,
        };
    };
    let days = total.div_euclid(86_400);
    let secs = total.rem_euclid(86_400);
    let (y, m, d) = civil_from_days(days);
    let Ok(year) = i16::try_from(y) else {
        return LocalDateTime {
            year: 1970,
            month: 1,
            day: 1,
            hour: 0,
            minute: 0,
            second: 0,
        };
    };
    LocalDateTime {
        year,
        month: m as i8,
        day: d as i8,
        hour: (secs / 3600) as i8,
        minute: ((secs % 3600) / 60) as i8,
        second: (secs % 60) as i8,
    }
}

/// 查询固定时区偏移（秒）。
///
/// 支持 `UTC`/`GMT`/`Z`、`+0800`/`+08:00`/`-0500`、`UTC+8`/`GMT+08:00` 及常见固定偏移名；
/// 未知或需动态 DST 数据库的 IANA 时区名返回 `None`（调用方退回 UTC）。
pub fn offset_for_zone(zone: &str, _ts: i64) -> Option<i32> {
    let trimmed = zone.trim();
    if trimmed.is_empty() {
        return None;
    }
    let upper = trimmed.to_ascii_uppercase();
    match upper.as_str() {
        "UTC" | "GMT" | "Z" => return Some(0),
        "ASIA/SHANGHAI" | "ASIA/CHONGQING" | "ASIA/HARBIN" | "ASIA/HONG_KONG" | "ASIA/TAIPEI"
        | "ASIA/SINGAPORE" | "PRC" | "CST" => return Some(8 * 3600),
        "ASIA/TOKYO" | "ASIA/SEOUL" => return Some(9 * 3600),
        _ => {}
    }
    let rest = upper
        .strip_prefix("UTC")
        .or_else(|| upper.strip_prefix("GMT"))
        .unwrap_or(&upper);
    let (offset, unknown) = parse_zone(rest)?;
    if unknown {
        None
    } else {
        Some(offset)
    }
}

/// 按 strftime 风格格式化。
///
/// 支持 `%Y %y %m %d %H %M %S %F %T %%` 等常见指令。
pub fn format(dt: LocalDateTime, fmt: &str) -> String {
    if !(1..=12).contains(&dt.month)
        || !(1..=31).contains(&dt.day)
        || !(0..=23).contains(&dt.hour)
        || !(0..=59).contains(&dt.minute)
        || !(0..=59).contains(&dt.second)
    {
        return String::new();
    }
    let mut out = String::with_capacity(fmt.len() + 8);
    let mut chars = fmt.chars();
    while let Some(c) = chars.next() {
        if c != '%' {
            out.push(c);
            continue;
        }
        match chars.next() {
            Some('Y') => out.push_str(&format!("{:04}", dt.year)),
            Some('y') => out.push_str(&format!("{:02}", dt.year.rem_euclid(100))),
            Some('m') => out.push_str(&format!("{:02}", dt.month)),
            Some('d') => out.push_str(&format!("{:02}", dt.day)),
            Some('H') => out.push_str(&format!("{:02}", dt.hour)),
            Some('M') => out.push_str(&format!("{:02}", dt.minute)),
            Some('S') => out.push_str(&format!("{:02}", dt.second)),
            Some('F') => out.push_str(&format!("{:04}-{:02}-{:02}", dt.year, dt.month, dt.day)),
            Some('T') => out.push_str(&format!("{:02}:{:02}:{:02}", dt.hour, dt.minute, dt.second)),
            Some('%') => out.push('%'),
            Some(other) => {
                out.push('%');
                out.push(other);
            }
            None => out.push('%'),
        }
    }
    out
}

/// ISO-8601（UTC）。
pub fn iso8601(ts: i64) -> String {
    let dt = from_unix(ts, 0);
    format(dt, "%Y-%m-%dT%H:%M:%SZ")
}

/// 取日期分量。名称取自 Kodi / OTT Nav 的模板语法。
pub fn component(dt: LocalDateTime, name: &str) -> String {
    match name {
        "Y" | "EY" | "year" | "start-year" => format!("{:04}", dt.year),
        "y" | "start-yr" => format!("{:02}", dt.year.rem_euclid(100)),
        "m" | "Em" | "month" | "start-month" => format!("{:02}", dt.month),
        "d" | "Ed" | "day" | "start-day" => format!("{:02}", dt.day),
        "H" | "EH" | "hour" | "start-hour" => format!("{:02}", dt.hour),
        "M" | "EM" | "minute" | "start-minute" => format!("{:02}", dt.minute),
        "S" | "ES" | "second" | "start-second" => format!("{:02}", dt.second),
        // 「结束时刻」的变体（OTT Nav 的 ${end-year} 等）
        "end-year" => format!("{:04}", dt.year),
        "end-month" => format!("{:02}", dt.month),
        "end-day" => format!("{:02}", dt.day),
        "end-hour" => format!("{:02}", dt.hour),
        "end-minute" => format!("{:02}", dt.minute),
        "end-sec" | "end-second" => format!("{:02}", dt.second),
        _ => String::new(),
    }
}

// ---------------------------------------------------------------------------
// XMLTV 时间解析
// ---------------------------------------------------------------------------

/// XMLTV 时间解析结果。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ParsedTime {
    /// Unix 秒（UTC）
    pub unix: i64,
    /// 是否因为无法识别的时区而按 UTC 处理
    pub timezone_unknown: bool,
}

/// 解析 XMLTV 的 `start` / `stop` 属性。
///
/// DTD 原文：*"They can be `'YYYYMMDDhhmmss'` or some initial substring…
/// You can also append a timezone to the end; if no explicit timezone is given,
/// **UTC is assumed**."*
///
/// 规则（已按 better-iptv 的单测行为对齐）：
/// - 数字段长度必须是 `4|6|8|10|12|14`；缺月日 → `1`；缺时分秒 → `0`。
/// - `24:00:00` 接受为**次日**午夜；其他 24 点、60 秒拒绝。
/// - 时区 token = 数字后第一个空白分隔词（`"… +0200 CEST"` → `+0200`）。
/// - 偏移：`+0200` / `+02:00` / `-0500`；`Z`/`UTC`/`GMT` = 0；`BST` = +60；
///   其他（`CEST`、`+2`、`0200`）视为**未知** → 按 UTC 处理但打标记。
/// - `|offset| >= 1440` 视为未知。
pub fn parse_xmltv_time(raw: &str) -> Option<ParsedTime> {
    let raw = raw.trim();
    if raw.is_empty() {
        return None;
    }

    // 拆出数字部分与时区部分
    let (digits, zone_token) = match raw.find(|c: char| !c.is_ascii_digit()) {
        Some(idx) => (&raw[..idx], raw[idx..].trim()),
        None => (raw, ""),
    };

    if !matches!(digits.len(), 4 | 6 | 8 | 10 | 12 | 14) {
        return None;
    }

    let year: i16 = digits[0..4].parse().ok()?;
    let month: u8 = if digits.len() >= 6 {
        digits[4..6].parse().ok()?
    } else {
        1
    };
    let day: u8 = if digits.len() >= 8 {
        digits[6..8].parse().ok()?
    } else {
        1
    };
    let hour: u8 = if digits.len() >= 10 {
        digits[8..10].parse().ok()?
    } else {
        0
    };
    let minute: u8 = if digits.len() >= 12 {
        digits[10..12].parse().ok()?
    } else {
        0
    };
    let second: u8 = if digits.len() >= 14 {
        digits[12..14].parse().ok()?
    } else {
        0
    };

    if !(1..=12).contains(&month) {
        return None;
    }
    let max_day = days_in_month(i32::from(year), month);
    if day < 1 || day > max_day {
        return None;
    }
    if minute > 59 || second > 59 {
        return None;
    }
    // 24:00:00 是合法的（次日午夜），其他 24 点不合法
    let day_rollover = if hour == 24 {
        if minute != 0 || second != 0 {
            return None;
        }
        1i64
    } else if hour > 23 {
        return None;
    } else {
        0i64
    };
    let hour = if day_rollover == 1 { 0 } else { hour };

    // 时区
    let (offset_secs, timezone_unknown) = parse_zone(zone_token)?;

    let days = days_from_civil(i64::from(year), month, day) + day_rollover;
    let unix = days * 86_400 + i64::from(hour) * 3600 + i64::from(minute) * 60 + i64::from(second)
        - i64::from(offset_secs);

    Some(ParsedTime {
        unix,
        timezone_unknown,
    })
}

/// 解析时区 token → (偏移秒数, 是否未知)。
fn parse_zone(token: &str) -> Option<(i32, bool)> {
    if token.is_empty() {
        return Some((0, false)); // DTD：缺省即 UTC
    }
    let first = token
        .split_whitespace()
        .next()
        .unwrap_or("")
        .to_ascii_uppercase();
    match first.as_str() {
        "Z" | "UTC" | "GMT" => return Some((0, false)),
        "BST" => return Some((3600, false)),
        _ => {}
    }
    // 数值偏移：+0200 / +02:00 / -0500
    let (sign, rest) = match first.as_bytes().first()? {
        b'+' => (1, &first[1..]),
        b'-' => (-1, &first[1..]),
        _ => return Some((0, true)), // 无法识别 → 未知，按 UTC
    };
    let digits: String = rest.chars().filter(|c| c.is_ascii_digit()).collect();
    let (h, m) = match digits.len() {
        4 => (
            digits[0..2].parse::<i32>().ok()?,
            digits[2..4].parse::<i32>().ok()?,
        ),
        2 => (digits[0..2].parse::<i32>().ok()?, 0),
        _ => return Some((0, true)),
    };
    if h > 23 || m > 59 {
        return Some((0, true));
    }
    let total = sign * (h * 3600 + m * 60);
    // 阈值 1440 是**分钟**（= 24 小时）。这里 total 是秒，所以要 ×60。
    if total.abs() >= 1440 * 60 {
        return Some((0, true));
    }
    Some((total, false))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_full_timestamp_utc() {
        let t = parse_xmltv_time("20000728173300").unwrap();
        assert!(!t.timezone_unknown);
        // 2000-07-28 17:33:00 UTC
        assert_eq!(iso8601(t.unix), "2000-07-28T17:33:00Z");
    }

    #[test]
    fn parses_with_explicit_offset() {
        let t = parse_xmltv_time("19880523083000 +0300").unwrap();
        assert_eq!(iso8601(t.unix), "1988-05-23T05:30:00Z");
        assert!(!t.timezone_unknown);
    }

    #[test]
    fn parses_offset_with_colon() {
        let a = parse_xmltv_time("19880523083000 +0300").unwrap();
        let b = parse_xmltv_time("19880523083000 +03:00").unwrap();
        assert_eq!(a.unix, b.unix);
    }

    #[test]
    fn zone_suffix_after_offset_is_ignored_for_value() {
        // 时区 token 取数字后的第一个词 → "+0200"，CEST 这个尾巴被忽略
        // 本地 2002-09-01 00:00 @ UTC+2 → UTC 2002-08-31 22:00
        let t = parse_xmltv_time("20020901000000 +0200 CEST").unwrap();
        assert_eq!(iso8601(t.unix), "2002-08-31T22:00:00Z");
    }

    #[test]
    fn missing_zone_defaults_to_utc() {
        let t = parse_xmltv_time("20020901000000").unwrap();
        assert_eq!(iso8601(t.unix), "2002-09-01T00:00:00Z");
        assert!(!t.timezone_unknown);
    }

    #[test]
    fn short_forms_fill_defaults() {
        // 只有年份
        let t = parse_xmltv_time("2002").unwrap();
        assert_eq!(iso8601(t.unix), "2002-01-01T00:00:00Z");
        // 年 + 月
        let t = parse_xmltv_time("200209").unwrap();
        assert_eq!(iso8601(t.unix), "2002-09-01T00:00:00Z");
    }

    #[test]
    fn rejects_invalid_lengths_and_calendar_dates() {
        assert!(parse_xmltv_time("200").is_none());
        assert!(parse_xmltv_time("2000010100000000").is_none());
        assert!(parse_xmltv_time("abc").is_none());
        assert!(parse_xmltv_time("").is_none());
        assert!(parse_xmltv_time("20230229000000").is_none());
        assert!(parse_xmltv_time("20240229000000").is_some());
    }

    #[test]
    fn accepts_24_00_00_as_next_midnight() {
        let t = parse_xmltv_time("20240101240000").unwrap();
        assert_eq!(iso8601(t.unix), "2024-01-02T00:00:00Z");
    }

    #[test]
    fn rejects_hour_24_with_minutes() {
        assert!(parse_xmltv_time("20240101240100").is_none());
    }

    #[test]
    fn rejects_sixty_seconds() {
        assert!(parse_xmltv_time("20240101000060").is_none());
    }

    #[test]
    fn unknown_zone_is_flagged_but_parsed() {
        let t = parse_xmltv_time("20240101000000 CEST").unwrap();
        assert!(t.timezone_unknown);
        assert_eq!(iso8601(t.unix), "2024-01-01T00:00:00Z");
    }

    #[test]
    fn bst_is_plus_one_hour() {
        let t = parse_xmltv_time("20240101000000 BST").unwrap();
        assert_eq!(iso8601(t.unix), "2023-12-31T23:00:00Z");
    }

    #[test]
    fn offset_beyond_24h_is_unknown() {
        let t = parse_xmltv_time("20240101000000 +2500").unwrap();
        assert!(t.timezone_unknown);
    }

    #[test]
    fn offset_for_zone_handles_common_fixed_zones() {
        assert_eq!(offset_for_zone("UTC", 0), Some(0));
        assert_eq!(offset_for_zone("Asia/Shanghai", 0), Some(28_800));
        assert_eq!(offset_for_zone("UTC+08:00", 0), Some(28_800));
        assert_eq!(offset_for_zone("-0500", 0), Some(-18_000));
    }

    #[test]
    fn formats_components() {
        let dt = LocalDateTime {
            year: 2024,
            month: 3,
            day: 7,
            hour: 9,
            minute: 5,
            second: 1,
        };
        assert_eq!(component(dt, "Y"), "2024");
        assert_eq!(component(dt, "m"), "03");
        assert_eq!(component(dt, "d"), "07");
        assert_eq!(component(dt, "H"), "09");
        assert_eq!(component(dt, "M"), "05");
        assert_eq!(component(dt, "S"), "01");
    }

    #[test]
    fn strftime_formatting_works() {
        let dt = LocalDateTime {
            year: 2024,
            month: 3,
            day: 7,
            hour: 9,
            minute: 5,
            second: 1,
        };
        assert_eq!(format(dt, "%Y%m%d%H%M%S"), "20240307090501");
        assert_eq!(format(dt, "%Y-%m-%d"), "2024-03-07");
    }
}
