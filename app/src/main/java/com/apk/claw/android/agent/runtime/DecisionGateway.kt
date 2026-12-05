package com.apk.claw.android.agent.runtime

import java.io.Closeable

/** The phone owns execution guards regardless of which agent plans the next action. */
interface DecisionGateway : Closeable {
    fun decide(observation: Observation): ActionDecision
    fun executed(receipt: ExecutedToolReceipt, screen: String, imageBase64: String?) = Unit
    fun finished(status: String, message: String) = Unit
    fun cancel()
}
