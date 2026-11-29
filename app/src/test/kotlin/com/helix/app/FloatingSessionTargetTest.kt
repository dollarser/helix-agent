package com.helix.app

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingSessionTargetTest {
    private val target = FloatingSessionTarget("A", 1L)
    private val navigation = MutableStateFlow(1L)
    private val screen = MutableStateFlow<String?>("previous")

    @Test fun supersedingNavigationEndsWaitBeforeEitherScreenPublishes() =
        runBlocking {
            withTimeout(5_000) {
                val opening = async { target.awaitScreen(navigation, screen) }
                screen.subscriptionCount.first { it > 0 }
                navigation.value = 2L
                assertFalse(opening.await())
            }
        }

    @Test fun originalNavigationWaitsForItsOwnScreen() =
        runBlocking {
            withTimeout(5_000) {
                val opening = async { target.awaitScreen(navigation, screen) }
                screen.subscriptionCount.first { it > 0 }
                assertFalse(opening.isCompleted)
                screen.value = "A"
                assertTrue(opening.await())
                assertTrue(target.matches(navigation.value, screen.value))
            }
        }

    @Test fun switchAwayAndBackBeforeResumeInvalidatesReadyTarget() =
        runBlocking {
            screen.value = "A"
            assertTrue(target.awaitScreen(navigation, screen))
            // While the Activity is waiting for RESUMED, navigation B then A wins. The
            // published screen can still read A throughout this entire interleaving.
            navigation.value = 2L
            navigation.value = 3L
            assertFalse(target.matches(navigation.value, screen.value))
        }
}
