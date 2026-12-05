package com.apk.claw.android.agent.runtime

data class TaskSession(val request: TaskRequest, val channel: String, val messageId: String,
    val active: Boolean, val outcome: String = "", val pendingStart: Boolean = false)

interface TaskSessionStore {
    fun load(): TaskSession?
    fun save(session: TaskSession)
}

object PersistentTaskSessionStore : TaskSessionStore {
    override fun load(): TaskSession? = TaskRepository.get().loadSession()
    override fun save(session: TaskSession) = TaskRepository.get().saveSession(session)
}

class InMemoryTaskSessionStore : TaskSessionStore {
    @Volatile private var session: TaskSession? = null
    override fun load() = session
    override fun save(session: TaskSession) { this.session = session }
}
