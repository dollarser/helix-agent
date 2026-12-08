package com.hilex.runtime.cli.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CliRuntimeProtocolTest {
    @Test fun sharedHandshakeContractIsBoundedAndExplicit() {
        assertEquals(1, CliRuntimeProtocol.VERSION)
        assertEquals("com.hilex.runtime.cli.app.CliRuntimeService", CliRuntimeProtocol.SERVICE_CLASS)
        assertEquals("com.hilex.runtime.cli.app.CodexLoginActivity", CliRuntimeProtocol.CODEX_LOGIN_ACTIVITY)
        assertEquals("com.hilex.runtime.cli.ICliRuntimeService/1", CliRuntimeProtocol.DESCRIPTOR)
        assertTrue(CliRuntimeProtocol.MAX_STATUS_BYTES in 1..64 * 1024)
        assertTrue(CliRuntimeProtocol.BIND_DEADLINE_MS in 1..30_000)
    }
}
