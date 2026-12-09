package com.wootodo.domain

import java.time.LocalDate

/**
 * 重复序列的停用规则，结算器和提醒解析器共用。
 *
 * seriesId 在编辑「重复」或日期时保持不变，因此同一条 series 里可能同时出现
 * 历史 daily 实例和当前已改成 once/无日期的实例。只看 daily 会把这些已关闭的
 * 序列重新推进；这里统一按“最近被修改的成员”判断序列是否仍然开启：
 *
 * - 最新的非 daily 或无任务日期成员表示用户已关闭重复，即使它后来改了日期，
 *   也不能因为日期落回旧实例之间而复活。
 * - 历史 once 的更新时间早于当前 daily 时，不影响仍在进行的序列。
 * - 序列开启时，锚点仍取日期最新的 daily 实例，保证 1/7 天相位稳定。
 */
internal object RecurringSeriesRules {
    data class Member(
        val id: String,
        val startDate: LocalDate?,
        val recurrence: TaskRecurrence,
        val updatedAt: Long,
    )

    fun activeDailyAnchor(members: List<Member>): Member? {
        if (members.isEmpty()) return null
        val latestDaily = members
            .filter { it.recurrence == TaskRecurrence.DAILY && it.startDate != null }
            .maxWithOrNull(
                compareBy<Member> { it.startDate }
                    .thenBy { it.updatedAt }
                    .thenBy { it.id },
            ) ?: return null
        val latest = members.maxWithOrNull(
            compareBy<Member> { it.updatedAt }
                .thenBy { it.startDate }
                .thenBy { it.id },
        ) ?: return null
        if (latest.recurrence != TaskRecurrence.DAILY || latest.startDate == null) return null
        return latestDaily
    }
}
