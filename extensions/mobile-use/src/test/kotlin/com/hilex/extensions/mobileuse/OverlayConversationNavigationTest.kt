package com.hilex.extensions.mobileuse

import com.hilex.extensions.plugin.PluginConversationLaunchResult.FAILED
import com.hilex.extensions.plugin.PluginConversationLaunchResult.OPENED
import com.hilex.extensions.plugin.PluginConversationLaunchResult.WITHDRAWN
import com.hilex.extensions.plugin.PluginConversationReturn
import com.hilex.extensions.plugin.PluginTaskIdentity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayConversationNavigationTest {
    private var now = 42L
    private val navigation = OverlayConversationNavigation { now }
    private val task = PluginTaskIdentity("session", "turn")

    @Test fun failureIsBriefAndScopedToTheEntryThatRequestedNavigation() {
        navigation.begin(task)(FAILED)
        assertTrue(navigation.failed(task))
        assertFalse(navigation.failed(task.copy(turnId = "other")))
        now += 3000
        assertFalse(navigation.failed(task))
        navigation.begin(task)(OPENED)
        assertFalse(navigation.failed(task))
    }

    @Test fun completedResumeRemainsClickableUntilOpenedOrExplicitlyDismissed() {
        var outcome = FAILED
        val action = PluginConversationReturn { it(outcome) }
        navigation.yielded(action)
        action.open(navigation.begin(action))
        assertSame(action, navigation.resume)
        assertTrue(navigation.failed(action))
        outcome = OPENED
        requireNotNull(navigation.resume).open(navigation.begin(action))
        assertNull(navigation.resume)
        assertFalse(navigation.failed(action))
        navigation.yielded(action)
        val late = navigation.begin(action)
        navigation.reset()
        late(FAILED)
        assertFalse(navigation.failed(action))
        assertNull(navigation.resume)
    }

    @Test fun staleOrWithdrawnResultNeverReportsFailureOnTheYieldedControl() {
        val old = navigation.begin(task)
        val action = PluginConversationReturn { it(WITHDRAWN) }
        navigation.yielded(action)
        old(FAILED)
        action.open(navigation.begin(action))
        assertFalse(navigation.failed(task))
        assertFalse(navigation.failed(action))
        assertSame(action, navigation.resume)
    }
}
