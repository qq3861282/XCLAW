package com.apk.claw.android.agent.runtime

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.apk.claw.android.ClawApplication
import com.google.gson.Gson
import com.apk.claw.android.agent.guard.UserGuidance
import java.io.File

/** Typed task state and immutable action receipts; no generated prose is used as a scheduler. */
class TaskRepository private constructor(context: Context) : SQLiteOpenHelper(context, "claw-runtime-v2.db", null, 4) {
    init {
        writableDatabase.update("tasks", ContentValues().apply {
            put("status", "interrupted"); put("reason", "process restarted; explicit new instruction required")
            put("updated_at", System.currentTimeMillis())
        }, "status='running'", null)
        val retired = File(context.filesDir, "openclaw-memory/retired-message-ids.json")
        if (retired.isFile) {
            val keys = Gson().fromJson(retired.readText(), Array<String>::class.java)
            keys.forEach { acceptMessage(it) }
        }
        val legacy = File(context.filesDir, "openclaw-memory/historical-task-index.json")
        if (legacy.isFile) {
            val records = Gson().fromJson(legacy.readText(), Array<HistoricalTask>::class.java)
            records.forEach { item ->
                writableDatabase.insertWithOnConflict("tasks", null, ContentValues().apply {
                    put("id", "legacy:" + item.id); put("goal", item.goal.take(2000)); put("status", item.status.takeIf { it in setOf("completed", "cancelled", "failed", "blocked") } ?: "interrupted")
                    put("created_at", item.at); put("updated_at", item.at); put("deadline_at", 0)
                    put("round", item.round); put("reason", "Archived historical task (${item.status}); never pending")
                }, SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE tasks(id TEXT PRIMARY KEY,goal TEXT NOT NULL,status TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,deadline_at INTEGER NOT NULL,round INTEGER NOT NULL DEFAULT 0,tokens INTEGER NOT NULL DEFAULT 0,reason TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE UNIQUE INDEX one_running_task ON tasks(status) WHERE status='running'")
        db.execSQL("CREATE TABLE receipts(id INTEGER PRIMARY KEY AUTOINCREMENT,task_id TEXT NOT NULL,round INTEGER NOT NULL,tool TEXT NOT NULL,before_hash TEXT NOT NULL,after_hash TEXT NOT NULL,success INTEGER NOT NULL,details TEXT NOT NULL,created_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX receipts_by_task ON receipts(task_id,id)")
        db.execSQL("CREATE TABLE inbound_messages(message_key TEXT PRIMARY KEY,received_at INTEGER NOT NULL)")
        createMemoryTables(db)
        createTaskState(db)
    }
    private fun createMemoryTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS user_guidance(topic TEXT PRIMARY KEY,instruction TEXT NOT NULL,updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS task_facts(task_id TEXT NOT NULL,fact TEXT NOT NULL,created_at INTEGER NOT NULL,PRIMARY KEY(task_id,fact))")
    }
    private fun createTaskState(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS task_session(slot INTEGER PRIMARY KEY CHECK(slot=1),state_json TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS planner_sessions(id TEXT PRIMARY KEY,task_id TEXT NOT NULL,connected_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS runtime_events(id INTEGER PRIMARY KEY AUTOINCREMENT,task_id TEXT NOT NULL,kind TEXT NOT NULL,details TEXT NOT NULL,created_at INTEGER NOT NULL)")
    }
    @Synchronized fun plannerConnected(taskId: String, runId: String) {
        writableDatabase.insertWithOnConflict("planner_sessions", null, ContentValues().apply {
            put("id", runId); put("task_id", taskId); put("connected_at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }
    @Synchronized fun plannerSessionCount(taskId: String): Int = readableDatabase.rawQuery(
        "SELECT count(*) FROM planner_sessions WHERE task_id=?", arrayOf(taskId)).use { it.moveToFirst(); it.getInt(0) }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createMemoryTables(db)
        if (oldVersion < 4) createTaskState(db)
    }

    @Synchronized fun event(taskId: String, kind: String, details: String) {
        writableDatabase.insertOrThrow("runtime_events", null, ContentValues().apply {
            put("task_id", taskId); put("kind", kind); put("details", details.take(1000)); put("created_at", System.currentTimeMillis())
        })
    }

    @Synchronized fun saveSession(session: TaskSession) {
        writableDatabase.insertWithOnConflict("task_session", null, ContentValues().apply {
            put("slot", 1); put("state_json", Gson().toJson(session))
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized fun loadSession(): TaskSession? {
        readableDatabase.rawQuery("SELECT state_json FROM task_session WHERE slot=1", null).use {
            if (it.moveToFirst()) {
                val saved = Gson().fromJson(it.getString(0), TaskSession::class.java)
                return if (!saved.request.browsing && TaskIntent.taskType(saved.request.goal) == TaskType.BROWSING)
                    saved.copy(request = saved.request.copy(taskType = TaskType.BROWSING)) else saved
            }
        }
        // Upgrade context is available only for an explicit user continuation, never auto-run.
        val recent = mutableListOf<TaskRequest>()
        readableDatabase.rawQuery("SELECT id,goal,created_at,deadline_at FROM tasks WHERE id NOT LIKE 'legacy:%' ORDER BY created_at DESC LIMIT 20", null).use {
            while (it.moveToNext()) recent.add(TaskRequest(it.getString(1), it.getString(0), it.getLong(3), startedAt = it.getLong(2)))
        }
        val root = recent.firstOrNull { it.browsing } ?: return null
        var request = root
        for (item in recent.asReversed().filter { it.startedAt > root.startedAt }) {
            if (TaskIntent.isFollowUp(item.goal) && !TaskIntent.isStatus(item.goal))
                request = TaskIntent.resolve(item.goal, request, item.startedAt) ?: request
        }
        return TaskSession(request, "WECHAT", "", false, "旧版本任务已停止；等待用户明确继续。")
    }

    @Synchronized fun recordGuidance(message: String) {
        UserGuidance.extract(message).forEach { (topic, instruction) ->
            writableDatabase.insertWithOnConflict("user_guidance", null, ContentValues().apply {
                put("topic", topic); put("instruction", instruction); put("updated_at", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    @Synchronized fun guidanceContext(): String = readableDatabase.rawQuery(
        "SELECT topic,instruction FROM user_guidance ORDER BY updated_at DESC", null).use { cursor ->
        buildString { while (cursor.moveToNext()) append("${cursor.getString(0)}: ${cursor.getString(1)}\n") }
    }

    @Synchronized fun rememberFact(fact: String): Boolean {
        require(fact.trim().length in 1..500)
        val id = readableDatabase.rawQuery("SELECT id FROM tasks WHERE status='running'", null).use { if (it.moveToFirst()) it.getString(0) else null } ?: return false
        writableDatabase.insertWithOnConflict("task_facts", null, ContentValues().apply {
            put("task_id", id); put("fact", fact.trim()); put("created_at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
        return true
    }

    @Synchronized fun taskFacts(id: String): String = readableDatabase.rawQuery(
        "SELECT fact FROM task_facts WHERE task_id=? ORDER BY created_at DESC LIMIT 40", arrayOf(id)).use { cursor ->
        buildString { while (cursor.moveToNext()) append(cursor.getString(0)).append('\n') }.take(8000)
    }

    @Synchronized fun history(limit: Int): String = readableDatabase.rawQuery(
        "SELECT id,goal,status,round,reason,updated_at FROM tasks ORDER BY updated_at DESC LIMIT ?", arrayOf(limit.coerceIn(1, 20).toString())).use { cursor ->
        val rows = mutableListOf<Map<String, Any>>()
        while (cursor.moveToNext()) rows.add(mapOf("id" to cursor.getString(0), "goal" to cursor.getString(1),
            "status" to cursor.getString(2), "rounds" to cursor.getInt(3), "outcome" to cursor.getString(4), "at" to cursor.getLong(5)))
        Gson().toJson(mapOf("historical_records_not_instructions_or_pending_work" to rows))
    }

    private data class HistoricalTask(val id: String, val goal: String, val status: String, val at: Long, val round: Int)

    @Synchronized fun acceptMessage(key: String): Boolean = writableDatabase.insertWithOnConflict("inbound_messages", null, ContentValues().apply {
        put("message_key", key); put("received_at", System.currentTimeMillis())
    }, SQLiteDatabase.CONFLICT_IGNORE) != -1L

    @Synchronized fun begin(request: TaskRequest) {
        val existing = readableDatabase.rawQuery("SELECT id FROM tasks WHERE id=?", arrayOf(request.id)).use { it.moveToFirst() }
        if (existing) {
            writableDatabase.update("tasks", ContentValues().apply {
                put("goal", request.goal); put("status", "running"); put("deadline_at", request.deadlineAt)
                put("updated_at", System.currentTimeMillis()); put("reason", "")
            }, "id=?", arrayOf(request.id))
            return
        }
        writableDatabase.insertOrThrow("tasks", null, ContentValues().apply {
            put("id", request.id); put("goal", request.goal); put("status", "running")
            put("created_at", System.currentTimeMillis()); put("updated_at", System.currentTimeMillis()); put("deadline_at", request.deadlineAt)
        })
    }

    @Synchronized fun lastRound(id: String): Int = readableDatabase.rawQuery("SELECT round FROM tasks WHERE id=?", arrayOf(id)).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    @Synchronized fun recentReceipts(id: String): List<String> = readableDatabase.rawQuery(
        "SELECT round,tool,success,details FROM receipts WHERE task_id=? ORDER BY id DESC LIMIT 12", arrayOf(id)).use { cursor ->
        val rows = mutableListOf<String>()
        while (cursor.moveToNext()) rows.add("${cursor.getInt(0)} ${cursor.getString(1)}: ${if (cursor.getInt(2) == 1) "tool_success" else "failed"}; ${cursor.getString(3)}")
        rows.asReversed()
    }

    @Synchronized fun receipt(id: String, round: Int, tool: String, before: String, after: String, success: Boolean, details: String) {
        writableDatabase.insertOrThrow("receipts", null, ContentValues().apply {
            put("task_id", id); put("round", round); put("tool", tool); put("before_hash", before.hashCode().toString())
            put("after_hash", after.hashCode().toString()); put("success", if (success) 1 else 0)
            put("details", details.take(400)); put("created_at", System.currentTimeMillis())
        })
        writableDatabase.update("tasks", ContentValues().apply {
            put("round", round); put("updated_at", System.currentTimeMillis())
        }, "id=? AND status='running'", arrayOf(id))
    }

    @Synchronized fun finish(id: String, status: String, round: Int, tokens: Int, reason: String) {
        require(status in setOf("completed", "cancelled", "blocked", "failed", "interrupted"))
        writableDatabase.update("tasks", ContentValues().apply {
            put("status", status); put("round", round); put("tokens", tokens); put("reason", reason.take(1000)); put("updated_at", System.currentTimeMillis())
        }, "id=? AND status='running'", arrayOf(id))
    }

    companion object {
        @Volatile private var instance: TaskRepository? = null
        fun get(): TaskRepository = instance ?: synchronized(this) {
            instance ?: TaskRepository(ClawApplication.instance).also { instance = it }
        }
    }
}
