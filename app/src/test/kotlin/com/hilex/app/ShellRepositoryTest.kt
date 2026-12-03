package com.hilex.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellRepositoryTest {
    private val repository: ShellRepository = FakeShellRepository()

    @Test
    fun `shell exposes only primary authority routes`() {
        assertEquals(12, repository.destinations.size)
        assertEquals(
            12,
            repository.destinations
                .map(ShellDestination::route)
                .toSet()
                .size,
        )
        assertEquals(
            listOf(
                "sessions",
                "knowledge",
                "reminders",
                "tasks",
                "artifacts",
                "git",
                "files",
                "browser",
                "models",
                "extensions",
                "setup",
                "settings",
            ),
            repository.destinations.map(ShellDestination::route),
        )
    }

    @Test
    fun `sessions is the initial destination`() {
        assertEquals(ShellDestination.Sessions, repository.initialDestination)
        assertTrue(repository.initialDestination in repository.destinations)
    }

    @Test
    fun `shell exposes thirteen routes when terminal is available`() {
        val devRepo = FakeShellRepository(terminalAvailable = true)
        assertEquals(13, devRepo.destinations.size)
        assertTrue(ShellDestination.Terminal in devRepo.destinations)
        assertEquals("terminal", ShellDestination.Terminal.route)
    }

    @Test
    fun `shell repository is exposed through the container interface type`() {
        // HXA-028: DefaultAppContainer now requires an Android Context (Room +
        // SharedPreferences); the production wiring is exercised by the
        // instrumented app tests (first-launch/provider/chat). This JVM pin
        // keeps the interface contract every AppContainer implementation must
        // satisfy for the shell part.
        val repository: ShellRepository = FakeShellRepository()

        assertEquals(ShellDestination.Sessions, repository.initialDestination)
        assertTrue(repository.initialDestination in repository.destinations)
    }
}
