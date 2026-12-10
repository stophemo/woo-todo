use std::collections::{BTreeMap, HashMap, HashSet};

use chrono::{Duration, NaiveDate};
use serde::{Deserialize, Serialize};

use crate::model::{Recurrence, TaskState, TimeType, TodoTask};
use crate::period::{
    next_occurrence_after, next_occurrence_start, occurrence_id, occurrence_reminder_date,
};
use crate::schedule_pattern::RepeatPattern;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NotificationPlan {
    pub id: String,
    pub task_id: String,
    pub fire_date: String,
    pub fire_time: String,
    pub title: String,
    pub body: String,
    pub deep_link: String,
}

pub fn notification_plans(tasks: &[TodoTask]) -> Vec<NotificationPlan> {
    // v3 的系列锚点可能落在规则之外（例如把首期放在周五，却使用
    // `W:2:13`）。这样的真实实例只是相位种子，不是发生日，不能提醒。
    let mut pattern_anchors: HashMap<(String, String), NaiveDate> = HashMap::new();
    for task in tasks {
        let (Some(start), Some(rule)) = (task.period_start, task.repeat_rule.as_deref()) else {
            continue;
        };
        if !task.is_schedule_v3() || task.recurrence != Recurrence::Repeat {
            continue;
        }
        pattern_anchors
            .entry((task.series_id.to_lowercase(), rule.to_owned()))
            .and_modify(|anchor| *anchor = (*anchor).min(start))
            .or_insert(start);
    }
    let mut plans: Vec<NotificationPlan> = tasks
        .iter()
        .filter(|task| is_v3_occurrence(task, &pattern_anchors))
        .filter_map(plan_for_task)
        .collect();
    sort_plans(&mut plans);
    plans
}

fn is_v3_occurrence(
    task: &TodoTask,
    pattern_anchors: &HashMap<(String, String), NaiveDate>,
) -> bool {
    if !task.is_schedule_v3() || task.recurrence != Recurrence::Repeat {
        return true;
    }
    let (Some(start), Some(rule)) = (task.period_start, task.repeat_rule.as_deref()) else {
        return false;
    };
    let Some(anchor) = pattern_anchors.get(&(task.series_id.to_lowercase(), rule.to_owned()))
    else {
        return false;
    };
    let Ok(pattern) = RepeatPattern::parse(rule) else {
        return false;
    };
    pattern.on_or_after(*anchor, start) == Some(start)
}

/// 为系统级一次性通知补齐窗口内的重复实例。
///
/// Windows 的 ScheduledToastNotification 只能按单次时间投递，因此这里把
/// 每天/每 7 天/旧周月周期投影成多条一次性计划。`reference_date` 固定为
/// 上海今天，保证同一批输入产生相同计划；删除过的实例作为屏障停止投影。
pub fn notification_plans_for_window(
    tasks: &[TodoTask],
    reference_date: NaiveDate,
    window_days: i64,
    reserved_task_ids: &HashSet<String>,
) -> Vec<NotificationPlan> {
    let mut plans = notification_plans(tasks);
    let actual_ids: HashSet<String> = tasks.iter().map(|task| task.id.clone()).collect();
    // 同一 series 同一天只保留一条通知；真实实例已经进入 plans 的优先。
    let series_by_task: BTreeMap<&str, &str> = tasks
        .iter()
        .map(|task| (task.id.as_str(), task.series_id.as_str()))
        .collect();
    let mut planned_series_fire_days: HashSet<(String, String)> = plans
        .iter()
        .filter_map(|plan| {
            series_by_task
                .get(plan.task_id.as_str())
                .map(|series| (series.to_lowercase(), plan.fire_date.clone()))
        })
        .collect();
    let actual_keys: HashSet<(String, TimeType, NaiveDate)> = tasks
        .iter()
        .filter_map(|task| {
            task.period_start
                .map(|start| (task.series_id.to_lowercase(), task.time_type, start))
        })
        .collect();
    let mut by_series: BTreeMap<String, Vec<&TodoTask>> = BTreeMap::new();
    for task in tasks {
        by_series
            .entry(task.series_id.to_lowercase())
            .or_default()
            .push(task);
    }
    let horizon = reference_date
        .checked_add_signed(Duration::days(window_days.max(0)))
        .unwrap_or(reference_date);

    for members in by_series.into_values() {
        if !members.iter().any(|task| task.period_start.is_some()) {
            continue;
        }
        let mut live: Vec<&TodoTask> = members
            .iter()
            .copied()
            .filter(|task| task.period_start.is_some() && !reserved_task_ids.contains(&task.id))
            .collect();
        if live.is_empty() {
            continue;
        }
        live.sort_by(|left, right| {
            left.period_start
                .cmp(&right.period_start)
                .then_with(|| left.updated_at.cmp(&right.updated_at))
                .then_with(|| left.id.cmp(&right.id))
        });
        let latest = *live.last().expect("已排除空组");
        let Some(latest_start) = latest.period_start else {
            continue;
        };
        // 与结算保持一致：最新一期改成 once、清空日期成 someday，或该实例
        // 被删除后不再投影未来周期。旧实例被自动 pass 后 updatedAt 会抬到
        // 窗口结束日，因此最新实例已 Pass 时改看是否仍有未 Pass 的终止实例。
        let terminal_once = if latest.recurrence == Recurrence::Once {
            Some(latest)
        } else {
            members
                .iter()
                .copied()
                .filter(|task| {
                    task.period_start.is_none()
                        || task.recurrence == Recurrence::Once
                        || reserved_task_ids.contains(&task.id)
                })
                .max_by(|left, right| {
                    left.updated_at
                        .cmp(&right.updated_at)
                        .then_with(|| left.period_start.cmp(&right.period_start))
                        .then_with(|| left.id.cmp(&right.id))
                })
                .filter(|task| {
                    if latest.state == TaskState::Pass {
                        task.state != TaskState::Pass
                    } else {
                        task.updated_at > latest.updated_at
                    }
                })
        };
        if terminal_once.is_some() || latest.recurrence != Recurrence::Repeat {
            continue;
        }
        let cutoff = latest.series_cutoff();
        if cutoff.is_some_and(|deadline| deadline < reference_date) {
            continue;
        }

        let anchor = reference_date.pred_opt().unwrap_or(reference_date);
        let mut cursor =
            next_occurrence_after(latest, latest_start, anchor).unwrap_or(latest_start);
        if cursor < latest_start {
            cursor = latest_start;
        }
        while cursor <= horizon {
            if cutoff.is_some_and(|deadline| deadline < cursor) {
                break;
            }
            let next_id = occurrence_id(&latest.series_id, latest.time_type, cursor);
            if reserved_task_ids.contains(&next_id) {
                break;
            }
            let key = (latest.series_id.to_lowercase(), latest.time_type, cursor);
            if cursor != latest_start
                && !actual_ids.contains(&next_id)
                && !actual_keys.contains(&key)
            {
                let mut occurrence = latest.clone();
                occurrence.id = next_id;
                occurrence.period_start = Some(cursor);
                occurrence.reminder_date = occurrence_reminder_date(latest, latest_start, cursor);
                if let Some(plan) = plan_for_task(&occurrence) {
                    let fire_key = (latest.series_id.to_lowercase(), plan.fire_date.clone());
                    if planned_series_fire_days.insert(fire_key) {
                        plans.push(plan);
                    }
                }
            }
            let Some(next) = next_occurrence_start(latest, cursor) else {
                break;
            };
            if next <= cursor {
                break;
            }
            cursor = next;
        }
    }

    sort_plans(&mut plans);
    plans.dedup_by(|left, right| left.id == right.id);
    plans
}

fn plan_for_task(task: &TodoTask) -> Option<NotificationPlan> {
    if task.state != TaskState::Pending {
        return None;
    }
    let date = task.effective_reminder_date()?;
    let time = task.reminder_time?;
    let fire_date = date.format("%Y-%m-%d").to_string();
    let fire_time = time.wire_value();
    Some(NotificationPlan {
        id: format!("task-reminder:{}:{fire_date}:{fire_time}", task.id),
        task_id: task.id.clone(),
        fire_date,
        fire_time,
        title: "待办提醒".to_owned(),
        body: task.title.clone(),
        deep_link: format!("wootodo://task-reminder/{}", task.id),
    })
}

fn sort_plans(plans: &mut [NotificationPlan]) {
    plans.sort_by(|left, right| {
        left.fire_date
            .cmp(&right.fire_date)
            .then_with(|| left.fire_time.cmp(&right.fire_time))
            .then_with(|| left.task_id.cmp(&right.task_id))
    });
}
