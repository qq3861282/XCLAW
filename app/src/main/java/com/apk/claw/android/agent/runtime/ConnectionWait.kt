package com.apk.claw.android.agent.runtime

/** A transient disconnect pauses decisions; revocation, cancellation and deadlines remain authoritative. */
object ConnectionWait {
    enum class Result { READY, DISABLED, CANCELLED, DEADLINE, TIMEOUT }
    fun await(ready: () -> Boolean, enabled: () -> Boolean, cancelled: () -> Boolean,
        clock: () -> Long, pause: (Long) -> Unit, deadline: Long, timeout: Long = 45_000): Result {
        val started = clock()
        while (true) {
            if (cancelled()) return Result.CANCELLED
            val now = clock()
            if (now >= deadline) return Result.DEADLINE
            if (!enabled()) return Result.DISABLED
            if (ready()) return Result.READY
            if (now - started >= timeout) return Result.TIMEOUT
            pause(minOf(200L, timeout - (now - started), deadline - now))
        }
    }
}
