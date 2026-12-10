use chrono::{Datelike, Duration, NaiveDate};

use crate::cn_work_calendar::is_workday;
use crate::error::{CoreError, CoreResult};

/// v3 重复规则。
///
/// 规则只描述“哪些日期属于同一个系列”，相位锚点由系列最早的实例单独保存。
/// 因此短月或闰日夹紧不会把 `M:1:31` / `Y:1:02-29` 改写成新的规则。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RepeatPattern {
    /// 中国大陆实际工作日；假日与调休数据未知时不猜测。
    CnWorkday,
    /// 每 `days` 天。
    EveryDays { days: u32 },
    /// 每 `weeks` 周的指定 ISO 星期（1=周一，7=周日），严格升序。
    EveryWeeks { weeks: u32, weekdays: Vec<u32> },
    /// 每 `months` 月的第 `day` 天；`None` 表示月末。
    EveryMonths { months: u32, day: Option<u32> },
    /// 每 `years` 年的指定公历月日；平年 02-29 夹紧为 02-28。
    EveryYears { years: u32, month: u32, day: u32 },
}

impl RepeatPattern {
    pub const MAXIMUM_INTERVAL: u32 = 99;
    const MAXIMUM_WORKDAY_SCAN_DAYS: i64 = 62;

    /// 解析规范形式规则。两端空白与 Kotlin/Swift 保持一致地忽略。
    pub fn parse(raw: &str) -> CoreResult<Self> {
        let value = raw.trim();
        if value == "CN_WORKDAY" {
            return Ok(Self::CnWorkday);
        }
        let mut parts = value.split(':');
        let kind = parts.next().unwrap_or_default();
        let first = parts.next();
        match kind {
            "D" => {
                let days = parse_positive_count(first.ok_or_else(invalid_rule)?)?;
                if parts.next().is_some() {
                    return Err(invalid_rule());
                }
                Ok(Self::EveryDays { days })
            }
            "W" => {
                let weeks = parse_positive_count(first.ok_or_else(invalid_rule)?)?;
                let weekdays = parse_weekdays(parts.next())?;
                if parts.next().is_some() {
                    return Err(invalid_rule());
                }
                Ok(Self::EveryWeeks { weeks, weekdays })
            }
            "M" => {
                let months = parse_positive_count(first.ok_or_else(invalid_rule)?)?;
                let day = parse_month_day(parts.next())?;
                if parts.next().is_some() {
                    return Err(invalid_rule());
                }
                Ok(Self::EveryMonths { months, day })
            }
            "Y" => {
                let years = parse_positive_count(first.ok_or_else(invalid_rule)?)?;
                let (month, day) = parse_month_and_day(parts.next())?;
                if parts.next().is_some() {
                    return Err(invalid_rule());
                }
                Ok(Self::EveryYears { years, month, day })
            }
            _ => Err(invalid_rule()),
        }
    }

    /// 从 `anchor` 开始、严格不早于 `date` 的第一个规则日期。
    ///
    /// `anchor` 是系列首期，必须原样保留。无法判断（工作日数据未知、日期越界）
    /// 时返回 `None`，调用方不得用自然日周期猜测。
    pub fn on_or_after(&self, anchor: NaiveDate, date: NaiveDate) -> Option<NaiveDate> {
        if date < anchor {
            return self.on_or_after_aligned(anchor, anchor);
        }
        self.on_or_after_aligned(anchor, date)
    }

    fn on_or_after_aligned(&self, anchor: NaiveDate, date: NaiveDate) -> Option<NaiveDate> {
        match self {
            Self::CnWorkday => {
                let mut candidate = date.max(anchor);
                for _ in 0..=Self::MAXIMUM_WORKDAY_SCAN_DAYS {
                    match is_workday(candidate) {
                        Some(true) => return Some(candidate),
                        Some(false) => {
                            candidate = candidate.checked_add_signed(Duration::days(1))?
                        }
                        // 假日数据只覆盖固定年份；未知年份保持未知，绝不猜测。
                        None => return None,
                    }
                }
                None
            }
            Self::EveryDays { days } => {
                if date <= anchor {
                    return Some(anchor);
                }
                let interval = i64::from(*days);
                let difference = date.signed_duration_since(anchor).num_days();
                let steps = (difference + interval - 1) / interval;
                anchor.checked_add_signed(Duration::days(steps * interval))
            }
            Self::EveryWeeks { weeks, weekdays } => {
                let anchor_monday = monday_of(anchor)?;
                let date_monday = monday_of(date)?;
                let block = if date <= anchor {
                    0
                } else {
                    let weeks_between = date_monday
                        .signed_duration_since(anchor_monday)
                        .num_days()
                        .div_euclid(7);
                    weeks_between.div_euclid(i64::from(*weeks)) * i64::from(*weeks)
                };
                for step in 0..2 {
                    let week_start = anchor_monday.checked_add_signed(Duration::days(
                        (block + step * i64::from(*weeks)) * 7,
                    ))?;
                    for weekday in weekdays {
                        let candidate = week_start
                            .checked_add_signed(Duration::days(i64::from(*weekday) - 1))?;
                        if candidate >= date && candidate >= anchor {
                            return Some(candidate);
                        }
                    }
                }
                None
            }
            Self::EveryMonths { months, day } => {
                let anchor_index = i64::from(anchor.year()) * 12 + i64::from(anchor.month()) - 1;
                let block = if date <= anchor {
                    0
                } else {
                    let date_index = i64::from(date.year()) * 12 + i64::from(date.month()) - 1;
                    (date_index - anchor_index).div_euclid(i64::from(*months)) * i64::from(*months)
                };
                for step in 0..2 {
                    let index = anchor_index + block + step * i64::from(*months);
                    let year = i32::try_from(index.div_euclid(12)).ok()?;
                    let month = u32::try_from(index.rem_euclid(12) + 1).ok()?;
                    let last_day = last_day_of_month(year, month)?;
                    let wanted = day.unwrap_or(last_day).min(last_day);
                    let candidate = NaiveDate::from_ymd_opt(year, month, wanted)?;
                    if candidate >= date && candidate >= anchor {
                        return Some(candidate);
                    }
                }
                None
            }
            Self::EveryYears { years, month, day } => {
                let block = if date <= anchor {
                    0
                } else {
                    (i64::from(date.year()) - i64::from(anchor.year()))
                        .div_euclid(i64::from(*years))
                        * i64::from(*years)
                };
                for step in 0..2 {
                    let year = i64::from(anchor.year()) + block + step * i64::from(*years);
                    let year = i32::try_from(year).ok()?;
                    let last_day = last_day_of_month(year, *month)?;
                    let candidate = NaiveDate::from_ymd_opt(year, *month, (*day).min(last_day))?;
                    if candidate >= date && candidate >= anchor {
                        return Some(candidate);
                    }
                }
                None
            }
        }
    }
}

fn monday_of(date: NaiveDate) -> Option<NaiveDate> {
    let offset = i64::from(date.weekday().number_from_monday()) - 1;
    date.checked_sub_signed(Duration::days(offset))
}

fn last_day_of_month(year: i32, month: u32) -> Option<u32> {
    let first_next = if month == 12 {
        NaiveDate::from_ymd_opt(year.checked_add(1)?, 1, 1)
    } else {
        NaiveDate::from_ymd_opt(year, month + 1, 1)
    }?;
    Some(first_next.pred_opt()?.day())
}

fn parse_positive_count(value: &str) -> CoreResult<u32> {
    if value.is_empty()
        || value.len() > 2
        || value.starts_with('0')
        || !value.bytes().all(|byte| byte.is_ascii_digit())
    {
        return Err(invalid_rule());
    }
    let parsed = value.parse::<u32>().map_err(|_| invalid_rule())?;
    if !(1..=RepeatPattern::MAXIMUM_INTERVAL).contains(&parsed) {
        return Err(invalid_rule());
    }
    Ok(parsed)
}

fn parse_weekdays(value: Option<&str>) -> CoreResult<Vec<u32>> {
    let value = value.ok_or_else(invalid_rule)?;
    if value.is_empty() || !value.bytes().all(|byte| (b'1'..=b'7').contains(&byte)) {
        return Err(invalid_rule());
    }
    let mut previous = 0;
    let mut weekdays = Vec::with_capacity(value.len());
    for byte in value.bytes() {
        let weekday = u32::from(byte - b'0');
        if weekday <= previous {
            return Err(invalid_rule());
        }
        previous = weekday;
        weekdays.push(weekday);
    }
    Ok(weekdays)
}

fn parse_month_day(value: Option<&str>) -> CoreResult<Option<u32>> {
    let value = value.ok_or_else(invalid_rule)?;
    if value == "L" {
        return Ok(None);
    }
    let day = parse_positive_count(value)?;
    if !(1..=31).contains(&day) {
        return Err(invalid_rule());
    }
    Ok(Some(day))
}

fn parse_month_and_day(value: Option<&str>) -> CoreResult<(u32, u32)> {
    let value = value.ok_or_else(invalid_rule)?;
    let (month, day) = value.split_once('-').ok_or_else(invalid_rule)?;
    if month.len() != 2 || day.len() != 2 {
        return Err(invalid_rule());
    }
    if !month.bytes().all(|byte| byte.is_ascii_digit())
        || !day.bytes().all(|byte| byte.is_ascii_digit())
    {
        return Err(invalid_rule());
    }
    let month = month.parse::<u32>().map_err(|_| invalid_rule())?;
    let day = day.parse::<u32>().map_err(|_| invalid_rule())?;
    if !(1..=12).contains(&month) {
        return Err(invalid_rule());
    }
    // 用闰年校验所有合法月日；02-29 必须被接受，之后的结算再按平年夹紧。
    if NaiveDate::from_ymd_opt(2000, month, day).is_none() {
        return Err(invalid_rule());
    }
    Ok((month, day))
}

fn invalid_rule() -> CoreError {
    CoreError::validation(
        "repeatRule 必须是 CN_WORKDAY、D:n、W:n:digits、M:n:(1..31|L) 或 Y:n:MM-DD",
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn date(value: &str) -> NaiveDate {
        NaiveDate::parse_from_str(value, "%Y-%m-%d").expect("日期有效")
    }

    fn parse(value: &str) -> RepeatPattern {
        RepeatPattern::parse(value).unwrap_or_else(|error| panic!("规则有效 {value:?}: {error:?}"))
    }

    #[test]
    fn parses_all_rule_forms_and_rejects_non_canonical_values() {
        assert_eq!(parse("CN_WORKDAY"), RepeatPattern::CnWorkday);
        assert_eq!(parse(" D:99 "), RepeatPattern::EveryDays { days: 99 });
        assert_eq!(
            parse("W:9:1357"),
            RepeatPattern::EveryWeeks {
                weeks: 9,
                weekdays: vec![1, 3, 5, 7]
            }
        );
        assert_eq!(
            parse("M:1:L"),
            RepeatPattern::EveryMonths {
                months: 1,
                day: None
            }
        );
        assert_eq!(
            parse("Y:4:02-29"),
            RepeatPattern::EveryYears {
                years: 4,
                month: 2,
                day: 29
            }
        );
        for invalid in [
            "",
            "D:0",
            "D:01",
            "D:100",
            "D:1:2",
            "W:1:",
            "W:1:11",
            "W:1:21",
            "W:1:8",
            "W:1:1:2",
            "M:1:0",
            "M:1:32",
            "M:1:L:1",
            "Y:1:02-30",
            "Y:1:13-01",
            "Y:1:2-01",
            "CN_WORKDAY ",
        ] {
            if invalid == "CN_WORKDAY " {
                // 两端空白与 Kotlin/Swift 一致，允许忽略。
                assert!(RepeatPattern::parse(invalid).is_ok());
            } else {
                assert!(RepeatPattern::parse(invalid).is_err(), "应拒绝 {invalid:?}");
            }
        }
    }

    #[test]
    fn every_days_and_weeks_keep_the_original_phase() {
        let anchor = date("2026-07-24");
        assert_eq!(
            parse("D:3").on_or_after(anchor, date("2026-07-25")),
            Some(date("2026-07-27"))
        );
        assert_eq!(
            parse("D:3").on_or_after(anchor, date("2026-08-01")),
            Some(date("2026-08-02"))
        );
        let weekly = parse("W:2:13");
        assert_eq!(
            weekly.on_or_after(anchor, date("2026-07-24")),
            Some(date("2026-08-03"))
        );
        assert_eq!(
            weekly.on_or_after(anchor, date("2026-08-04")),
            Some(date("2026-08-05"))
        );
        assert_eq!(
            weekly.on_or_after(anchor, date("2026-08-10")),
            Some(date("2026-08-17"))
        );
    }

    #[test]
    fn month_end_clamping_preserves_the_original_day() {
        let january = date("2025-01-31");
        let monthly = parse("M:1:31");
        assert_eq!(
            monthly.on_or_after(january, date("2025-02-01")),
            Some(date("2025-02-28"))
        );
        assert_eq!(
            monthly.on_or_after(january, date("2025-03-01")),
            Some(date("2025-03-31"))
        );
        assert_eq!(
            parse("M:1:L").on_or_after(date("2024-01-01"), date("2024-02-01")),
            Some(date("2024-02-29"))
        );
        assert_eq!(
            parse("M:2:31").on_or_after(january, date("2025-03-01")),
            Some(date("2025-03-31"))
        );
    }

    #[test]
    fn leap_day_falls_back_to_february_28_in_common_years() {
        let leap = date("2024-02-29");
        let yearly = parse("Y:1:02-29");
        assert_eq!(
            yearly.on_or_after(leap, date("2025-02-28")),
            Some(date("2025-02-28"))
        );
        assert_eq!(
            yearly.on_or_after(leap, date("2025-03-01")),
            Some(date("2026-02-28"))
        );
        assert_eq!(
            yearly.on_or_after(leap, date("2027-03-01")),
            Some(date("2028-02-29"))
        );
    }

    #[test]
    fn workday_rule_does_not_guess_unknown_years() {
        assert_eq!(
            parse("CN_WORKDAY").on_or_after(date("2026-10-01"), date("2026-10-01")),
            Some(date("2026-10-08"))
        );
        assert_eq!(
            parse("CN_WORKDAY").on_or_after(date("2027-12-31"), date("2028-01-01")),
            None
        );
    }
}
