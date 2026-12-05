package com.apk.claw.android.agent.runtime

import org.junit.Assert.*
import org.junit.Test

class ConnectionWaitTest {
    @Test fun aTransientDisconnectWaitsAndReturnsOnlyAfterTheConnectionIsReady() {
        var now = 0L
        val result = ConnectionWait.await({ now >= 600 }, { true }, { false }, { now }, { now += it }, 10_000)
        assertEquals(ConnectionWait.Result.READY, result)
        assertEquals(600L, now)
    }
    @Test fun theTaskDeadlineStillExpiresWhileWaitingForAccessibility() {
        var now = 0L
        val result = ConnectionWait.await({ false }, { true }, { false }, { now }, { now += it }, 450)
        assertEquals(ConnectionWait.Result.DEADLINE, result)
        assertEquals(450L, now)
    }
    @Test fun aStopAndManualPermissionRevocationAreNotOverriddenByRecovery() {
        assertEquals(ConnectionWait.Result.CANCELLED,
            ConnectionWait.await({ true }, { true }, { true }, { 0 }, {}, 1000))
        assertEquals(ConnectionWait.Result.DISABLED,
            ConnectionWait.await({ true }, { false }, { false }, { 0 }, {}, 1000))
    }
    @Test fun aPermanentlyBrokenConnectionStopsAfterTheRecoveryWindow() {
        var now = 0L
        val result = ConnectionWait.await({ false }, { true }, { false }, { now }, { now += it }, Long.MAX_VALUE)
        assertEquals(ConnectionWait.Result.TIMEOUT, result)
        assertEquals(45_000L, now)
    }
}
