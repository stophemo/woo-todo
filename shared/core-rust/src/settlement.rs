use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

use chrono::{DateTime, FixedOffset, NaiveDate, Utc};
use serde::{Deserialize, Serialize};

use crate::model::{
    Recurrence, SCHEDULE_VERSION_V2, SCHEDULE_VERSION_V3, TaskState, TimeType, TodoTask, sort_tasks,
};
use crate::period::{
    next_occurrence_after, next_occurrence_start, occurrence_end, occurrence_id,
    occurrence_reminder_date,
};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SettlementResult {
    pub tasks: Vec<TodoTask>,
    pub changed_task_ids: BTreeSet<String>,
    pub generated_task_ids: BTreeSet<String>,
}

/// 只补齐每个重复系列当前应出现的一期，不批量伪造历史周期。
///
/// `reserved_task_ids` 是删除屏障：已删除的周期不会被重新生成，也不会跨过
/// 删除点继续向后推进。旧 daily 长区间和旧 weekly/monthly 仍按原周期兼容。
pub fn settle(
    source: &[TodoTask],
    reference_date: NaiveDate,
    now: i64,
    reserved_task_ids: &HashSet<String>,
) -> SettlementResult {
    let mut tasks: HashMap<String, TodoTask> = source
        .iter()
        .cloned()
        .map(|task| (task.id.clone(), task))
        .collect();
    let mut occurrence_keys: HashSet<(String, TimeType, NaiveDate)> = tasks
        .values()
        .filter_map(|task| {
            task.period_start
                .map(|start| (task.series_id.to_lowercase(), task.time_type, start))
        })
        .collect();
    let mut changed = BTreeSet::new();
    let mut generated = BTreeSet::new();
    let mut by_series: BTreeMap<String, Vec<TodoTask>> = BTreeMap::new();
    // 按 series 收全部实例，不能先过滤 repeat：用户可能把最新一期改成
    // once（甚至同时改日期或清空日期），只按 repeat 分组会让更早的实例
    // 复活整条序列。没有日期的 someday 也要参与终止判断。
    for task in tasks.values() {
        by_series
            .entry(task.series_id.to_lowercase())
            .or_default()
            .push(task.clone());
    }

    for members in by_series.into_values() {
        if !members.iter().any(|task| task.period_start.is_some()) {
            continue;
        }
        // 已删除的实例不参与“当前一期”推进；若整组有日期的实例都被
        // 删除则直接停止。
        let mut live: Vec<TodoTask> = members
            .iter()
            .filter(|task| task.period_start.is_some() && !reserved_task_ids.contains(&task.id))
            .cloned()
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
        let latest = live.last().expect("已排除空组").clone();
        let latest_id = latest.id.clone();
        let latest_start = latest.period_start.expect("分组要求有开始日");

        // 最新实例被改成 once、清空日期成 someday，或该实例被删除时，
        // 整条序列都应停止。这里按修改时间取终止动作，不能只看仍有日期
        // 的 live 实例：否则无日期的最新实例会被忽略并让旧实例复活。
        let terminal_once = if latest.recurrence == Recurrence::Once {
            Some(latest.clone())
        } else {
            members
                .iter()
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
                    // 自动 pass 会把旧实例的 updatedAt 抬到窗口结束日，若仍按
                    // 时间比较，重跑时会把已终止的序列重新打开。最新实例已
                    // Pass 时，只要还存在未 Pass 的 once/someday 终止实例，
                    // 就继续保持关闭。
                    if latest.state == TaskState::Pass {
                        task.state != TaskState::Pass
                    } else {
                        task.updated_at > latest.updated_at
                    }
                })
                .cloned()
        };
        if let Some(terminal) = terminal_once {
            for member in &live {
                if member.state == TaskState::Pending && member.id != terminal.id {
                    let end = occurrence_end(member)
                        .unwrap_or_else(|| member.period_start.unwrap_or(reference_date));
                    pass_task(&mut tasks, &member.id, end, &mut changed);
                }
            }
            continue;
        }

        // 旧任务若一直未结算，只把已有的过期实例标记为 Pass；不补造中间历史。
        // pass 时间统一取 occurrence 窗口最后一天的上海 00:00，updatedAt 不回退。
        for member in &live {
            if member.state != TaskState::Pending || member.id == latest_id {
                continue;
            }
            let member_start = member.period_start.unwrap_or(latest_start);
            let end = occurrence_end(member).unwrap_or(member_start);
            if member_start < latest_start || end < reference_date {
                pass_task(&mut tasks, &member.id, end, &mut changed);
            }
        }

        let Some(latest) = tasks.get(&latest_id).cloned() else {
            continue;
        };
        let latest_was_pending = latest.state == TaskState::Pending;
        let latest_expired_end = (latest.state == TaskState::Pending)
            .then(|| occurrence_end(&latest))
            .flatten()
            .filter(|end| *end < reference_date);
        if let Some(end) = latest_expired_end {
            pass_task(&mut tasks, &latest.id, end, &mut changed);
        }
        let latest = tasks.get(&latest_id).cloned().expect("最新任务仍存在");

        // 当前期望实例：刚把过期实例标为 Pass 时，从该实例之后继续向参考日推进，
        // 这样首次结算会补到当前一期，而不是从“今天之后”才开始。已完成/已放弃的
        // 历史实例则尊重其结算日，避免重复生成已经过去的周期。
        let mut anchor = if latest.state == TaskState::Pending {
            latest_start
        } else if latest_was_pending {
            next_occurrence_start(&latest, latest_start).unwrap_or(latest_start)
        } else if let Some(settled_day) = latest
            .settled_at
            .and_then(settled_day_shanghai)
            .filter(|day| *day >= latest_start)
            .or(Some(latest_start))
        {
            next_occurrence_after(&latest, latest_start, settled_day).unwrap_or(latest_start)
        } else {
            latest_start
        };
        if anchor < latest_start {
            anchor = latest_start;
        }

        let cutoff = latest.series_cutoff();
        if cutoff.is_some_and(|deadline| deadline < reference_date) {
            continue;
        }

        let mut current = anchor;
        if latest.is_schedule_v2() && latest.time_type == TimeType::Day {
            let interval = i64::from(latest.repeat_every_days.max(1));
            if current < latest_start {
                current = latest_start;
            }
            let days = reference_date.signed_duration_since(current).num_days();
            if days > 0 {
                current = current
                    .checked_add_signed(chrono::Duration::days((days / interval) * interval))
                    .unwrap_or(reference_date);
            }
        } else {
            while let Some(next) = next_occurrence_start(&latest, current) {
                if next > reference_date {
                    break;
                }
                current = next;
            }
        }
        // 结算日晚于当前实例窗口时，下一对齐日期可能尚未到来；不要预生成未来任务。
        if current > reference_date {
            continue;
        }
        // v3 单期只在发生日当天有效：结算日不是发生日时什么都不生成，
        // 更不能补造今天之前最近的一期。
        if latest.is_schedule_v3() && current != reference_date {
            continue;
        }

        if current < latest_start
            || cutoff.is_some_and(|deadline| current > deadline)
            || (current == latest_start && latest.state == TaskState::Pending)
        {
            continue;
        }

        // 删除过的周期是屏障：不从删除点之前跨过它继续生成。
        let mut cursor = next_occurrence_start(&latest, latest_start).unwrap_or(latest_start);
        let mut blocked = false;
        while cursor < current {
            let id = occurrence_id(&latest.series_id, latest.time_type, cursor);
            if reserved_task_ids.contains(&id) {
                blocked = true;
                break;
            }
            let Some(next) = next_occurrence_start(&latest, cursor) else {
                break;
            };
            cursor = next;
        }
        if blocked {
            continue;
        }

        let key = (latest.series_id.to_lowercase(), latest.time_type, current);
        if occurrence_keys.contains(&key) {
            continue;
        }
        let next_id = occurrence_id(&latest.series_id, latest.time_type, current);
        if tasks.contains_key(&next_id) || reserved_task_ids.contains(&next_id) {
            continue;
        }

        let reminder_date = occurrence_reminder_date(&latest, latest_start, current);
        let (schedule_version, repeat_every_days) = if latest.is_schedule_v3() {
            // v3 生成的新实例必须完整继承规则与提醒方式，不能降级成 v2。
            (Some(SCHEDULE_VERSION_V3), latest.repeat_every_days)
        } else if latest.time_type == TimeType::Day {
            (
                Some(SCHEDULE_VERSION_V2),
                if latest.is_schedule_v2() {
                    latest.repeat_every_days
                } else {
                    1
                },
            )
        } else {
            (latest.schedule_version, latest.repeat_every_days)
        };
        let next_task = TodoTask {
            id: next_id.clone(),
            period_start: Some(current),
            state: TaskState::Pending,
            schedule_version,
            repeat_every_days,
            created_at: now,
            updated_at: now,
            settled_at: None,
            reminder_date,
            deadline_date: cutoff,
            ..latest
        };
        occurrence_keys.insert(key);
        tasks.insert(next_id.clone(), next_task);
        generated.insert(next_id);
    }

    let mut values: Vec<TodoTask> = tasks.into_values().collect();
    sort_tasks(&mut values);
    SettlementResult {
        tasks: values,
        changed_task_ids: changed,
        generated_task_ids: generated,
    }
}

fn pass_task(
    tasks: &mut HashMap<String, TodoTask>,
    id: &str,
    expiration: NaiveDate,
    changed: &mut BTreeSet<String>,
) {
    let Some(stored) = tasks.get_mut(id) else {
        return;
    };
    if stored.state != TaskState::Pending {
        return;
    }
    let settled_at = shanghai_midnight_millis(expiration);
    stored.state = TaskState::Pass;
    stored.settled_at = Some(settled_at);
    stored.updated_at = stored.updated_at.max(settled_at);
    changed.insert(stored.id.clone());
}

fn shanghai_midnight_millis(date: NaiveDate) -> i64 {
    let offset = FixedOffset::east_opt(8 * 60 * 60).expect("UTC+8 必须有效");
    date.and_hms_opt(0, 0, 0)
        .expect("午夜时间必须有效")
        .and_local_timezone(offset)
        .single()
        .expect("上海时区午夜必须唯一")
        .timestamp_millis()
}

fn settled_day_shanghai(millis: i64) -> Option<NaiveDate> {
    let offset = FixedOffset::east_opt(8 * 60 * 60)?;
    DateTime::<Utc>::from_timestamp_millis(millis)
        .map(|value| value.with_timezone(&offset).date_naive())
}
