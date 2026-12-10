use chrono::{Datelike, Duration, FixedOffset, Months, NaiveDate, Utc, Weekday};
use sha2::{Digest, Sha256};
use uuid::Uuid;

use crate::model::{Recurrence, TimeType, TodoTask};
use crate::schedule_pattern::RepeatPattern;

pub fn today_shanghai() -> NaiveDate {
    let offset = FixedOffset::east_opt(8 * 60 * 60).expect("UTC+8 必须有效");
    Utc::now().with_timezone(&offset).date_naive()
}

pub fn normalize_start(time_type: TimeType, date: NaiveDate) -> Option<NaiveDate> {
    match time_type {
        TimeType::Day => Some(date),
        TimeType::Week => {
            let offset = match date.weekday() {
                Weekday::Mon => 0,
                Weekday::Tue => 1,
                Weekday::Wed => 2,
                Weekday::Thu => 3,
                Weekday::Fri => 4,
                Weekday::Sat => 5,
                Weekday::Sun => 6,
            };
            Some(date - Duration::days(offset))
        }
        TimeType::Month => NaiveDate::from_ymd_opt(date.year(), date.month(), 1),
        TimeType::Someday => None,
    }
}

pub fn next_start(time_type: TimeType, start: NaiveDate) -> Option<NaiveDate> {
    match time_type {
        TimeType::Day => start.checked_add_signed(Duration::days(1)),
        TimeType::Week => start.checked_add_signed(Duration::days(7)),
        TimeType::Month => start.checked_add_months(Months::new(1)),
        TimeType::Someday => None,
    }
}

/// 单条任务或当前重复实例的结束日（含当天）。
///
/// 重复任务的 `deadline_date` 是系列截止日，不是单期结束日；一次性任务的
/// `deadline_date` 才是自身结束日。缺少截止日的一次性任务从开始日起无限有效。
pub fn occurrence_end(task: &TodoTask) -> Option<NaiveDate> {
    let start = task.period_start?;
    if task.recurrence != Recurrence::Repeat {
        return Some(task.deadline_date.unwrap_or(NaiveDate::MAX));
    }
    let natural_end = match task.time_type {
        TimeType::Day => {
            // v3 单期只在开始日当天有效，不能因为旧字段或客户端差异拉长窗口。
            let span = if task.is_schedule_v3() {
                1
            } else if task.is_schedule_v2() {
                i64::from(task.repeat_every_days)
            } else {
                1
            };
            start.checked_add_signed(Duration::days(span - 1))
        }
        TimeType::Week => start.checked_add_signed(Duration::days(6)),
        TimeType::Month => next_start(TimeType::Month, start).and_then(|end| end.pred_opt()),
        TimeType::Someday => None,
    }?;
    Some(match task.series_cutoff() {
        Some(cutoff) if cutoff < start => start,
        Some(cutoff) if cutoff < natural_end => cutoff,
        _ => natural_end,
    })
}

pub fn is_expired(task: &TodoTask, reference_date: NaiveDate) -> bool {
    match task.recurrence {
        Recurrence::Once => task
            .deadline_date
            .is_some_and(|deadline| deadline < reference_date),
        Recurrence::Repeat => occurrence_end(task).is_some_and(|end| end < reference_date),
    }
}

pub fn is_active_on(task: &TodoTask, reference_date: NaiveDate) -> bool {
    let Some(start) = task.period_start else {
        return false;
    };
    if reference_date < start {
        return false;
    }
    match task.recurrence {
        Recurrence::Once => task
            .deadline_date
            .is_none_or(|deadline| reference_date <= deadline),
        Recurrence::Repeat => occurrence_end(task).is_some_and(|end| reference_date <= end),
    }
}

/// 下一期开始日。v3 严格按 repeatRule 推进；v2 按 1/7 天推进；
/// 周/月旧正文继续按自然周期推进。
pub fn next_occurrence_start(task: &TodoTask, start: NaiveDate) -> Option<NaiveDate> {
    if task.is_schedule_v3() {
        let rule = RepeatPattern::parse(task.repeat_rule.as_deref()?).ok()?;
        return rule.on_or_after(start, start.checked_add_signed(Duration::days(1))?);
    }
    if task.is_schedule_v2() && task.time_type == TimeType::Day {
        return start.checked_add_signed(Duration::days(i64::from(task.repeat_every_days)));
    }
    next_start(task.time_type, start)
}

/// 某个 occurrence 实际使用的提醒日。
///
/// 正偏移是用户选择的系列首次通知日：首个通知日之前生成的当前实例沿用
/// 这一天，它过去后按 occurrence 间隔推进；不能线性顺延，也不能取模提前。
/// 负偏移保持原提前量。
pub fn occurrence_reminder_date(
    task: &TodoTask,
    series_start: NaiveDate,
    occurrence_start: NaiveDate,
) -> Option<NaiveDate> {
    let reminder = task.reminder_date?;
    if task.is_schedule_v3() {
        // v3 提醒按发生日加固定偏移，不能沿用旧版“系列通知相位”跳跃逻辑。
        let offset = reminder.signed_duration_since(series_start);
        return occurrence_start.checked_add_signed(offset);
    }
    if reminder < series_start {
        let shift = occurrence_start.signed_duration_since(series_start);
        return reminder.checked_add_signed(shift);
    }
    let mut candidate = reminder;
    while candidate < occurrence_start {
        let next = next_occurrence_start(task, candidate)?;
        if next <= candidate {
            return None;
        }
        candidate = next;
    }
    Some(candidate)
}

/// 结算后下一期的对齐起点：保持系列原始相位推进，而不是从结算日重新起算。
///
/// 结算日不晚于系列起点时返回起点，由调用方按参考日继续推进；这样完成当天
/// 不会凭空生成下一期。新协议 1/7 天重复与旧周/月周期都适用。
pub fn next_occurrence_after(
    task: &TodoTask,
    series_start: NaiveDate,
    settled_day: NaiveDate,
) -> Option<NaiveDate> {
    if settled_day <= series_start {
        return Some(series_start);
    }
    if task.is_schedule_v3() {
        let rule = RepeatPattern::parse(task.repeat_rule.as_deref()?).ok()?;
        return rule.on_or_after(
            series_start,
            settled_day.checked_add_signed(Duration::days(1))?,
        );
    }
    if task.is_schedule_v2() && task.time_type == TimeType::Day {
        let interval = i64::from(task.repeat_every_days.max(1));
        let passed = settled_day.signed_duration_since(series_start).num_days() / interval;
        return series_start.checked_add_signed(Duration::days((passed + 1) * interval));
    }
    let mut next = next_occurrence_start(task, series_start)?;
    while next <= settled_day {
        next = next_occurrence_start(task, next)?;
    }
    Some(next)
}

pub fn occurrence_id(series_id: &str, time_type: TimeType, period_start: NaiveDate) -> String {
    let source = format!(
        "woo-todo-occurrence-v1|{}|{}|{}",
        series_id.to_lowercase(),
        time_type_wire(time_type),
        period_start.format("%Y-%m-%d")
    );
    let mut digest: [u8; 32] = Sha256::digest(source.as_bytes()).into();
    digest[6] = (digest[6] & 0x0f) | 0x50;
    digest[8] = (digest[8] & 0x3f) | 0x80;
    let mut bytes = [0_u8; 16];
    bytes.copy_from_slice(&digest[..16]);
    Uuid::from_bytes(bytes).hyphenated().to_string()
}

pub fn time_type_wire(value: TimeType) -> &'static str {
    match value {
        TimeType::Day => "day",
        TimeType::Week => "week",
        TimeType::Month => "month",
        TimeType::Someday => "someday",
    }
}
