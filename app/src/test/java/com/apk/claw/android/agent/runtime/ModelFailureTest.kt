package com.apk.claw.android.agent.runtime

import org.junit.Assert.*
import org.junit.Test

class ModelFailureTest {
    @Test fun quotaAndAuthenticationStopButTemporaryNetworkFailuresMayRecover() {
        assertNotNull(ModelFailure.terminalMessage(429, "已达到 Token Plan 用量上限 (2056)"))
        assertNotNull(ModelFailure.terminalMessage(403, "denied"))
        assertNotNull(ModelFailure.terminalMessage(402, "payment required"))
        assertNull(ModelFailure.terminalMessage(429, "rate limit, retry later"))
        assertNull(ModelFailure.terminalMessage(500, "UnknownHostException"))
        assertNull(ModelFailure.terminalMessage(503, "temporarily unavailable"))
    }
}
