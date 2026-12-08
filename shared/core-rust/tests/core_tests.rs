use std::collections::HashSet;

use chrono::NaiveDate;
use rusqlite::Connection;
use tempfile::tempdir;
use woo_todo_core::{
    QuestLine, Recurrence, ReminderTime, TaskRepository, TaskState, TimeType, TodoTask,
    WireDisplayConfigurationPayload, WireQuestLine, WireTaskPayload, calculate_statistics,
    notification_plans, occurrence_id, settle,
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
    assert_eq!(first.tasks.len(), 5);
    assert_eq!(first.changed_task_ids.len(), 4);
    assert_eq!(first.generated_task_ids.len(), 4);
    assert!(first.tasks.iter().any(|task| {
        task.period_start == Some(date("2026-07-24")) && task.state == TaskState::Pending
    }));
    assert!(
        first
            .tasks
            .iter()
            .filter(|task| task.period_start != Some(date("2026-07-20")))
            .all(|task| task.deadline_date.is_none())
    );

    let second = settle(&first.tasks, date("2026-07-24"), 3, &HashSet::new());
    assert_eq!(second.tasks, first.tasks);
    assert!(second.changed_task_ids.is_empty());
    assert!(second.generated_task_ids.is_empty());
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
    let result = settle(&[daily], date("2026-07-22"), 2, &HashSet::new());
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
    let february = result
        .tasks
        .iter()
        .find(|task| task.period_start == Some(date("2026-02-01")))
        .expect("应生成二月任务");
    assert_eq!(february.reminder_date, Some(date("2026-01-30")));
    let march = result
        .tasks
        .iter()
        .find(|task| task.period_start == Some(date("2026-03-01")))
        .expect("应生成三月任务");
    assert_eq!(march.reminder_date, Some(date("2026-02-27")));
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
    assert_eq!(first.tasks.len(), 3);
    drop(repository);

    let mut reopened = TaskRepository::open(&database).expect("应重新打开数据库");
    assert_eq!(reopened.fetch_all().unwrap().len(), 3);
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
    assert_eq!(version, 4);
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
    assert_eq!(version, 4);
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
