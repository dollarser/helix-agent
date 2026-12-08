package com.hilex.app

import com.hilex.app.internal.InMemoryLineStore
import org.junit.Assert.assertEquals
import org.junit.Test

class StartupOnboardingTest {
    @Test fun permissionReviewSurvivesStoreRecreation() {
        val backing = InMemoryLineStore()
        val store = FirstLaunchStore(backing)
        assertEquals(StartupOnboarding.PERMISSIONS, FirstLaunchStore(backing).onboarding)
        FirstLaunchStore(backing).markSeen()
        assertEquals(StartupOnboarding.COMPLETE, FirstLaunchStore(backing).onboarding)
        store.reset()
        assertEquals(StartupOnboarding.PERMISSIONS, store.onboarding)
    }

    @Test fun completedUsersDoNotRepeatPermissionReview() {
        val backing = InMemoryLineStore()
        backing.setLines("first_launch", listOf("1"))
        assertEquals(StartupOnboarding.COMPLETE, FirstLaunchStore(backing).onboarding)
    }
}
