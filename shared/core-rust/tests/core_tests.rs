use std::collections::HashSet;

use chrono::{FixedOffset, NaiveDate, TimeZone};
use rusqlite::Connection;
use tempfile::tempdir;
use woo_todo_core::{
    QuestLine, Recurrence, ReminderMode, ReminderTime, TaskRepository, TaskState, TimeType,
    TodoTask, WireDisplayConfigurationPayload, WireQuestLine, WireTaskPayload,
    calculate_statistics, notification_plans, notification_plans_for_window, occurrence_id, settle,
};

fn date(value: &str) -> NaiveDate {
    NaiveDate::parse_from_str(value, "%Y-%m-%d").expect("测试日期应有效")
}

fn task(id: &str, start: &str, repeats: bool, now: i64) -> TodoTask {
    TodoTask::create(
        "每日复盘",
        TimeType::Day,
        date(start),
        QuestLine::main(),
        repeats,
        0,
        now,
        Some(ReminderTime::new(9, 30).expect("测试提醒时间应有效")),
        None,
        None,
        Some(id.to_owned()),
    )
    .expect("测试任务应有效")
}

fn v3_task(id: &str, start: &str, rule: &str) -> TodoTask {
    let mut task = task(id, start, true, 1);
    task.schedule_version = Some(3);
    task.repeat_rule = Some(rule.to_owned());
    task.reminder_mode = Some(ReminderMode::Both);
    task.alarm_enabled = false;
    task.validate().expect("v3 测试任务应有效");
    task
}

#[test]
fn occurrence_id_matches_existing_clients() {
    assert_eq!(
        occurrence_id(
            "00000000-0000-4000-8000-000000000001",
            TimeType::Day,
            date("2026-07-16"),
        ),
        "62903272-1c56-5012-9f10-103da3868d05"
    );
}

#[test]
fn settlement_catches_up_and_is_idempotent_across_periods() {
    let mut original = task(
        "00000000-0000-4000-8000-000000000001",
        "2026-07-20",
        true,
        1,
    );
    original.deadline_date = Some(date("2026-07-21"));
    let first = settle(&[original], date("2026-07-24"), 2, &HashSet::new());
    // 旧长区间的 end 是系列截止：截止后不再补造任何周期。
    assert_eq!(first.tasks.len(), 1);
    assert_eq!(first.changed_task_ids.len(), 1);
    assert!(first.generated_task_ids.is_empty());
    assert_eq!(first.tasks[0].state, TaskState::Pass);

    let second = settle(&first.tasks, date("2026-07-24"), 3, &HashSet::new());
    assert_eq!(second.tasks, first.tasks);
    assert!(second.changed_task_ids.is_empty());
    assert!(second.generated_task_ids.is_empty());
}

#[test]
fn legacy_daily_single_day_deadline_is_an_infinite_series() {
    let mut original = task(
        "00000000-0000-4000-8000-000000000097",
        "2026-07-20",
        true,
        1,
    );
    original.deadline_date = Some(date("2026-07-20"));

    let result = settle(&[original], date("2026-07-22"), 2, &HashSet::new());
    assert_eq!(result.changed_task_ids.len(), 1);
    assert_eq!(result.generated_task_ids.len(), 1);
    let generated = result
        .tasks
        .iter()
        .find(|task| task.period_start == Some(date("2026-07-22")))
        .expect("旧 daily 单日截止应继续生成当前一期");
    assert_eq!(generated.deadline_date, None);
    assert_eq!(generated.state, TaskState::Pending);
}

#[test]
fn settlement_does_not_restore_deleted_occurrence() {
    let original = task(
        "00000000-0000-4000-8000-000000000099",
        "2026-07-23",
        true,
        1,
    );
    let deleted = occurrence_id(&original.series_id, TimeType::Day, date("2026-07-24"));
    let reserved = HashSet::from([deleted.clone()]);
    let result = settle(&[original], date("2026-07-24"), 2, &reserved);
    assert_eq!(result.tasks.len(), 1);
    assert!(result.tasks.iter().all(|task| task.id != deleted));
}

#[test]
fn overdue_once_task_stays_pending_until_user_settles_it() {
    let original = task(
        "00000000-0000-4000-8000-000000000098",
        "2026-07-20",
        false,
        1,
    );

    let result = settle(
        std::slice::from_ref(&original),
        date("2026-07-24"),
        2,
        &HashSet::new(),
    );

    assert_eq!(result.tasks, vec![original]);
    assert!(result.changed_task_ids.is_empty());
    assert!(result.generated_task_ids.is_empty());
}

#[test]
fn notification_plan_is_stable_and_only_contains_pending_scheduled_tasks() {
    let pending = task(
        "00000000-0000-4000-8000-000000000010",
        "2026-07-24",
        false,
        1,
    );
    let mut completed = task(
        "00000000-0000-4000-8000-000000000011",
        "2026-07-24",
        false,
        1,
    );
    completed.state = TaskState::Completed;
    completed.settled_at = Some(2);
    completed.updated_at = 2;
    let plans = notification_plans(&[completed, pending.clone()]);
    assert_eq!(plans.len(), 1);
    assert_eq!(plans[0].task_id, pending.id);
    assert_eq!(plans[0].fire_date, "2026-07-24");
    assert_eq!(plans[0].fire_time, "09:30");
    assert_eq!(
        plans[0].id,
        "task-reminder:00000000-0000-4000-8000-000000000010:2026-07-24:09:30"
    );
    assert_eq!(notification_plans(&[pending]), plans);
}

#[test]
fn notification_uses_explicit_reminder_date_with_legacy_fallback() {
    let mut explicit = task(
        "00000000-0000-4000-8000-000000000012",
        "2026-07-24",
        false,
        1,
    );
    explicit.reminder_date = Some(date("2026-07-23"));
    let legacy = task(
        "00000000-0000-4000-8000-000000000013",
        "2026-07-24",
        false,
        1,
    );
    let plans = notification_plans(&[explicit, legacy]);
    assert_eq!(plans.len(), 2);
    assert_eq!(plans[0].fire_date, "2026-07-23");
    assert_eq!(plans[1].fire_date, "2026-07-24");
}

#[test]
fn settlement_preserves_reminder_lead_days_across_periods() {
    let mut daily = task(
        "00000000-0000-4000-8000-000000000014",
        "2026-07-20",
        true,
        1,
    );
    daily.reminder_date = Some(date("2026-07-19"));
    let result = settle(
        &[daily],
        date("2026-07-22"),
        1_784_678_400_000,
        &HashSet::new(),
    );
    // 真实时钟下首次结算也只补当前一期，不补 7 月 21 日的历史实例。
    assert_eq!(result.generated_task_ids.len(), 1);
    assert!(result.tasks.iter().any(|task| {
        task.period_start == Some(date("2026-07-22"))
            && task.reminder_date == Some(date("2026-07-21"))
    }));

    let mut monthly = task(
        "00000000-0000-4000-8000-000000000015",
        "2026-01-01",
        true,
        1,
    );
    monthly.time_type = TimeType::Month;
    monthly.period_start = Some(date("2026-01-01"));
    monthly.reminder_date = Some(date("2025-12-30"));
    let result = settle(&[monthly], date("2026-03-02"), 2, &HashSet::new());
    assert!(
        result
            .tasks
            .iter()
            .all(|task| task.period_start != Some(date("2026-02-01")))
    );
    let march = result
        .tasks
        .iter()
        .find(|task| task.period_start == Some(date("2026-03-01")))
        .expect("应生成三月任务");
    assert_eq!(march.reminder_date, Some(date("2026-02-27")));
}

#[test]
fn settlement_keeps_positive_first_reminder_across_periods() {
    let mut weekly = task(
        "00000000-0000-4000-8000-000000000016",
        "2026-07-08",
        true,
        1,
    );
    weekly.schedule_version = Some(2);
    weekly.repeat_every_days = 7;
    weekly.reminder_date = Some(date("2026-07-11"));
    let result = settle(&[weekly], date("2026-07-15"), 2, &HashSet::new());
    let current = result
        .tasks
        .iter()
        .find(|task| task.period_start == Some(date("2026-07-15")))
        .expect("应生成当前周任务");
    assert_eq!(current.reminder_date, Some(date("2026-07-18")));

    let mut daily = task(
        "00000000-0000-4000-8000-000000000017",
        "2026-07-20",
        true,
        1,
    );
    daily.schedule_version = Some(2);
    daily.repeat_every_days = 1;
    daily.reminder_date = Some(date("2026-07-25"));
    let first = settle(&[daily], date("2026-07-22"), 2, &HashSet::new());
    assert!(first.tasks.iter().any(|task| {
        task.period_start == Some(date("2026-07-22"))
            && task.reminder_date == Some(date("2026-07-25"))
    }));
    let second = settle(&first.tasks, date("2026-07-26"), 3, &HashSet::new());
    assert!(second.tasks.iter().any(|task| {
        task.period_start == Some(date("2026-07-26"))
            && task.reminder_date == Some(date("2026-07-26"))
    }));
}

#[test]
fn notification_window_deduplicates_positive_reminder_days() {
    let mut daily = task(
        "00000000-0000-4000-8000-000000000018",
        "2026-07-20",
        true,
        1,
    );
    daily.schedule_version = Some(2);
    daily.repeat_every_days = 1;
    daily.reminder_date = Some(date("2026-07-25"));
    let plans = notification_plans_for_window(&[daily], date("2026-07-22"), 5, &HashSet::new());
    assert_eq!(
        plans
            .iter()
            .map(|plan| plan.fire_date.as_str())
            .collect::<Vec<_>>(),
        vec!["2026-07-25", "2026-07-26", "2026-07-27"]
    );
}

#[test]
fn settlement_stops_series_when_latest_occurrence_became_once() {
    let mut original = task(
        "00000000-0000-4000-8000-000000000301",
        "2026-07-01",
        true,
        1,
    );
    original.schedule_version = Some(2);
    original.repeat_every_days = 7;
    original.updated_at = 1;

    // 最新一期 7/8 被用户改成 once，结算不能从更早的 7/1 复活序列。
    let mut converted = original.clone();
    converted.id = occurrence_id(&original.series_id, TimeType::Day, date("2026-07-08"));
    converted.period_start = Some(date("2026-07-08"));
    converted.recurrence = Recurrence::Once;
    converted.repeat_every_days = 1;
    converted.updated_at = 100;
    let first = settle(
        &[original.clone(), converted.clone()],
        date("2026-08-20"),
        1_000,
        &HashSet::new(),
    );
    assert!(first.generated_task_ids.is_empty());
    assert!(
        first
            .tasks
            .iter()
            .all(|task| task.period_start <= Some(date("2026-07-08")))
    );
    assert_eq!(
        first
            .tasks
            .iter()
            .find(|task| task.id == original.id)
            .expect("旧实例仍存在")
            .state,
        TaskState::Pass
    );
    assert_eq!(
        first
            .tasks
            .iter()
            .find(|task| task.id == converted.id)
            .expect("once 实例仍存在")
            .state,
        TaskState::Pending
    );
    let second = settle(&first.tasks, date("2026-08-20"), 1_001, &HashSet::new());
    assert_eq!(second.tasks, first.tasks);
    assert!(second.changed_task_ids.is_empty());

    // 即使用户把 once 日期提前到 7/5，只要它是最后修改的实例，也不能复活。
    let mut moved = converted.clone();
    moved.period_start = Some(date("2026-07-05"));
    moved.id = occurrence_id(&original.series_id, TimeType::Day, date("2026-07-05"));
    let mut newer_repeat = original.clone();
    newer_repeat.id = occurrence_id(&original.series_id, TimeType::Day, date("2026-07-08"));
    newer_repeat.period_start = Some(date("2026-07-08"));
    newer_repeat.updated_at = 2;
    moved.updated_at = 200;
    let result = settle(
        &[original, moved, newer_repeat],
        date("2026-08-20"),
        2_000,
        &HashSet::new(),
    );
    assert!(result.generated_task_ids.is_empty());
    assert!(
        result
            .tasks
            .iter()
            .all(|task| task.period_start <= Some(date("2026-07-08")))
    );
    assert!(
        result
            .tasks
            .iter()
            .filter(|task| task.period_start <= Some(date("2026-07-08")))
            .all(
                |task| task.state != TaskState::Pending && task.settled_at.is_some()
                    || task.state == TaskState::Pending && task.recurrence == Recurrence::Once
            )
    );
    // 自动 pass 会抬高旧实例 updatedAt；重跑仍必须保持关闭。
    let rerun = settle(&result.tasks, date("2026-08-20"), 2_001, &HashSet::new());
    assert_eq!(rerun.tasks, result.tasks);
    assert!(rerun.changed_task_ids.is_empty());
    assert!(rerun.generated_task_ids.is_empty());
}

#[test]
fn settlement_stops_series_when_latest_occurrence_lost_its_date() {
    let mut original = task(
        "00000000-0000-4000-8000-000000000307",
        "2026-07-01",
        true,
        1,
    );
    original.schedule_version = Some(2);
    original.repeat_every_days = 7;
    original.updated_at = 1;

    // 最新一期被用户改成 someday（无日期），它不在 repeat 分组里，
    // 但同样必须终止序列，不能从更早的 7/1 复活。
    let mut converted = original.clone();
    converted.id = "00000000-0000-4000-8000-000000000308".to_owned();
    converted.time_type = TimeType::Someday;
    converted.period_start = None;
    converted.deadline_date = None;
    converted.recurrence = Recurrence::Once;
    converted.schedule_version = None;
    converted.repeat_every_days = 1;
    converted.updated_at = 100;

    let first = settle(
        &[original.clone(), converted.clone()],
        date("2026-08-20"),
        1_000,
        &HashSet::new(),
    );
    assert!(first.generated_task_ids.is_empty());
    assert_eq!(first.tasks.len(), 2);
    assert_eq!(
        first
            .tasks
            .iter()
            .find(|task| task.id == original.id)
            .expect("旧实例仍存在")
            .state,
        TaskState::Pass
    );
    assert_eq!(
        first
            .tasks
            .iter()
            .find(|task| task.id == converted.id)
            .expect("无日期实例仍存在")
            .state,
        TaskState::Pending
    );

    let again = settle(&first.tasks, date("2026-08-20"), 1_001, &HashSet::new());
    assert_eq!(again.tasks, first.tasks);
    assert!(again.changed_task_ids.is_empty());
    assert!(again.generated_task_ids.is_empty());
}

#[test]
fn settlement_passes_at_occurrence_window_end_and_keeps_updated_at_monotonic() {
    let offset = FixedOffset::east_opt(8 * 60 * 60).expect("UTC+8 必须有效");
    let millis = |value: &str| {
        offset
            .from_local_datetime(&date(value).and_hms_opt(0, 0, 0).expect("测试时间应有效"))
            .single()
            .expect("测试时间应可转换")
            .timestamp_millis()
    };
    let mut older = task(
        "00000000-0000-4000-8000-000000000302",
        "2026-07-01",
        true,
        1,
    );
    older.schedule_version = Some(2);
    older.repeat_every_days = 7;
    older.updated_at = millis("2026-07-10");
    let mut latest = older.clone();
    latest.id = occurrence_id(&older.series_id, TimeType::Day, date("2026-07-08"));
    latest.period_start = Some(date("2026-07-08"));
    latest.updated_at = millis("2026-07-11");

    let result = settle(
        &[older.clone(), latest.clone()],
        date("2026-07-20"),
        50,
        &HashSet::new(),
    );
    let passed_older = result
        .tasks
        .iter()
        .find(|task| task.id == older.id)
        .unwrap();
    let passed_latest = result
        .tasks
        .iter()
        .find(|task| task.id == latest.id)
        .unwrap();
    assert_eq!(passed_older.state, TaskState::Pass);
    assert_eq!(passed_older.settled_at, Some(millis("2026-07-07")));
    // 自动 pass 的 updatedAt 不能回退到窗口结束日之前。
    assert_eq!(passed_older.updated_at, millis("2026-07-10"));
    assert_eq!(passed_latest.state, TaskState::Pass);
    assert_eq!(passed_latest.settled_at, Some(millis("2026-07-14")));
    assert_eq!(passed_latest.updated_at, millis("2026-07-14"));
    let generated = result
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("应生成当前一期");
    assert_eq!(generated.period_start, Some(date("2026-07-15")));

    let again = settle(&result.tasks, date("2026-07-20"), 51, &HashSet::new());
    assert_eq!(again.tasks, result.tasks);
    assert!(again.changed_task_ids.is_empty());
    assert!(again.generated_task_ids.is_empty());
}

#[test]
fn settlement_does_not_backfill_current_occurrence_after_same_day_completion() {
    let mut completed = task(
        "00000000-0000-4000-8000-000000000303",
        "2026-07-20",
        true,
        1,
    );
    completed.schedule_version = Some(2);
    completed.repeat_every_days = 1;
    completed.state = TaskState::Completed;
    let offset = FixedOffset::east_opt(8 * 60 * 60).expect("UTC+8 必须有效");
    let completed_at = offset
        .from_local_datetime(
            &date("2026-07-20")
                .and_hms_opt(12, 0, 0)
                .expect("测试时间应有效"),
        )
        .single()
        .expect("测试时间应可转换")
        .timestamp_millis();
    completed.settled_at = Some(completed_at);
    completed.updated_at = completed_at;

    let same_day = settle(
        std::slice::from_ref(&completed),
        date("2026-07-20"),
        completed_at + 1,
        &HashSet::new(),
    );
    assert!(same_day.generated_task_ids.is_empty());
    assert_eq!(same_day.tasks, vec![completed.clone()]);
    let again = settle(
        &same_day.tasks,
        date("2026-07-20"),
        completed_at + 2,
        &HashSet::new(),
    );
    assert_eq!(again.tasks, same_day.tasks);

    let next_day = settle(
        &same_day.tasks,
        date("2026-07-21"),
        completed_at + 3,
        &HashSet::new(),
    );
    assert_eq!(next_day.generated_task_ids.len(), 1);
    assert!(
        next_day
            .tasks
            .iter()
            .any(|task| task.period_start == Some(date("2026-07-21"))
                && task.state == TaskState::Pending)
    );
    assert!(
        next_day
            .tasks
            .iter()
            .filter(|task| task.period_start == Some(date("2026-07-20")))
            .count()
            == 1
    );
}

#[test]
fn notification_window_projects_daily_and_weekly_occurrences() {
    let mut daily = task(
        "00000000-0000-4000-8000-000000000304",
        "2026-07-20",
        true,
        1,
    );
    daily.schedule_version = Some(2);
    daily.repeat_every_days = 1;
    let plans =
        notification_plans_for_window(&[daily.clone()], date("2026-07-20"), 3, &HashSet::new());
    assert_eq!(
        plans
            .iter()
            .map(|plan| plan.fire_date.as_str())
            .collect::<Vec<_>>(),
        vec!["2026-07-20", "2026-07-21", "2026-07-22", "2026-07-23"]
    );
    assert!(plans.iter().all(|plan| plan.fire_time == "09:30"));

    let mut weekly = task(
        "00000000-0000-4000-8000-000000000305",
        "2026-07-20",
        true,
        1,
    );
    weekly.schedule_version = Some(2);
    weekly.repeat_every_days = 7;
    let plans = notification_plans_for_window(&[weekly], date("2026-07-20"), 14, &HashSet::new());
    assert_eq!(
        plans
            .iter()
            .map(|plan| plan.fire_date.as_str())
            .collect::<Vec<_>>(),
        vec!["2026-07-20", "2026-07-27", "2026-08-03"]
    );

    let blocked = notification_plans_for_window(
        &[daily.clone()],
        date("2026-07-20"),
        3,
        &HashSet::from([occurrence_id(
            &daily.series_id,
            TimeType::Day,
            date("2026-07-21"),
        )]),
    );
    assert_eq!(blocked.len(), 1);
    assert_eq!(blocked[0].fire_date, "2026-07-20");
}

#[test]
fn notification_window_stops_after_latest_occurrence_lost_its_date() {
    let mut original = task(
        "00000000-0000-4000-8000-000000000309",
        "2026-07-20",
        true,
        1,
    );
    original.schedule_version = Some(2);
    original.repeat_every_days = 7;
    original.updated_at = 1;

    let mut converted = original.clone();
    converted.id = "00000000-0000-4000-8000-000000000310".to_owned();
    converted.time_type = TimeType::Someday;
    converted.period_start = None;
    converted.deadline_date = None;
    converted.recurrence = Recurrence::Once;
    converted.schedule_version = None;
    converted.repeat_every_days = 1;
    converted.reminder_date = None;
    converted.updated_at = 100;

    let plans = notification_plans_for_window(
        &[original.clone(), converted.clone()],
        date("2026-07-20"),
        30,
        &HashSet::new(),
    );
    // 只保留已存在的 7/20 当期计划，不再投影 7/27、8/3 等未来周期。
    assert_eq!(
        plans
            .iter()
            .map(|plan| plan.fire_date.as_str())
            .collect::<Vec<_>>(),
        vec!["2026-07-20"]
    );

    // 结算自动 pass 会抬高旧实例 updatedAt，通知重算仍应保持关闭。
    let settled = settle(
        &[original, converted],
        date("2026-08-20"),
        1_000,
        &HashSet::new(),
    );
    let plans =
        notification_plans_for_window(&settled.tasks, date("2026-08-20"), 30, &HashSet::new());
    assert!(plans.is_empty());
}

#[test]
fn wire_round_trips_legacy_task_without_schedule_fields() {
    let fixtures = include_str!("../../fixtures/task-validation-cases.json");
    let value: serde_json::Value = serde_json::from_str(fixtures).expect("fixture 应为 JSON");
    let payload = value["valid"]
        .as_array()
        .expect("valid 应为数组")
        .iter()
        .find(|entry| entry["name"] == "旧排期缺失 scheduleVersion 仍可导入")
        .expect("缺少旧排期 fixture")["payload"]
        .clone();
    let wire: WireTaskPayload = serde_json::from_value(payload).expect("旧正文应可读取");
    let task = wire.clone().into_task().expect("旧正文应可转成任务");
    assert_eq!(task.schedule_version, None);
    assert_eq!(task.repeat_every_days, 1);
    assert!(!task.alarm_enabled);
    let round_tripped = WireTaskPayload::from_task(&task).expect("旧任务应可导出");
    assert_eq!(round_tripped.schedule_version, None);
    assert_eq!(round_tripped.repeat_every_days, 1);
    assert!(!round_tripped.alarm_enabled);
    assert_eq!(round_tripped.period_start, wire.period_start);
    assert_eq!(round_tripped.deadline_date, wire.deadline_date);
    assert_eq!(
        serde_json::to_value(&round_tripped).expect("导出正文应可序列化"),
        serde_json::to_value(&wire).expect("原始正文应可序列化")
    );
}

#[test]
fn repository_round_trips_and_settles_idempotently() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("tasks.sqlite3");
    let mut repository = TaskRepository::open(&database).expect("应打开数据库");
    let id = repository
        .create(
            "月度复盘",
            TimeType::Month,
            date("2026-05-22"),
            QuestLine::main(),
            true,
            None,
            None,
            None,
            1,
        )
        .expect("应创建任务");
    assert_eq!(repository.find(&id).unwrap().unwrap().title, "月度复盘");
    let first = repository
        .settle_expired(date("2026-07-24"), 2)
        .expect("应结算任务");
    assert_eq!(first.tasks.len(), 2);
    drop(repository);

    let mut reopened = TaskRepository::open(&database).expect("应重新打开数据库");
    assert_eq!(reopened.fetch_all().unwrap().len(), 2);
    let second = reopened
        .settle_expired(date("2026-07-24"), 3)
        .expect("重复结算应成功");
    assert!(second.changed_task_ids.is_empty());
    assert!(second.generated_task_ids.is_empty());
}

#[test]
fn repository_round_trips_optional_deadline() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("deadline.sqlite3");
    let mut repository = TaskRepository::open(&database).expect("应打开数据库");
    let deadline = date("2026-08-05");

    let once_id = repository
        .create(
            "带截止日期的任务",
            TimeType::Day,
            date("2026-07-28"),
            QuestLine::main(),
            false,
            None,
            None,
            Some(deadline),
            1,
        )
        .expect("应创建一次性任务");
    assert_eq!(
        repository.find(&once_id).unwrap().unwrap().deadline_date,
        Some(deadline)
    );

    drop(repository);
    let reopened = TaskRepository::open(&database).expect("应重新打开数据库");
    assert_eq!(
        reopened.find(&once_id).unwrap().unwrap().deadline_date,
        Some(deadline)
    );
}

#[test]
fn repository_keeps_overdue_once_tasks_in_current_scope() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("overdue-once.sqlite3");
    let mut repository = TaskRepository::open(&database).expect("应打开数据库");
    let today = woo_todo_core::today_shanghai();
    let yesterday = today.pred_opt().expect("今天应有前一天");
    let once_id = repository
        .create(
            "跨日后仍待办",
            TimeType::Day,
            yesterday,
            QuestLine::main(),
            false,
            None,
            None,
            None,
            1,
        )
        .unwrap();
    let repeat_id = repository
        .create(
            "跨日重复任务",
            TimeType::Day,
            yesterday,
            QuestLine::side(),
            true,
            None,
            None,
            None,
            1,
        )
        .unwrap();

    let first = repository.settle_expired(today, 2).unwrap();
    assert_eq!(
        first.changed_task_ids,
        HashSet::from([repeat_id]).into_iter().collect()
    );
    assert_eq!(
        repository.find(&once_id).unwrap().unwrap().state,
        TaskState::Pending
    );
    let visible = repository
        .fetch_scope(TimeType::Day, today, false)
        .expect("应读取今日任务");
    assert!(visible.iter().any(|task| task.id == once_id));

    let second = repository.settle_expired(today, 3).unwrap();
    assert!(second.changed_task_ids.is_empty());
    assert!(second.generated_task_ids.is_empty());

    assert!(repository.complete(&once_id, 4).unwrap());
    assert!(repository.reopen_completed(&once_id, today, 5).unwrap());
    assert!(repository.pass(&once_id, 6).unwrap());
    let visible = repository
        .fetch_scope(TimeType::Day, today, false)
        .expect("应重新读取今日任务");
    assert!(visible.iter().all(|task| task.id != once_id));
}

#[test]
fn repository_migrates_v1_database_without_losing_tasks() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("legacy.sqlite3");
    let connection = Connection::open(&database).expect("应创建旧数据库");
    connection
        .execute_batch(
            r#"
            CREATE TABLE tasks(
              id TEXT NOT NULL PRIMARY KEY, series_id TEXT NOT NULL, title TEXT NOT NULL,
              time_type TEXT NOT NULL, period_start TEXT, quest_line TEXT NOT NULL,
              status TEXT NOT NULL, recurrence TEXT NOT NULL, sort_order INTEGER NOT NULL,
              created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, settled_at INTEGER,
              reminder_time TEXT
            );
            CREATE TABLE deleted_tasks(
              id TEXT NOT NULL PRIMARY KEY, deleted_at INTEGER NOT NULL
            );
            INSERT INTO tasks VALUES(
              '00000000-0000-4000-8000-000000000088',
              '00000000-0000-4000-8000-000000000088',
              '旧版任务', 'day', '2026-07-28', 'main', 'pending', 'once',
              0, 1, 1, NULL, NULL
            );
            PRAGMA user_version = 1;
            "#,
        )
        .expect("应写入旧数据库");
    drop(connection);

    let repository = TaskRepository::open(&database).expect("应迁移旧数据库");
    let restored = repository.fetch_all().expect("应读取迁移后的任务");
    assert_eq!(restored.len(), 1);
    assert_eq!(restored[0].title, "旧版任务");
    assert_eq!(restored[0].deadline_date, None);
    drop(repository);

    let connection = Connection::open(&database).unwrap();
    let version: i64 = connection
        .pragma_query_value(None, "user_version", |row| row.get(0))
        .unwrap();
    assert_eq!(version, 6);
}

#[test]
fn repository_rebuilds_legacy_table_that_forbids_someday_reminders() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("legacy-v3.sqlite3");
    let connection = Connection::open(&database).expect("应创建旧数据库");
    connection
        .execute_batch(
            r#"
            CREATE TABLE tasks(
              id TEXT NOT NULL PRIMARY KEY, series_id TEXT NOT NULL, title TEXT NOT NULL,
              time_type TEXT NOT NULL, period_start TEXT, quest_line TEXT NOT NULL,
              status TEXT NOT NULL, recurrence TEXT NOT NULL, sort_order INTEGER NOT NULL,
              created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, settled_at INTEGER,
              reminder_time TEXT, deadline_date TEXT,
              CHECK((time_type = 'someday' AND period_start IS NULL AND recurrence = 'once' AND reminder_time IS NULL)
                 OR (time_type != 'someday' AND period_start IS NOT NULL))
            );
            CREATE INDEX idx_tasks_scope ON tasks(time_type, period_start);
            CREATE INDEX idx_tasks_status ON tasks(status);
            CREATE TABLE deleted_tasks(
              id TEXT NOT NULL PRIMARY KEY, deleted_at INTEGER NOT NULL
            );
            INSERT INTO tasks VALUES(
              '00000000-0000-4000-8000-000000000089',
              '00000000-0000-4000-8000-000000000089',
              '旧版提醒任务', 'day', '2026-07-28', 'main', 'pending', 'once',
              0, 1, 1, NULL, '09:30', NULL
            );
            PRAGMA user_version = 3;
            "#,
        )
        .expect("应写入旧数据库");
    drop(connection);

    let mut repository = TaskRepository::open(&database).expect("应迁移旧数据库");
    let legacy = repository
        .find("00000000-0000-4000-8000-000000000089")
        .unwrap()
        .expect("旧任务应保留");
    assert_eq!(legacy.reminder_date, None);
    assert_eq!(legacy.effective_reminder_date(), Some(date("2026-07-28")));

    let someday_id = repository
        .create(
            "闲时提醒",
            TimeType::Someday,
            date("2026-07-28"),
            QuestLine::main(),
            false,
            Some(ReminderTime::new(9, 0).unwrap()),
            Some(date("2026-08-01")),
            None,
            2,
        )
        .unwrap();
    let someday = repository.find(&someday_id).unwrap().unwrap();
    assert_eq!(someday.reminder_date, Some(date("2026-08-01")));
    assert_eq!(someday.effective_reminder_date(), Some(date("2026-08-01")));

    let connection = Connection::open(&database).unwrap();
    let version: i64 = connection
        .pragma_query_value(None, "user_version", |row| row.get(0))
        .unwrap();
    assert_eq!(version, 6);
}

#[test]
fn repository_rebuild_preserves_schedule_fields() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("legacy-v5-rebuild.sqlite3");
    let connection = Connection::open(&database).expect("应创建旧数据库");
    connection
        .execute_batch(
            r#"
            CREATE TABLE tasks(
              id TEXT NOT NULL PRIMARY KEY, series_id TEXT NOT NULL, title TEXT NOT NULL,
              time_type TEXT NOT NULL, period_start TEXT, quest_line TEXT NOT NULL,
              status TEXT NOT NULL, recurrence TEXT NOT NULL,
              schedule_version INTEGER, repeat_every_days INTEGER NOT NULL DEFAULT 1,
              alarm_enabled INTEGER NOT NULL DEFAULT 0, sort_order INTEGER NOT NULL,
              created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, settled_at INTEGER,
              reminder_time TEXT, reminder_date TEXT, deadline_date TEXT,
              CHECK((time_type = 'someday' AND period_start IS NULL AND recurrence = 'once' AND reminder_time IS NULL)
                 OR (time_type != 'someday' AND period_start IS NOT NULL))
            );
            CREATE TABLE deleted_tasks(
              id TEXT NOT NULL PRIMARY KEY, deleted_at INTEGER NOT NULL
            );
            INSERT INTO tasks VALUES(
              '00000000-0000-4000-8000-000000000208',
              '00000000-0000-4000-8000-000000000208',
              '新字段周期', 'day', '2026-07-28', 'main', 'pending', 'repeat',
              2, 7, 1, 0, 1, 1, NULL, '09:30', '2026-07-27', '2026-08-31'
            );
            PRAGMA user_version = 4;
            "#,
        )
        .expect("应写入旧数据库");
    drop(connection);

    let repository = TaskRepository::open(&database).expect("应迁移旧数据库");
    let restored = repository
        .find("00000000-0000-4000-8000-000000000208")
        .unwrap()
        .expect("旧任务应保留");
    assert_eq!(restored.schedule_version, Some(2));
    assert_eq!(restored.repeat_every_days, 7);
    assert!(restored.alarm_enabled);
    assert_eq!(restored.deadline_date, Some(date("2026-08-31")));
}

#[test]
fn task_json_accepts_missing_deadline_and_round_trips_present_deadline() {
    let without_deadline = task(
        "00000000-0000-4000-8000-000000000087",
        "2026-07-28",
        false,
        1,
    );
    let mut legacy_json = serde_json::to_value(&without_deadline).unwrap();
    legacy_json
        .as_object_mut()
        .expect("任务 JSON 应为对象")
        .remove("deadlineDate");
    let decoded: TodoTask = serde_json::from_value(legacy_json).expect("应兼容旧正文");
    assert_eq!(decoded.deadline_date, None);

    let mut with_deadline = without_deadline;
    with_deadline.deadline_date = Some(date("2026-08-05"));
    let encoded = serde_json::to_value(&with_deadline).expect("应编码任务");
    assert_eq!(encoded["deadlineDate"], "2026-08-05");
    assert_eq!(
        serde_json::from_value::<TodoTask>(encoded)
            .unwrap()
            .deadline_date,
        with_deadline.deadline_date
    );

    with_deadline.deadline_date = NaiveDate::from_ymd_opt(0, 1, 1);
    assert!(with_deadline.validate().is_err());
}

#[test]
fn wire_task_round_trips_reminder_date_and_rejects_unpaired_values() {
    let mut value = task(
        "00000000-0000-4000-8000-000000000088",
        "2026-07-28",
        false,
        1,
    );
    value.reminder_date = Some(date("2026-07-27"));
    let wire = WireTaskPayload::from_task(&value).expect("应可编码提醒日期");
    assert_eq!(wire.reminder_date, Some(date("2026-07-27")));
    let encoded = serde_json::to_value(&wire).unwrap();
    assert_eq!(encoded["reminderDate"], "2026-07-27");
    assert_eq!(
        serde_json::from_value::<WireTaskPayload>(encoded.clone())
            .unwrap()
            .into_task()
            .unwrap()
            .reminder_date,
        Some(date("2026-07-27"))
    );

    let mut legacy = encoded;
    legacy.as_object_mut().unwrap().remove("reminderDate");
    let legacy = serde_json::from_value::<WireTaskPayload>(legacy)
        .expect("旧正文应兼容")
        .into_task()
        .expect("旧正文应可转任务");
    assert_eq!(legacy.reminder_date, None);
    assert_eq!(legacy.effective_reminder_date(), legacy.period_start);

    value.reminder_date = NaiveDate::from_ymd_opt(1, 1, 1);
    assert!(WireTaskPayload::from_task(&value).is_ok());
    value.reminder_date = NaiveDate::from_ymd_opt(9999, 12, 31);
    assert!(WireTaskPayload::from_task(&value).is_ok());
    value.reminder_date = NaiveDate::from_ymd_opt(0, 1, 1);
    assert!(WireTaskPayload::from_task(&value).is_err());

    let mut unpaired = task(
        "00000000-0000-4000-8000-000000000089",
        "2026-07-28",
        false,
        1,
    );
    unpaired.reminder_time = None;
    unpaired.reminder_date = Some(date("2026-07-27"));
    assert!(unpaired.validate().is_err());
    assert!(WireTaskPayload::from_task(&unpaired).is_err());
}

#[test]
fn repository_rejects_deleted_and_mutated_settled_tasks_transactionally() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("tasks.sqlite3");
    let mut repository = TaskRepository::open(&database).expect("应打开数据库");
    let deleted = task(
        "00000000-0000-4000-8000-000000000077",
        "2026-07-24",
        false,
        1,
    );
    repository.save(&deleted).unwrap();
    assert!(repository.delete(&deleted.id, 2).unwrap());
    assert!(repository.save(&deleted).is_err());

    let settled_id = repository
        .create(
            "只结算一次",
            TimeType::Day,
            date("2026-07-24"),
            QuestLine::main(),
            false,
            None,
            None,
            None,
            3,
        )
        .unwrap();
    assert!(repository.complete(&settled_id, 4).unwrap());
    let settled = repository.find(&settled_id).unwrap().unwrap();
    repository.save(&settled).expect("相同历史应幂等保存");
    let mut mutated = settled.clone();
    mutated.title = "不能修改历史".to_owned();
    assert!(repository.save(&mutated).is_err());

    let valid = task(
        "00000000-0000-4000-8000-000000000078",
        "2026-07-24",
        false,
        5,
    );
    assert!(repository.save_many(&[valid.clone(), deleted]).is_err());
    assert!(repository.find(&valid.id).unwrap().is_none());
}

#[test]
fn repository_persists_explicit_reminder_date_and_legacy_updates() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("reminder-date.sqlite3");
    let id = {
        let mut repository = TaskRepository::open(&database).expect("应打开数据库");
        let id = repository
            .create(
                "闲时提醒",
                TimeType::Someday,
                date("2026-07-28"),
                QuestLine::main(),
                false,
                Some(ReminderTime::new(9, 0).unwrap()),
                Some(date("2026-08-01")),
                None,
                1,
            )
            .expect("应创建闲时提醒");
        let stored = repository.find(&id).unwrap().unwrap();
        assert_eq!(stored.reminder_date, Some(date("2026-08-01")));
        assert!(
            repository
                .update(
                    &id,
                    "闲时提醒改名",
                    TimeType::Someday,
                    date("2026-07-29"),
                    QuestLine::main(),
                    false,
                    Some(ReminderTime::new(9, 0).unwrap()),
                    Some(date("2026-08-02")),
                    None,
                    2,
                )
                .expect("应更新提醒日期")
        );
        id
    };

    let mut repository = TaskRepository::open(&database).expect("应重新打开数据库");
    let stored = repository.find(&id).unwrap().unwrap();
    assert_eq!(stored.title, "闲时提醒改名");
    assert_eq!(stored.reminder_date, Some(date("2026-08-02")));
    assert_eq!(stored.effective_reminder_date(), Some(date("2026-08-02")));

    let day_id = repository
        .create(
            "旧式日任务提醒",
            TimeType::Day,
            date("2026-07-28"),
            QuestLine::main(),
            false,
            Some(ReminderTime::new(9, 30).unwrap()),
            None,
            None,
            3,
        )
        .expect("旧式正文应可创建");
    let day = repository.find(&day_id).unwrap().unwrap();
    assert_eq!(day.reminder_date, None);
    assert_eq!(day.effective_reminder_date(), Some(date("2026-07-28")));
}

#[test]
fn repository_clears_selected_and_all_history_idempotently() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("clear-history.sqlite3");
    let mut repository = TaskRepository::open(&database).expect("应打开数据库");
    let completed_id = repository
        .create(
            "已完成",
            TimeType::Day,
            date("2026-07-24"),
            QuestLine::main(),
            false,
            None,
            None,
            None,
            1,
        )
        .unwrap();
    let passed_id = repository
        .create(
            "已 Pass",
            TimeType::Day,
            date("2026-07-24"),
            QuestLine::side(),
            false,
            None,
            None,
            None,
            2,
        )
        .unwrap();
    let pending_id = repository
        .create(
            "保留待办",
            TimeType::Day,
            date("2026-07-24"),
            QuestLine::extra(),
            false,
            None,
            None,
            None,
            3,
        )
        .unwrap();
    assert!(repository.complete(&completed_id, 4).unwrap());
    assert!(repository.pass(&passed_id, 5).unwrap());

    let selected = HashSet::from([completed_id.clone(), pending_id.clone()]);
    assert_eq!(repository.clear_history(Some(&selected), 6).unwrap(), 1);
    assert_eq!(repository.clear_history(Some(&selected), 7).unwrap(), 0);
    assert!(repository.find(&pending_id).unwrap().is_some());
    assert!(repository.find(&passed_id).unwrap().is_some());

    assert_eq!(repository.clear_history(None, 8).unwrap(), 1);
    assert_eq!(repository.clear_history(None, 9).unwrap(), 0);
    assert_eq!(repository.fetch_all().unwrap().len(), 1);
    assert_eq!(
        repository.deleted_task_ids().unwrap(),
        HashSet::from([completed_id, passed_id])
    );
}

#[test]
fn repository_reopens_only_current_completed_tasks_and_resettles_idempotently() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("tasks.sqlite3");
    let mut repository = TaskRepository::open(&database).expect("应打开数据库");
    let id = repository
        .create(
            "误点完成的每日复盘",
            TimeType::Day,
            date("2026-07-24"),
            QuestLine::main(),
            true,
            None,
            None,
            None,
            1,
        )
        .unwrap();

    assert!(repository.complete(&id, 2).unwrap());
    assert!(
        repository
            .reopen_completed(&id, date("2026-07-24"), 3)
            .unwrap()
    );
    assert!(
        !repository
            .reopen_completed(&id, date("2026-07-24"), 4)
            .unwrap()
    );
    let reopened = repository.find(&id).unwrap().unwrap();
    assert_eq!(reopened.state, TaskState::Pending);
    assert_eq!(reopened.updated_at, 3);
    assert_eq!(reopened.settled_at, None);

    let first = repository
        .settle_expired(date("2026-07-25"), 5)
        .expect("跨日后应重新结算");
    assert_eq!(first.changed_task_ids.len(), 1);
    assert_eq!(first.generated_task_ids.len(), 1);
    assert_eq!(repository.fetch_all().unwrap().len(), 2);
    let second = repository
        .settle_expired(date("2026-07-25"), 6)
        .expect("重复结算应幂等");
    assert!(second.changed_task_ids.is_empty());
    assert!(second.generated_task_ids.is_empty());

    assert!(
        !repository
            .reopen_completed(&id, date("2026-07-25"), 7)
            .unwrap()
    );
    let next_id = first.generated_task_ids.iter().next().unwrap();
    assert!(repository.pass(next_id, 8).unwrap());
    assert!(
        !repository
            .reopen_completed(next_id, date("2026-07-25"), 9)
            .unwrap()
    );
}

#[test]
fn someday_task_cannot_repeat_and_reminder_requires_explicit_date() {
    let missing_date = TodoTask::create(
        "闲时阅读",
        TimeType::Someday,
        date("2026-07-24"),
        QuestLine::extra(),
        true,
        0,
        1,
        Some(ReminderTime::new(8, 0).unwrap()),
        None,
        None,
        Some("00000000-0000-4000-8000-000000000090".to_owned()),
    );
    assert!(missing_date.is_err());

    let mut value = TodoTask::create(
        "闲时阅读",
        TimeType::Someday,
        date("2026-07-24"),
        QuestLine::extra(),
        true,
        0,
        1,
        Some(ReminderTime::new(8, 0).unwrap()),
        Some(date("2026-08-01")),
        None,
        Some("00000000-0000-4000-8000-000000000090".to_owned()),
    )
    .unwrap();
    assert_eq!(value.recurrence, Recurrence::Once);
    assert_eq!(value.reminder_date, Some(date("2026-08-01")));
    assert_eq!(value.effective_reminder_date(), Some(date("2026-08-01")));
    let plans = notification_plans(&[value.clone()]);
    assert_eq!(plans.len(), 1);
    assert_eq!(plans[0].fire_date, "2026-08-01");

    value.recurrence = Recurrence::Repeat;
    assert!(value.validate().is_err());
}

#[test]
fn 自定义任务分类标识按协议规则校验() {
    for valid in [
        "main",
        "side",
        "extra",
        "work",
        "deep-work",
        "v2_side",
        "a1",
    ] {
        let line = QuestLine::new(valid).expect(valid);
        assert_eq!(line.id(), valid);
    }
    for invalid in [
        "",
        "Main",
        "工作",
        "-lead",
        "_lead",
        "has space",
        &"x".repeat(33),
    ] {
        assert!(QuestLine::new(invalid).is_err(), "{invalid} 不应通过校验");
    }
    assert!(QuestLine::main().is_builtin());
    assert!(!QuestLine::new("work").unwrap().is_builtin());
}

#[test]
fn 统计会覆盖任务里出现的自定义分类() {
    let reference = NaiveDate::from_ymd_opt(2026, 7, 15).unwrap();
    let custom = QuestLine::new("work").unwrap();
    let mut custom_task = task("task-custom", "2026-07-15", false, 1_000);
    custom_task.quest_line = custom.clone();
    let snapshot = calculate_statistics(&[custom_task], reference, 10);
    let counts = snapshot
        .by_quest_line
        .get(&custom)
        .expect("自定义分类应出现在统计里");
    assert_eq!(counts.pending, 1);
    // 内置三类即使没有任务也保留，列表不会忽长忽短。
    assert_eq!(snapshot.by_quest_line.len(), 4);
}

#[test]
fn 显示配置携带分类定义且按优先级排序() {
    let reference = NaiveDate::from_ymd_opt(2026, 7, 15).unwrap();
    let payload = WireDisplayConfigurationPayload::new("今日任务", "", reference, reference)
        .unwrap()
        .with_quest_lines(vec![
            WireQuestLine::new("work", "工作", 1).unwrap(),
            WireQuestLine::new("main", "主线", 0).unwrap(),
        ])
        .unwrap();
    let sorted_lines = payload.sorted_quest_lines();
    let sorted: Vec<&str> = sorted_lines.iter().map(|line| line.id.as_str()).collect();
    assert_eq!(sorted, ["main", "work"]);

    let json = serde_json::to_string(&payload).unwrap();
    let decoded: WireDisplayConfigurationPayload = serde_json::from_str(&json).unwrap();
    assert_eq!(decoded, payload);

    // 缺省时回退内置三类，保证老数据可读。
    let legacy =
        WireDisplayConfigurationPayload::new("今日任务", "", reference, reference).unwrap();
    assert!(legacy.quest_lines.is_empty());
    assert_eq!(legacy.sorted_quest_lines().len(), 3);
}

#[test]
fn 显示配置拒绝重复或超限的分类定义() {
    let reference = NaiveDate::from_ymd_opt(2026, 7, 15).unwrap();
    let base = WireDisplayConfigurationPayload::new("今日任务", "", reference, reference).unwrap();
    assert!(
        base.clone()
            .with_quest_lines(vec![
                WireQuestLine::new("a", "A", 0).unwrap(),
                WireQuestLine::new("a", "B", 1).unwrap(),
            ])
            .is_err()
    );
    assert!(
        base.clone()
            .with_quest_lines(vec![
                WireQuestLine::new("a", "A", 0).unwrap(),
                WireQuestLine::new("b", "B", 0).unwrap(),
            ])
            .is_err()
    );
    assert!(WireQuestLine::new("a", "", 0).is_err());
    assert!(WireQuestLine::new("a", "一二三四五六七八九十一二三", 0).is_err());
}

#[test]
fn settlement_v2_seven_day_repeat_only_generates_current_occurrence() {
    let mut original = task(
        "00000000-0000-4000-8000-000000000201",
        "2026-07-01",
        true,
        1,
    );
    original.schedule_version = Some(2);
    original.repeat_every_days = 7;
    original.alarm_enabled = true;

    let first = settle(&[original], date("2026-07-20"), 2, &HashSet::new());
    assert_eq!(first.generated_task_ids.len(), 1);
    let generated = first
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("应生成当前周期");
    assert_eq!(generated.period_start, Some(date("2026-07-15")));
    assert_eq!(generated.schedule_version, Some(2));
    assert_eq!(generated.repeat_every_days, 7);
    assert!(generated.alarm_enabled);
    assert!(first.tasks.iter().all(|task| {
        task.period_start != Some(date("2026-07-08"))
            && task.period_start != Some(date("2026-07-22"))
    }));

    let second = settle(&first.tasks, date("2026-07-20"), 3, &HashSet::new());
    assert_eq!(second.tasks, first.tasks);
    assert!(second.changed_task_ids.is_empty());
    assert!(second.generated_task_ids.is_empty());
}

#[test]
fn settlement_v2_completed_occurrence_keeps_series_phase() {
    let mut original = task(
        "00000000-0000-4000-8000-000000000204",
        "2026-07-01",
        true,
        1,
    );
    original.schedule_version = Some(2);
    original.repeat_every_days = 7;
    original.state = TaskState::Completed;
    let offset = FixedOffset::east_opt(8 * 60 * 60).expect("UTC+8 必须有效");
    let settled_at = offset
        .from_local_datetime(
            &date("2026-07-03")
                .and_hms_opt(12, 0, 0)
                .expect("测试时间应有效"),
        )
        .single()
        .expect("测试时间应可转换")
        .timestamp_millis();
    original.settled_at = Some(settled_at);
    original.updated_at = settled_at;

    // 完成日 7/3 尚未到下一期 7/8，参考日 7/5 不应预生成未来任务。
    let early = settle(
        std::slice::from_ref(&original),
        date("2026-07-05"),
        settled_at + 1,
        &HashSet::new(),
    );
    assert!(early.generated_task_ids.is_empty());
    assert_eq!(early.tasks, vec![original.clone()]);

    // 完成日 7/3 不在 7/1 起每 7 天的相位上，下一期仍应是 7/8。
    let first = settle(
        std::slice::from_ref(&original),
        date("2026-07-10"),
        settled_at + 2,
        &HashSet::new(),
    );
    let generated = first
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("应生成下一期");
    assert_eq!(generated.period_start, Some(date("2026-07-08")));
    assert_eq!(generated.repeat_every_days, 7);
    assert!(first.tasks.iter().all(|task| {
        task.period_start != Some(date("2026-07-10"))
            && task.period_start != Some(date("2026-07-15"))
    }));

    let second = settle(
        &first.tasks,
        date("2026-07-10"),
        settled_at + 3,
        &HashSet::new(),
    );
    assert_eq!(second.tasks, first.tasks);
    assert!(second.generated_task_ids.is_empty());

    // 下一周期继续沿 7/1 的相位推进到 7/15。
    let third = settle(
        &first.tasks,
        date("2026-07-15"),
        settled_at + 4,
        &HashSet::new(),
    );
    let current = third
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("应生成当前期");
    assert_eq!(current.period_start, Some(date("2026-07-15")));
    assert!(third.tasks.iter().all(|task| {
        task.period_start != Some(date("2026-07-22"))
            && task.period_start != Some(date("2026-07-08"))
            || task.state != TaskState::Pending
    }));
}

#[test]
fn settlement_v2_deadline_is_inclusive_and_stops_the_series() {
    let mut original = task(
        "00000000-0000-4000-8000-000000000202",
        "2026-07-01",
        true,
        1,
    );
    original.schedule_version = Some(2);
    original.repeat_every_days = 7;
    original.deadline_date = Some(date("2026-07-18"));
    original.state = TaskState::Completed;
    original.settled_at = Some(1_783_324_800_000);
    original.updated_at = 1_783_324_800_000;

    let first = settle(
        &[original],
        date("2026-07-18"),
        1_784_332_800_000,
        &HashSet::new(),
    );
    let generated = first
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("截止日当天仍应生成周期");
    assert_eq!(generated.period_start, Some(date("2026-07-15")));
    assert_eq!(generated.deadline_date, Some(date("2026-07-18")));
    assert!(woo_todo_core::is_active_on(generated, date("2026-07-15")));
    assert!(woo_todo_core::is_active_on(generated, date("2026-07-18")));

    let second = settle(
        &first.tasks,
        date("2026-07-22"),
        1_784_678_400_000,
        &HashSet::new(),
    );
    assert!(second.generated_task_ids.is_empty());
    assert!(second.tasks.iter().all(|task| {
        task.period_start != Some(date("2026-07-22"))
            && task.period_start != Some(date("2026-07-29"))
    }));
}

#[test]
fn settlement_marks_only_existing_old_occurrences_as_pass() {
    let mut latest = task(
        "00000000-0000-4000-8000-000000000203",
        "2026-07-20",
        true,
        1,
    );
    latest.repeat_every_days = 7;
    latest.schedule_version = Some(2);
    let mut older = latest.clone();
    older.id = "00000000-0000-4000-8000-000000000204".to_owned();
    let older_id = older.id.clone();
    older.series_id = latest.series_id.clone();
    older.period_start = Some(date("2026-07-13"));
    older.updated_at = 0;

    let result = settle(&[older, latest], date("2026-07-20"), 2, &HashSet::new());
    assert_eq!(result.changed_task_ids.len(), 1);
    assert!(result.changed_task_ids.contains(&older_id));
    assert!(
        result
            .tasks
            .iter()
            .all(|task| task.id != older_id || task.state == TaskState::Pass)
    );
    assert!(result.generated_task_ids.is_empty());
}

#[test]
fn settlement_does_not_cross_deleted_intermediate_occurrence() {
    let original = task(
        "00000000-0000-4000-8000-000000000205",
        "2026-07-01",
        true,
        1,
    );
    let deleted = occurrence_id(&original.series_id, TimeType::Day, date("2026-07-20"));
    let reserved = HashSet::from([deleted]);
    let result = settle(&[original], date("2026-07-22"), 2, &reserved);
    assert!(result.generated_task_ids.is_empty());
    assert!(result.tasks.iter().all(|task| {
        task.period_start != Some(date("2026-07-21"))
            && task.period_start != Some(date("2026-07-22"))
    }));
}

#[test]
fn settlement_deleted_recurring_occurrence_blocks_series_across_multiple_periods() {
    let mut original = task(
        "00000000-0000-4000-8000-000000000306",
        "2026-07-01",
        true,
        1,
    );
    original.schedule_version = Some(2);
    original.repeat_every_days = 7;
    // 用户取消了 7/15 这一期；之后跨过多个周期结算，不得补造它或跨过它复活序列。
    let deleted = occurrence_id(&original.series_id, TimeType::Day, date("2026-07-15"));
    let reserved = HashSet::from([deleted.clone()]);
    let first = settle(
        std::slice::from_ref(&original),
        date("2026-09-30"),
        2,
        &reserved,
    );
    assert!(first.generated_task_ids.is_empty());
    assert_eq!(first.tasks.len(), 1);
    // 旧实例可按窗口结束日自动 pass，但删除屏障阻止它跨过 7/15 继续复活。
    assert_eq!(first.tasks[0].state, TaskState::Pass);
    assert!(first.tasks.iter().all(|task| task.id != deleted));

    let again = settle(&first.tasks, date("2026-09-30"), 3, &reserved);
    assert_eq!(again.tasks, first.tasks);
    assert!(again.changed_task_ids.is_empty());
    assert!(again.generated_task_ids.is_empty());
}

#[test]
fn repository_round_trips_schedule_fields_and_preserves_them_on_legacy_update() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("schedule.sqlite3");
    let mut repository = TaskRepository::open(&database).expect("应打开数据库");
    let id = repository
        .create_with_schedule(
            "每周复盘",
            TimeType::Day,
            date("2026-07-01"),
            QuestLine::main(),
            true,
            Some(ReminderTime::new(9, 30).unwrap()),
            None,
            Some(date("2026-08-01")),
            1,
            Some(2),
            7,
            true,
        )
        .expect("应创建 v2 任务");
    let stored = repository.find(&id).unwrap().unwrap();
    assert_eq!(stored.schedule_version, Some(2));
    assert_eq!(stored.repeat_every_days, 7);
    assert!(stored.alarm_enabled);
    assert_eq!(stored.deadline_date, Some(date("2026-08-01")));

    repository
        .update(
            &id,
            "每周复盘（旧客户端）",
            TimeType::Day,
            date("2026-07-01"),
            QuestLine::main(),
            true,
            Some(ReminderTime::new(9, 30).unwrap()),
            None,
            Some(date("2026-08-01")),
            2,
        )
        .expect("旧更新应保留排期字段");
    let after_update = repository.find(&id).unwrap().unwrap();
    assert_eq!(after_update.schedule_version, Some(2));
    assert_eq!(after_update.repeat_every_days, 7);
    assert!(after_update.alarm_enabled);

    drop(repository);

    let reopened = TaskRepository::open(&database).unwrap();
    let restored = reopened.find(&id).unwrap().unwrap();
    assert_eq!(restored.schedule_version, Some(2));
    assert_eq!(restored.repeat_every_days, 7);
    assert!(restored.alarm_enabled);

    let mut repository = reopened;
    repository
        .update_with_schedule(
            &id,
            "改成闲时任务",
            TimeType::Someday,
            date("2026-07-01"),
            QuestLine::main(),
            false,
            None,
            None,
            None,
            3,
            Some(2),
            7,
            false,
        )
        .expect("v2 任务应能改成闲时任务");
    let someday = repository.find(&id).unwrap().unwrap();
    assert_eq!(someday.time_type, TimeType::Someday);
    assert_eq!(someday.schedule_version, None);
    assert_eq!(someday.repeat_every_days, 1);
    assert!(!someday.alarm_enabled);
}

#[test]
fn migration_adds_schedule_columns_with_legacy_defaults() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("legacy-v4.sqlite3");
    let connection = Connection::open(&database).expect("应创建旧数据库");
    connection
        .execute_batch(
            r#"
            CREATE TABLE tasks(
              id TEXT NOT NULL PRIMARY KEY, series_id TEXT NOT NULL, title TEXT NOT NULL,
              time_type TEXT NOT NULL, period_start TEXT, quest_line TEXT NOT NULL,
              status TEXT NOT NULL, recurrence TEXT NOT NULL, sort_order INTEGER NOT NULL,
              created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, settled_at INTEGER,
              reminder_time TEXT, reminder_date TEXT, deadline_date TEXT
            );
            CREATE TABLE deleted_tasks(
              id TEXT NOT NULL PRIMARY KEY, deleted_at INTEGER NOT NULL
            );
            INSERT INTO tasks VALUES(
              '00000000-0000-4000-8000-000000000206',
              '00000000-0000-4000-8000-000000000206',
              '旧版每日任务', 'day', '2026-07-28', 'main', 'pending', 'repeat',
              0, 1, 1, NULL, NULL, NULL, NULL
            );
            PRAGMA user_version = 4;
            "#,
        )
        .expect("应写入旧数据库");
    drop(connection);

    let repository = TaskRepository::open(&database).expect("应迁移旧数据库");
    let restored = repository
        .find("00000000-0000-4000-8000-000000000206")
        .unwrap()
        .expect("旧任务应保留");
    assert_eq!(restored.schedule_version, None);
    assert_eq!(restored.repeat_every_days, 1);
    assert!(!restored.alarm_enabled);
}

#[test]
fn wire_rejects_invalid_schedule_fields() {
    let base = task(
        "00000000-0000-4000-8000-000000000207",
        "2026-07-28",
        true,
        1,
    );
    let mut payload = WireTaskPayload::from_task(&base).unwrap();
    payload.schedule_version = Some(1);
    assert!(payload.validate().is_err());

    let mut payload = WireTaskPayload::from_task(&base).unwrap();
    payload.schedule_version = Some(2);
    payload.period_start = None;
    assert!(payload.validate().is_err());

    // v2 只能用于 day；旧 week/month/someday 不得被升级到 v2。
    let mut payload = WireTaskPayload::from_task(&base).unwrap();
    payload.schedule_version = Some(2);
    payload.time_type = TimeType::Week;
    payload.period_start = Some(date("2026-07-28"));
    assert!(payload.validate().is_err());

    let mut payload = WireTaskPayload::from_task(&base).unwrap();
    payload.repeat_every_days = 3;
    assert!(payload.validate().is_err());

    let mut payload = WireTaskPayload::from_task(&base).unwrap();
    payload.recurrence = Recurrence::Once;
    payload.repeat_every_days = 7;
    assert!(payload.validate().is_err());

    let mut payload = WireTaskPayload::from_task(&base).unwrap();
    payload.alarm_enabled = true;
    payload.reminder_time = None;
    payload.reminder_date = None;
    assert!(payload.validate().is_err());
}

#[test]
fn settlement_v3_generates_only_on_occurrence_day_and_is_idempotent() {
    let mut original = v3_task("00000000-0000-4000-8000-000000000301", "2026-07-24", "D:3");
    // 显式提前一天提醒，验证偏移会随发生日平移。
    original.reminder_date = Some(date("2026-07-23"));

    let first = settle(&[original.clone()], date("2026-07-27"), 2, &HashSet::new());
    assert_eq!(first.generated_task_ids.len(), 1);
    let generated = first
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("发生日当天应生成当前一期");
    assert_eq!(generated.period_start, Some(date("2026-07-27")));
    assert_eq!(generated.schedule_version, Some(3));
    assert_eq!(generated.repeat_every_days, 1);
    assert_eq!(generated.repeat_rule.as_deref(), Some("D:3"));
    assert_eq!(generated.reminder_mode, Some(ReminderMode::Both));
    // 提醒相对发生日的偏移必须随系列相位平移，而不是跳到“今天”。
    assert_eq!(generated.reminder_date, Some(date("2026-07-26")));

    // 非发生日不补造上一期，也不预生成下一期；上一期会按单日窗口结束。
    let off_day = settle(&first.tasks, date("2026-07-28"), 3, &HashSet::new());
    assert!(off_day.generated_task_ids.is_empty());
    assert_eq!(off_day.changed_task_ids.len(), 1);
    assert!(
        off_day
            .tasks
            .iter()
            .all(|task| task.period_start != Some(date("2026-07-27"))
                || task.state == TaskState::Pass)
    );

    let second = settle(&off_day.tasks, date("2026-07-30"), 4, &HashSet::new());
    let next = second
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("下一发生日应继续生成");
    assert_eq!(next.period_start, Some(date("2026-07-30")));
    assert_eq!(next.repeat_rule.as_deref(), Some("D:3"));
    assert_eq!(next.reminder_date, Some(date("2026-07-29")));

    // 同一发生日重跑不得重复生成或改动任务。
    let again = settle(&second.tasks, date("2026-07-30"), 5, &HashSet::new());
    assert_eq!(again.tasks, second.tasks);
    assert!(again.changed_task_ids.is_empty());
    assert!(again.generated_task_ids.is_empty());
}

#[test]
fn settlement_v3_month_end_and_leap_day_keep_the_original_phase() {
    let monthly = v3_task(
        "00000000-0000-4000-8000-000000000302",
        "2025-01-31",
        "M:1:31",
    );
    let february = settle(&[monthly], date("2025-02-28"), 2, &HashSet::new());
    let clamped = february
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("月末应夹紧到 2 月最后一天");
    assert_eq!(clamped.period_start, Some(date("2025-02-28")));

    // 夹紧后的实例不能把相位改成 28 日，下一期仍回到 31 日。
    let march = settle(&february.tasks, date("2025-03-31"), 3, &HashSet::new());
    let restored = march
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("三月应回到原始 31 日");
    assert_eq!(restored.period_start, Some(date("2025-03-31")));

    let yearly = v3_task(
        "00000000-0000-4000-8000-000000000303",
        "2024-02-29",
        "Y:1:02-29",
    );
    let common_year = settle(&[yearly], date("2025-02-28"), 4, &HashSet::new());
    let fallback = common_year
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("平年应夹紧到 2 月 28 日");
    assert_eq!(fallback.period_start, Some(date("2025-02-28")));

    // 平年的 2 月 28 日之外都不生成；闰年仍回到 2 月 29 日。
    let off_day = settle(&common_year.tasks, date("2025-03-01"), 5, &HashSet::new());
    assert!(off_day.generated_task_ids.is_empty());
    let leap = settle(&off_day.tasks, date("2028-02-29"), 6, &HashSet::new());
    let restored_leap = leap
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("闰年应回到 2 月 29 日");
    assert_eq!(restored_leap.period_start, Some(date("2028-02-29")));
}

#[test]
fn repository_v3_update_is_explicitly_rejected_without_mutation_and_backup_round_trips() {
    let directory = tempdir().expect("应创建临时目录");
    let database = directory.path().join("v3.sqlite3");
    let mut repository = TaskRepository::open(&database).expect("应打开数据库");
    let id = repository
        .create_with_pattern(
            "工作日复盘",
            TimeType::Day,
            date("2026-07-24"),
            QuestLine::main(),
            true,
            Some(ReminderTime::new(9, 30).unwrap()),
            Some(date("2026-07-23")),
            None,
            1,
            Some(3),
            1,
            false,
            Some("CN_WORKDAY"),
            Some(ReminderMode::Sound),
        )
        .expect("应创建 v3 任务");
    let stored = repository.find(&id).unwrap().unwrap();
    assert_eq!(stored.schedule_version, Some(3));
    assert_eq!(stored.repeat_rule.as_deref(), Some("CN_WORKDAY"));
    assert_eq!(stored.reminder_mode, Some(ReminderMode::Sound));

    // 旧/Windows 编辑入口只带 v2 字段；必须显式失败，不能清空规则降级。
    let error = repository
        .update_with_schedule(
            &id,
            "工作日复盘（被改坏）",
            TimeType::Day,
            date("2026-07-24"),
            QuestLine::main(),
            true,
            Some(ReminderTime::new(9, 30).unwrap()),
            Some(date("2026-07-23")),
            None,
            2,
            Some(3),
            1,
            false,
        )
        .expect_err("v3 编辑必须被显式拒绝");
    assert!(error.to_string().contains("v3"));
    let after_rejected = repository.find(&id).unwrap().unwrap();
    assert_eq!(after_rejected, stored);

    let legacy_error = repository
        .update(
            &id,
            "旧入口",
            TimeType::Day,
            date("2026-07-24"),
            QuestLine::main(),
            true,
            Some(ReminderTime::new(9, 30).unwrap()),
            Some(date("2026-07-23")),
            None,
            3,
        )
        .expect_err("旧更新入口同样不能静默降级 v3");
    assert!(legacy_error.to_string().contains("v3"));

    let snapshot = repository.make_backup_snapshot(100, None).unwrap();
    assert_eq!(snapshot.tasks.len(), 1);
    assert_eq!(snapshot.tasks[0].repeat_rule.as_deref(), Some("CN_WORKDAY"));
    assert_eq!(snapshot.tasks[0].reminder_mode, Some(ReminderMode::Sound));

    let target_directory = tempdir().expect("应创建恢复临时目录");
    let target = target_directory.path().join("restore.sqlite3");
    let mut restored_repository = TaskRepository::open(&target).unwrap();
    restored_repository
        .restore_backup_snapshot(&snapshot)
        .expect("合法 v3 备份应可恢复");
    let restored = restored_repository.find(&id).unwrap().unwrap();
    assert_eq!(restored.repeat_rule.as_deref(), Some("CN_WORKDAY"));
    assert_eq!(restored.reminder_mode, Some(ReminderMode::Sound));
    assert_eq!(restored.schedule_version, Some(3));

    // 完成/撤销只改变状态，必须保留 v3 规则与提醒方式。
    restored_repository.complete(&id, 200).unwrap();
    let completed = restored_repository.find(&id).unwrap().unwrap();
    assert_eq!(completed.state, TaskState::Completed);
    assert_eq!(completed.repeat_rule.as_deref(), Some("CN_WORKDAY"));
    assert_eq!(completed.reminder_mode, Some(ReminderMode::Sound));
    restored_repository
        .reopen_completed(&id, date("2026-07-24"), 201)
        .unwrap();
    let reopened = restored_repository.find(&id).unwrap().unwrap();
    assert_eq!(reopened.state, TaskState::Pending);
    assert_eq!(reopened.repeat_rule.as_deref(), Some("CN_WORKDAY"));
    assert_eq!(reopened.reminder_mode, Some(ReminderMode::Sound));

    // 损坏的 v3 备份必须在写入前拒绝，恢复目标保持为空。
    let invalid_directory = tempdir().expect("应创建失败恢复临时目录");
    let invalid_target = invalid_directory.path().join("invalid.sqlite3");
    let mut invalid_repository = TaskRepository::open(&invalid_target).unwrap();
    let mut invalid_snapshot = snapshot.clone();
    invalid_snapshot.tasks[0].repeat_rule = None;
    assert!(invalid_snapshot.validate().is_err());
    assert!(
        invalid_repository
            .restore_backup_snapshot(&invalid_snapshot)
            .is_err()
    );
    assert!(invalid_repository.find(&id).unwrap().is_none());
}

#[test]
fn wire_v3_round_trip_preserves_rule_mode_and_rejects_partial_fields() {
    let original = v3_task(
        "00000000-0000-4000-8000-000000000304",
        "2026-07-24",
        "W:2:13",
    );
    let payload = WireTaskPayload::from_task(&original).unwrap();
    let json = serde_json::to_vec(&payload).unwrap();
    let decoded: WireTaskPayload = serde_json::from_slice(&json).unwrap();
    let round_trip = decoded.into_task().unwrap();
    assert_eq!(round_trip.repeat_rule.as_deref(), Some("W:2:13"));
    assert_eq!(round_trip.reminder_mode, Some(ReminderMode::Both));
    assert_eq!(round_trip.schedule_version, Some(3));

    let mut missing_rule = WireTaskPayload::from_task(&original).unwrap();
    missing_rule.repeat_rule = None;
    assert!(missing_rule.validate().is_err());

    let mut once_with_rule = WireTaskPayload::from_task(&original).unwrap();
    once_with_rule.recurrence = Recurrence::Once;
    assert!(once_with_rule.validate().is_err());

    let mut mode_without_time = WireTaskPayload::from_task(&original).unwrap();
    mode_without_time.reminder_time = None;
    mode_without_time.reminder_date = None;
    assert!(mode_without_time.validate().is_err());
}

#[test]
fn notification_v3_default_reminder_mode_is_ordinary_and_requires_time() {
    let mut task = v3_task("00000000-0000-4000-8000-000000000307", "2026-07-24", "D:1");
    task.reminder_mode = None;
    task.reminder_date = Some(date("2026-07-23"));
    task.validate()
        .expect("缺省 reminderMode 且有 reminderTime 应合法");

    let plans = notification_plans(&[task.clone()]);
    assert_eq!(plans.len(), 1);
    assert_eq!(plans[0].fire_date, "2026-07-23");
    assert_eq!(plans[0].fire_time, "09:30");

    // 反例：没有 reminderTime 时，缺省 mode 也不会凭空产生通知。
    task.reminder_time = None;
    task.reminder_date = None;
    task.validate()
        .expect("缺省 reminderMode 且无提醒时间仍合法");
    assert!(notification_plans(&[task]).is_empty());
}

#[test]
fn settlement_v3_non_occurrence_anchor_seeds_phase_without_generating() {
    let mut original = v3_task(
        "00000000-0000-4000-8000-000000000305",
        "2026-07-24",
        "W:2:13",
    );
    original.reminder_date = Some(date("2026-07-23"));

    // 周五锚点不是 W:2:13 的发生日，不能当天生成，也不能提醒。
    let same_day = settle(&[original.clone()], date("2026-07-24"), 2, &HashSet::new());
    assert!(same_day.generated_task_ids.is_empty());
    assert!(notification_plans(&[original.clone()]).is_empty());

    // 下一个周一仍不在双周相位内；锚点按单日窗口结束后继续等待 8/3。
    let monday = settle(&same_day.tasks, date("2026-07-27"), 3, &HashSet::new());
    assert!(monday.generated_task_ids.is_empty());

    let first = settle(&monday.tasks, date("2026-08-03"), 4, &HashSet::new());
    let generated = first
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("双周相位的第一期应在 8/3 生成");
    assert_eq!(generated.period_start, Some(date("2026-08-03")));
    assert_eq!(generated.reminder_date, Some(date("2026-08-02")));
}

#[test]
fn settlement_v3_cn_workday_honors_makeup_and_holiday() {
    let original = v3_task(
        "00000000-0000-4000-8000-000000000306",
        "2026-02-27",
        "CN_WORKDAY",
    );
    // 2026-02-28 是周六调休上班日，必须照常生成。
    let makeup = settle(&[original], date("2026-02-28"), 2, &HashSet::new());
    let makeup_task = makeup
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("调休上班日应生成");
    assert_eq!(makeup_task.period_start, Some(date("2026-02-28")));

    // 2026-04-06 是周一假期，不能生成；次日 4/7 才恢复。
    let holiday = settle(&makeup.tasks, date("2026-04-06"), 3, &HashSet::new());
    assert!(holiday.generated_task_ids.is_empty());
    let resumed = settle(&holiday.tasks, date("2026-04-07"), 4, &HashSet::new());
    let resumed_task = resumed
        .tasks
        .iter()
        .find(|task| task.state == TaskState::Pending)
        .expect("假期后首个工作日应生成");
    assert_eq!(resumed_task.period_start, Some(date("2026-04-07")));
}

#[test]
fn notification_window_projects_v3_rule_days_only_with_fixed_offset() {
    let mut original = v3_task(
        "00000000-0000-4000-8000-000000000304",
        "2026-07-24",
        "W:2:13",
    );
    original.reminder_date = Some(date("2026-07-23"));

    let plans = notification_plans_for_window(&[original], date("2026-07-24"), 14, &HashSet::new());
    let fire_dates: Vec<&str> = plans.iter().map(|plan| plan.fire_date.as_str()).collect();
    // 锚点 7/24 是周五，不是发生日；首个双周相位是 8/3、8/5，提醒各提前一天。
    assert_eq!(fire_dates, vec!["2026-08-02", "2026-08-04"]);
}
