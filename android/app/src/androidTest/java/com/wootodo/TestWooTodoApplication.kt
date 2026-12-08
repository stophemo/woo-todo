package com.wootodo

import android.app.Application
import com.wootodo.data.SQLiteTaskStore
import com.wootodo.data.TaskDatabase
import com.wootodo.data.TaskRepository
import com.wootodo.data.TaskRepositoryProvider

/**
 * 只提供编辑页需要的最小依赖，不启动产品同步、提醒和 Widget；
 * 独立数据库避免与直接使用默认库的 SQLite 用例互相影响。
 */
class TestWooTodoApplication : Application(), TaskRepositoryProvider {
    private val database by lazy { TaskDatabase(this, UI_TEST_DATABASE_NAME) }

    override val taskRepository: TaskRepository by lazy {
        TaskRepository(SQLiteTaskStore(database))
    }

    override fun notifyLocalMutation() = Unit

    fun resetDatabase() {
        database.close()
        deleteDatabase(UI_TEST_DATABASE_NAME)
    }

    companion object {
        const val UI_TEST_DATABASE_NAME = "woo_todo_ui_test.db"
    }
}
