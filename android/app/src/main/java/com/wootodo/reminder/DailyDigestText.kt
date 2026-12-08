package com.wootodo.reminder

import com.wootodo.domain.Task
import com.wootodo.domain.TaskDateState
import com.wootodo.domain.TaskStatus
import java.time.LocalDate

data class DailyDigestSummary(
    val count: Int,
    val titles: List<String>,
)

object DailyDigestText {
    /** 只汇总目标日的待办；每日实例已由仓储预览，历史记录不作为占位。 */
    fun summary(tasks: List<Task>, targetDate: LocalDate): DailyDigestSummary {
        val selected = tasks
            .filter { task ->
                task.status == TaskStatus.PENDING &&
                    (
                        TaskDateState.isActiveOn(task, targetDate) ||
                            TaskDateState.isOverdue(task, targetDate)
                        )
            }
            .sortedWith(
                compareBy<Task> { it.startDate ?: LocalDate.MAX }
                    .thenBy { it.endDate ?: LocalDate.MAX }
                    .thenBy { it.createdAt }
                    .thenBy { it.id },
            )

        return DailyDigestSummary(
            count = selected.size,
            titles = selected.take(3).map(Task::title),
        )
    }
}
