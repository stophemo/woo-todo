package com.wootodo.data

/** 编辑页依赖的最小应用能力；测试应用无需启动产品同步和提醒后台任务。 */
interface TaskRepositoryProvider {
    val taskRepository: TaskRepository

    fun notifyLocalMutation()
}
