package com.hilex.app.scheduled

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.hilex.app.HelixApplication
import com.hilex.app.chat.ScriptedSseWire
import com.hilex.app.chat.sseResponse
import com.hilex.app.chat.textAnswerStream
import com.hilex.app.provider.ProviderFactory
import com.hilex.app.provider.ProviderModelSelection
import com.hilex.app.provider.ProviderTestStatusStore
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.storage.repository.ProviderConfigSpec
import com.hilex.core.storage.scheduled.ScheduledAgentRule
import com.hilex.core.storage.scheduled.ScheduledAgentStore
import com.hilex.provider.api.CapabilitySource
import com.hilex.provider.api.ProviderCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

/** Real Android WorkManager wake and production ledger/runtime, with an offline synthetic provider. */
class ScheduledWorkManagerDeviceTest {
    @Test
    @Suppress("LongMethod") // Keep the real wake, immutable identity and result/no-replay assertions together.
    fun realDelayedWorkSettlesSyntheticTaskAndHonorsNotificationPermission(): Unit =
        runBlocking {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HelixApplication
            require(app.packageName == "com.hilex.agent.pro.asrvalidation")
            val review = InstrumentationRegistry.getArguments().getString("helix.notificationReview")
            require(review == null || review == "true")
            if (review != null) {
                app.finishStartupPermissions()
                val notifications = app.getSystemService(android.app.NotificationManager::class.java)
                notifications.activeNotifications
                    .filter { it.tag?.startsWith("scheduled-result:") == true }
                    .forEach { notifications.cancel(it.tag, it.id) }
            }
            app.account.restore()
            check(!app.account.signedIn.value)
            val container = app.awaitAppContainer()
            app.runtimeRecoveryReady.await()
            val providers = container.providerService
            val factoryField = providers.javaClass.getDeclaredField("factory").apply { isAccessible = true }
            val factory = factoryField.get(providers) as ProviderFactory
            val wireField = factory.javaClass.getDeclaredField("wire").apply { isAccessible = true }
            val original = wireField.get(factory)
            val wire = ScriptedSseWire().apply { script(sseResponse(textAnswerStream("SYNTHETIC_CLOCK_RESULT"))) }
            val id = UUID.randomUUID().toString()
            val providerId = "clock-fixture-$id"
            val caps = ProviderCapabilities(true, true, false, false, false, false, null, CapabilitySource.PROBED)
            try {
                wireField.set(factory, wire.wireClient)
                withContext(Dispatchers.IO) {
                    container.storage.providerConfigs.save(
                        ProviderConfigSpec(
                            providerId,
                            "Synthetic clock fixture",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            "https://example.invalid/v1",
                            "synthetic",
                            "{}",
                            null,
                            ProviderCapabilities.toJsonString(caps),
                            authKind = "NONE",
                        ),
                    )
                }
                val status =
                    providers.javaClass
                        .getDeclaredField("testStatus")
                        .apply { isAccessible = true }
                        .get(providers) as ProviderTestStatusStore
                status.recordPassed(providerId, System.currentTimeMillis(), caps)
                providers.saveModelSelection(providerId, ProviderModelSelection().addCustom("synthetic"))
                providers.refresh()
                withTimeout(15_000) {
                    providers.rows.first { rows ->
                        rows.any {
                            it.id == providerId &&
                                it.modelSelectable("synthetic")
                        }
                    }
                }
                val session = container.chatService.createSession("Synthetic delayed work", providerId, "synthetic")
                val service = requireNotNull(container.scheduledAgents)
                val store =
                    service.javaClass
                        .getDeclaredField("store")
                        .apply {
                            isAccessible = true
                        }.get(service) as ScheduledAgentStore
                val draft =
                    ScheduledAgentRule(
                        id,
                        "Synthetic clock",
                        "Reply SYNTHETIC_CLOCK_RESULT only. No tools.",
                        "",
                        "",
                        session,
                        LocalDateTime.now(ZoneOffset.UTC).plusSeconds(3).toString(),
                        "UTC",
                        "ONCE",
                        enabled = true,
                    )
                service.save(service.prepare(draft))
                val rule = requireNotNull(store.dao.rule(id))
                val due = requireNotNull(rule.nextAt)
                val key = "scheduled-agent:$id:${rule.revision}:$due"
                val work = WorkManager.getInstance(app)
                withTimeout(120_000) {
                    while (withContext(Dispatchers.IO) {
                            work.getWorkInfosForUniqueWork(key).get().none { it.state.isFinished }
                        }
                    ) {
                        delay(100)
                    }
                }
                val workInfo = withContext(Dispatchers.IO) { work.getWorkInfosForUniqueWork(key).get().single() }
                assertEquals(WorkInfo.State.SUCCEEDED, workInfo.state)
                val occurrence = requireNotNull(store.dao.occurrence(id, rule.revision, due))
                val attempt = requireNotNull(store.dao.attempt(occurrence.lastAttemptId))
                assertEquals("COMPLETED", attempt.state)
                assertNotNull(attempt.completedAt)
                assertEquals(session, attempt.sessionId)
                assertEquals(1, wire.callCount)
                val fact = requireNotNull(service.notificationFact(id, rule.revision, due, attempt.id))
                val permission = app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                if (permission != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    assertFalse(ScheduledResultNotification(app).post(fact))
                }
                service.fire(id, rule.revision, due)
                assertEquals(1, wire.callCount)
                val body =
                    withContext(Dispatchers.IO) {
                        container.storage.messages
                            .listBySession(session)
                            .filter { it.role == "ASSISTANT" }
                            .mapNotNull { container.storage.messages.readContent(it) }
                            .joinToString()
                    }
                org.junit.Assert.assertTrue(body.contains("SYNTHETIC_CLOCK_RESULT"))
                if (review != null) {
                    withContext(Dispatchers.IO) {
                        repeat(110) { n ->
                            val messages = container.storage.messages
                            messages.append("$id-later-$n", session, null, "USER", "TEXT", "Later chat $n")
                        }
                    }
                    verifyNotificationResult(app, fact)
                }
                assertEquals(1, wire.callCount)
                println("REAL_WORKMANAGER_WAKE_VERIFIED offlineProvider=true completed=true duplicateNoReplay=true")
            } finally {
                wireField.set(factory, original)
            }
        }

    private suspend fun verifyNotificationResult(
        app: HelixApplication,
        fact: ScheduledResultFact,
    ) {
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        val tag = "scheduled-result:${fact.attemptId}"
        val posted = manager.activeNotifications.single { it.tag == tag }
        assertEquals(app.packageName, posted.packageName)
        assertEquals(ScheduledResultNotification.CHANNEL, posted.notification.channelId)
        assertEquals(
            app.getString(com.hilex.app.R.string.scheduled_result_done),
            posted.notification.extras
                .getCharSequence(android.app.Notification.EXTRA_TEXT)
                .toString(),
        )
        org.junit.Assert.assertTrue(posted.notification.contentIntent.isImmutable)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val info = automation.serviceInfo
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = info
        val openShade = android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
        check(automation.performGlobalAction(openShade))
        val message = app.getString(com.hilex.app.R.string.scheduled_result_done)
        awaitUi("System UI scheduled notification click") {
            val label =
                automation.windows.firstNotNullOfOrNull { window ->
                    visibleText(window.root, "com.android.systemui", message)
                } ?: return@awaitUi false
            val bounds = android.graphics.Rect().also(label::getBoundsInScreen)
            val input = automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}")
            android.os.ParcelFileDescriptor
                .AutoCloseInputStream(input)
                .use { it.readBytes() }
            true
        }
        awaitUi("Scheduled reply visible after notification click") {
            val expected = "SYNTHETIC_CLOCK_RESULT"
            visibleText(automation.rootInActiveWindow, app.packageName, expected) != null
        }
        assertFalse(manager.activeNotifications.any { it.tag == tag })
    }

    private fun visibleText(
        root: AccessibilityNodeInfo?,
        owner: String,
        text: String,
    ): AccessibilityNodeInfo? {
        val nodes = ArrayDeque<AccessibilityNodeInfo>()
        root?.let(nodes::addLast)
        while (nodes.isNotEmpty()) {
            val node = nodes.removeFirst()
            val owned = node.isVisibleToUser && node.packageName?.toString() == owner
            if (owned && node.text?.toString() == text) return node
            repeat(node.childCount) { node.getChild(it)?.let(nodes::addLast) }
        }
        return null
    }

    private suspend fun awaitUi(
        stage: String,
        condition: () -> Boolean,
    ) {
        val reached =
            kotlinx.coroutines.withTimeoutOrNull(30_000) {
                while (!condition()) delay(100)
                true
            }
        check(reached == true) { "Timed out waiting for $stage" }
    }
}
