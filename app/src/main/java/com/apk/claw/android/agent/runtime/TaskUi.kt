package com.apk.claw.android.agent.runtime

import com.apk.claw.android.channel.Channel
import com.apk.claw.android.floating.FloatingCircleManager

interface TaskUi {
    fun started(goal: String, channel: Channel)
    fun running(round: Int, channel: Channel)
    fun finished(failed: Boolean)
}

object FloatingTaskUi : TaskUi {
    override fun started(goal: String, channel: Channel) = FloatingCircleManager.showTaskNotify(goal, channel)
    override fun running(round: Int, channel: Channel) = FloatingCircleManager.setRunningState(round, channel)
    override fun finished(failed: Boolean) {
        if (failed) FloatingCircleManager.setErrorState() else FloatingCircleManager.setSuccessState()
    }
}
