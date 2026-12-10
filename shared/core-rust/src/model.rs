use std::cmp::Ordering;

use chrono::{Datelike, NaiveDate};
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use uuid::Uuid;

use crate::error::{CoreError, CoreResult};
use crate::period::normalize_start;
use crate::schedule_pattern::RepeatPattern;

pub const TIMEZONE: &str = "Asia/Shanghai";
pub const MAXIMUM_TITLE_CODE_POINTS: usize = 120;
pub const MAXIMUM_JSON_INTEGER: i64 = 9_007_199_254_740_991;
/// 新排期语义版本。缺失表示旧客户端写入的旧语义。
pub const SCHEDULE_VERSION_V2: u8 = 2;
/// v3 在 day + periodStart 上增加服务端可解析的重复规则与提醒方式。
pub const SCHEDULE_VERSION_V3: u8 = 3;
pub const REPEAT_INTERVAL_OPTIONS: [u8; 2] = [1, 7];

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TimeType {
    Day,
    Week,
    Month,
    Someday,
}

/// 任务分类标识。
///
/// 内置三类保留 `main` / `side` / `extra` 三个 id；其余 id 由用户在设备上自定义，
/// 分类的显示名与顺序属于显示配置，随同步下发，任务本身只保存 id。
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct QuestLine(String);

impl QuestLine {
    pub const MAIN_ID: &'static str = "main";
    pub const SIDE_ID: &'static str = "side";
    pub const EXTRA_ID: &'static str = "extra";
    pub const MAXIMUM_ID_BYTES: usize = 32;
    /// 与 schema 的上限保持一致。
    pub const MAXIMUM_DEFINITIONS: usize = 200;

    pub fn new(id: impl Into<String>) -> CoreResult<Self> {
        let value = id.into();
        if !is_valid_quest_line_id(&value) {
            return Err(CoreError::validation(
                "任务分类标识必须是 1-32 位小写字母、数字、下划线或连字符，且以字母或数字开头",
            ));
        }
        Ok(Self(value))
    }

    pub fn main() -> Self {
        Self(Self::MAIN_ID.to_owned())
    }

    pub fn side() -> Self {
        Self(Self::SIDE_ID.to_owned())
    }

    pub fn extra() -> Self {
        Self(Self::EXTRA_ID.to_owned())
    }

    /// 内置三分类，按默认优先级排列。
    pub fn builtin() -> [Self; 3] {
        [Self::main(), Self::side(), Self::extra()]
    }

    pub fn id(&self) -> &str {
        &self.0
    }

    pub fn is_builtin(&self) -> bool {
        matches!(
            self.0.as_str(),
            Self::MAIN_ID | Self::SIDE_ID | Self::EXTRA_ID
        )
    }
}

pub fn is_valid_quest_line_id(value: &str) -> bool {
    let bytes = value.as_bytes();
    if bytes.is_empty() || bytes.len() > QuestLine::MAXIMUM_ID_BYTES {
        return false;
    }
    let first = bytes[0];
    if !(first.is_ascii_lowercase() || first.is_ascii_digit()) {
        return false;
    }
    bytes[1..].iter().all(|byte| {
        byte.is_ascii_lowercase() || byte.is_ascii_digit() || *byte == b'_' || *byte == b'-'
    })
}

impl std::fmt::Display for QuestLine {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.0)
    }
}

impl From<QuestLine> for String {
    fn from(value: QuestLine) -> Self {
        value.0
    }
}

impl TryFrom<String> for QuestLine {
    type Error = CoreError;

    fn try_from(value: String) -> Result<Self, Self::Error> {
        Self::new(value)
    }
}

impl TryFrom<&str> for QuestLine {
    type Error = CoreError;

    fn try_from(value: &str) -> Result<Self, Self::Error> {
        Self::new(value)
    }
}

impl Serialize for QuestLine {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.serialize_str(&self.0)
    }
}

impl<'de> Deserialize<'de> for QuestLine {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        let raw = String::deserialize(deserializer)?;
        Self::new(raw).map_err(serde::de::Error::custom)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TaskState {
    Pending,
    Completed,
    Pass,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Recurrence {
    Once,
    Repeat,
}

/// v3 的提醒方式；缺失表示不额外声明。
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ReminderMode {
    Silent,
    Sound,
    Vibrate,
    Both,
}

impl ReminderMode {
    pub const fn wire_value(self) -> &'static str {
        match self {
            Self::Silent => "silent",
            Self::Sound => "sound",
            Self::Vibrate => "vibrate",
            Self::Both => "both",
        }
    }

    pub fn parse(value: &str) -> CoreResult<Self> {
        match value {
            "silent" => Ok(Self::Silent),
            "sound" => Ok(Self::Sound),
            "vibrate" => Ok(Self::Vibrate),
            "both" => Ok(Self::Both),
            _ => Err(CoreError::validation(
                "reminderMode 只能是 silent、sound、vibrate 或 both",
            )),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct ReminderTime {
    pub hour: u8,
    pub minute: u8,
}

impl ReminderTime {
    pub fn new(hour: u8, minute: u8) -> CoreResult<Self> {
        if hour > 23 || minute > 59 {
            return Err(CoreError::validation("提醒时间必须是有效的 HH:mm 墙钟时间"));
        }
        Ok(Self { hour, minute })
    }

    pub fn parse(value: &str) -> CoreResult<Self> {
        let (hour, minute) = value
            .split_once(':')
            .ok_or_else(|| CoreError::validation("提醒时间必须使用 HH:mm 格式"))?;
        if hour.len() != 2 || minute.len() != 2 {
            return Err(CoreError::validation("提醒时间必须使用 HH:mm 格式"));
        }
        Self::new(
            hour.parse()
                .map_err(|_| CoreError::validation("提醒小时无效"))?,
            minute
                .parse()
                .map_err(|_| CoreError::validation("提醒分钟无效"))?,
        )
    }

    pub fn wire_value(self) -> String {
        format!("{:02}:{:02}", self.hour, self.minute)
    }
}

impl Serialize for ReminderTime {
    fn serialize<S>(&self, serializer: S) -> Result<S::Ok, S::Error>
    where
        S: Serializer,
    {
        serializer.serialize_str(&self.wire_value())
    }
}

impl<'de> Deserialize<'de> for ReminderTime {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        let value = String::deserialize(deserializer)?;
        Self::parse(&value).map_err(serde::de::Error::custom)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TodoTask {
    pub id: String,
    pub series_id: String,
    pub title: String,
    pub time_type: TimeType,
    pub period_start: Option<NaiveDate>,
    #[serde(default = "default_timezone")]
    pub timezone: String,
    pub quest_line: QuestLine,
    pub state: TaskState,
    pub recurrence: Recurrence,
    /// 缺失表示旧排期语义；新客户端写入 2。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub schedule_version: Option<u8>,
    /// 重复间隔天数；仅重复任务使用，允许 1 或 7，默认 1。
    #[serde(
        default = "default_repeat_every_days",
        skip_serializing_if = "is_default_repeat_every_days"
    )]
    pub repeat_every_days: u8,
    /// 安卓闹钟提醒开关；Windows 仅保留字段并按提醒时间发通知。
    #[serde(default, skip_serializing_if = "is_false")]
    pub alarm_enabled: bool,
    /// v3 重复规则；缺省只允许用于 v2/旧任务。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub repeat_rule: Option<String>,
    /// v3 提醒方式；缺省保持平台默认行为。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reminder_mode: Option<ReminderMode>,
    pub sort_order: i32,
    pub created_at: i64,
    pub updated_at: i64,
    pub settled_at: Option<i64>,
    #[serde(default)]
    pub reminder_time: Option<ReminderTime>,
    /// 提醒日期；缺省时按 period_start 当天提醒，兼容旧任务。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reminder_date: Option<NaiveDate>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub deadline_date: Option<NaiveDate>,
}

impl TodoTask {
    #[allow(clippy::too_many_arguments)]
    pub fn create(
        title: &str,
        time_type: TimeType,
        reference_date: NaiveDate,
        quest_line: QuestLine,
        repeats: bool,
        sort_order: i32,
        now: i64,
        reminder_time: Option<ReminderTime>,
        reminder_date: Option<NaiveDate>,
        deadline_date: Option<NaiveDate>,
        id: Option<String>,
    ) -> CoreResult<Self> {
        Self::create_with_schedule(
            title,
            time_type,
            reference_date,
            quest_line,
            repeats,
            sort_order,
            now,
            reminder_time,
            reminder_date,
            deadline_date,
            id,
            None,
            1,
            false,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub fn create_with_schedule(
        title: &str,
        time_type: TimeType,
        reference_date: NaiveDate,
        quest_line: QuestLine,
        repeats: bool,
        sort_order: i32,
        now: i64,
        reminder_time: Option<ReminderTime>,
        reminder_date: Option<NaiveDate>,
        deadline_date: Option<NaiveDate>,
        id: Option<String>,
        schedule_version: Option<u8>,
        repeat_every_days: u8,
        alarm_enabled: bool,
    ) -> CoreResult<Self> {
        Self::create_with_pattern(
            title,
            time_type,
            reference_date,
            quest_line,
            repeats,
            sort_order,
            now,
            reminder_time,
            reminder_date,
            deadline_date,
            id,
            schedule_version,
            repeat_every_days,
            alarm_enabled,
            None,
            None,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub fn create_with_pattern(
        title: &str,
        time_type: TimeType,
        reference_date: NaiveDate,
        quest_line: QuestLine,
        repeats: bool,
        sort_order: i32,
        now: i64,
        reminder_time: Option<ReminderTime>,
        reminder_date: Option<NaiveDate>,
        deadline_date: Option<NaiveDate>,
        id: Option<String>,
        schedule_version: Option<u8>,
        repeat_every_days: u8,
        alarm_enabled: bool,
        repeat_rule: Option<&str>,
        reminder_mode: Option<ReminderMode>,
    ) -> CoreResult<Self> {
        let id = id.unwrap_or_else(|| Uuid::new_v4().hyphenated().to_string());
        let task = Self {
            series_id: id.clone(),
            id,
            title: validate_title(title)?,
            time_type,
            period_start: normalize_start(time_type, reference_date),
            timezone: TIMEZONE.to_owned(),
            quest_line,
            state: TaskState::Pending,
            recurrence: if repeats && time_type != TimeType::Someday {
                Recurrence::Repeat
            } else {
                Recurrence::Once
            },
            schedule_version,
            repeat_every_days,
            alarm_enabled,
            repeat_rule: repeat_rule.map(str::to_owned),
            reminder_mode,
            sort_order: sort_order.max(0),
            created_at: now,
            updated_at: now,
            settled_at: None,
            reminder_time,
            reminder_date,
            deadline_date,
        };
        task.validate()?;
        Ok(task)
    }

    pub fn validate(&self) -> CoreResult<()> {
        validate_identifier(&self.id, "任务 ID")?;
        validate_identifier(&self.series_id, "重复序列 ID")?;
        validate_title(&self.title)?;
        if self.sort_order < 0 {
            return Err(CoreError::validation("任务排序值不能为负数"));
        }
        if !matches!(
            self.schedule_version,
            None | Some(SCHEDULE_VERSION_V2) | Some(SCHEDULE_VERSION_V3)
        ) {
            return Err(CoreError::validation(
                "scheduleVersion 只支持 2 或 3，缺失表示旧排期",
            ));
        }
        validate_schedule_contract(
            self.schedule_version,
            self.time_type,
            self.period_start,
            self.recurrence,
            self.repeat_every_days,
            self.alarm_enabled,
            self.repeat_rule.as_deref(),
            self.reminder_mode,
            self.reminder_time.is_some(),
        )?;
        if self.alarm_enabled && self.reminder_time.is_none() {
            return Err(CoreError::validation(
                "alarmEnabled 必须与 reminderTime 同时设置",
            ));
        }
        validate_timestamp(self.created_at, "createdAt")?;
        validate_timestamp(self.updated_at, "updatedAt")?;
        if let Some(value) = self.settled_at {
            validate_timestamp(value, "settledAt")?;
        }
        if (self.time_type == TimeType::Someday) != self.period_start.is_none() {
            return Err(CoreError::validation(
                "日、周、月任务必须指定周期，闲时任务不能指定周期",
            ));
        }
        if let Some(start) = self.period_start
            && normalize_start(self.time_type, start) != Some(start)
        {
            return Err(CoreError::validation("任务周期起点未按日、周或月归一化"));
        }
        if let Some(deadline) = self.deadline_date
            && self.period_start.is_some_and(|start| deadline < start)
        {
            return Err(CoreError::validation("deadlineDate 不能早于 periodStart"));
        }
        if self
            .deadline_date
            .is_some_and(|deadline| !(1..=9999).contains(&deadline.year()))
        {
            return Err(CoreError::validation(
                "deadlineDate 必须是 0001-01-01 到 9999-12-31 之间的日期",
            ));
        }
        if let Some(date) = self.reminder_date {
            if !(1..=9999).contains(&date.year()) {
                return Err(CoreError::validation(
                    "reminderDate 必须是 0001-01-01 到 9999-12-31 之间的日期",
                ));
            }
            if self.reminder_time.is_none() {
                return Err(CoreError::validation(
                    "reminderDate 必须与非空 reminderTime 同时设置",
                ));
            }
        }
        if self.timezone != TIMEZONE {
            return Err(CoreError::validation("任务时区必须是 Asia/Shanghai"));
        }
        if self.time_type == TimeType::Someday {
            if self.recurrence != Recurrence::Once {
                return Err(CoreError::validation("闲时任务不能重复"));
            }
            if self.reminder_time.is_some() && self.reminder_date.is_none() {
                return Err(CoreError::validation(
                    "闲时任务设置提醒时必须指定 reminderDate",
                ));
            }
        }
        match (self.state, self.settled_at) {
            (TaskState::Pending, None) | (TaskState::Completed | TaskState::Pass, Some(_)) => {
                Ok(())
            }
            _ => Err(CoreError::validation(
                "pending 任务不能有结算时间，completed/pass 任务必须有结算时间",
            )),
        }
    }

    /// 实际触发提醒的日期。旧任务没有 `reminder_date` 时沿用开始日。
    pub fn effective_reminder_date(&self) -> Option<NaiveDate> {
        self.reminder_time?;
        self.reminder_date.or(self.period_start)
    }

    pub fn is_schedule_v2(&self) -> bool {
        self.schedule_version == Some(SCHEDULE_VERSION_V2)
    }

    pub fn is_schedule_v3(&self) -> bool {
        self.schedule_version == Some(SCHEDULE_VERSION_V3)
    }

    /// v2/v3 都以重复规则推进系列，旧协议仍按自然周期兼容。
    pub fn has_pattern_schedule(&self) -> bool {
        matches!(
            self.schedule_version,
            Some(SCHEDULE_VERSION_V2) | Some(SCHEDULE_VERSION_V3)
        )
    }

    /// 系列截止日（含当天）。仅重复任务有系列截止；一次性任务的 deadline 是单条结束日。
    pub fn series_cutoff(&self) -> Option<NaiveDate> {
        if self.recurrence != Recurrence::Repeat {
            return None;
        }
        if self.is_schedule_v2() || self.is_schedule_v3() {
            return self.deadline_date;
        }
        let start = self.period_start?;
        self.deadline_date.filter(|deadline| *deadline > start)
    }
}

pub fn default_repeat_every_days() -> u8 {
    1
}

/// 校验 v2/v3 的排期字段组合。协议与本地存储共用同一份规则，避免两端漂移。
#[allow(clippy::too_many_arguments)]
pub(crate) fn validate_schedule_contract(
    schedule_version: Option<u8>,
    time_type: TimeType,
    period_start: Option<NaiveDate>,
    recurrence: Recurrence,
    repeat_every_days: u8,
    alarm_enabled: bool,
    repeat_rule: Option<&str>,
    reminder_mode: Option<ReminderMode>,
    has_reminder_time: bool,
) -> CoreResult<()> {
    if !REPEAT_INTERVAL_OPTIONS.contains(&repeat_every_days) {
        return Err(CoreError::validation("repeatEveryDays 只能是 1 或 7"));
    }
    if recurrence == Recurrence::Once && repeat_every_days != 1 {
        return Err(CoreError::validation(
            "不重复任务的 repeatEveryDays 必须为 1",
        ));
    }
    if matches!(
        schedule_version,
        Some(SCHEDULE_VERSION_V2 | SCHEDULE_VERSION_V3)
    ) && period_start.is_none()
    {
        return Err(CoreError::validation(
            "scheduleVersion 2/3 任务必须指定开始日期",
        ));
    }
    if matches!(
        schedule_version,
        Some(SCHEDULE_VERSION_V2 | SCHEDULE_VERSION_V3)
    ) && time_type != TimeType::Day
    {
        return Err(CoreError::validation(
            "scheduleVersion 2/3 仅支持 timeType 为 day 的任务",
        ));
    }
    if schedule_version != Some(SCHEDULE_VERSION_V3) {
        if repeat_rule.is_some() {
            return Err(CoreError::validation(
                "repeatRule 只允许用于 scheduleVersion 3",
            ));
        }
        if reminder_mode.is_some() {
            return Err(CoreError::validation(
                "reminderMode 只允许用于 scheduleVersion 3",
            ));
        }
        return Ok(());
    }

    if repeat_every_days != 1 {
        return Err(CoreError::validation(
            "scheduleVersion 3 的 repeatEveryDays 必须为 1",
        ));
    }
    if alarm_enabled {
        return Err(CoreError::validation(
            "scheduleVersion 3 不支持 alarmEnabled",
        ));
    }
    match (recurrence, repeat_rule) {
        (Recurrence::Repeat, None) => {
            return Err(CoreError::validation(
                "scheduleVersion 3 重复任务必须指定 repeatRule",
            ));
        }
        (Recurrence::Once, Some(_)) => {
            return Err(CoreError::validation("不重复任务不能指定 repeatRule"));
        }
        (Recurrence::Repeat, Some(raw)) => {
            if raw.trim() != raw {
                return Err(CoreError::validation("repeatRule 不能包含首尾空白"));
            }
            RepeatPattern::parse(raw)?;
        }
        (Recurrence::Once, None) => {}
    }
    if reminder_mode.is_some() && !has_reminder_time {
        return Err(CoreError::validation(
            "reminderMode 必须与 reminderTime 同时设置",
        ));
    }
    Ok(())
}

pub fn is_default_repeat_every_days(value: &u8) -> bool {
    *value == 1
}

pub fn is_false(value: &bool) -> bool {
    !*value
}

fn default_timezone() -> String {
    TIMEZONE.to_owned()
}

pub fn validate_title(value: &str) -> CoreResult<String> {
    let normalized = value.trim();
    if normalized.is_empty() {
        return Err(CoreError::validation("任务标题不能为空"));
    }
    if normalized.chars().count() > MAXIMUM_TITLE_CODE_POINTS {
        return Err(CoreError::validation(
            "任务标题不能超过 120 个 Unicode code point",
        ));
    }
    Ok(normalized.to_owned())
}

fn validate_identifier(value: &str, label: &str) -> CoreResult<()> {
    if !(8..=128).contains(&value.len())
        || !value.bytes().all(|value| {
            value.is_ascii_alphanumeric() || matches!(value, b'.' | b'_' | b':' | b'-')
        })
    {
        return Err(CoreError::validation(format!(
            "{label} 必须是 8 到 128 位 ASCII 安全标识符"
        )));
    }
    Ok(())
}

fn validate_timestamp(value: i64, field: &str) -> CoreResult<()> {
    if !(0..=MAXIMUM_JSON_INTEGER).contains(&value) {
        return Err(CoreError::validation(format!(
            "{field} 必须位于 JSON safe integer 范围"
        )));
    }
    Ok(())
}

pub fn compare_tasks(left: &TodoTask, right: &TodoTask) -> Ordering {
    left.quest_line
        .cmp(&right.quest_line)
        .then_with(|| left.state.cmp(&right.state))
        .then_with(|| left.sort_order.cmp(&right.sort_order))
        .then_with(|| left.created_at.cmp(&right.created_at))
        .then_with(|| left.id.cmp(&right.id))
}

pub fn sort_tasks(tasks: &mut [TodoTask]) {
    tasks.sort_by(compare_tasks);
}
